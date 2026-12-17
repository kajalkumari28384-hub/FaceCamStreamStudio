package com.facecam.streamstudio

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

object OverlayState {
    val heightPercent = MutableStateFlow(0.30f)
    val isMirrored = MutableStateFlow(true)
    val brightnessBoost = MutableStateFlow(0.0f)
    val facePanRatio = MutableStateFlow(0.0f) // -1.0f..1.0f proportional vertical framing
    val isCameraLocked = MutableStateFlow(false) // true = locked + touch pass-through
    val snapToTopSignal = MutableStateFlow(0)
    val isCameraOverlayRunning = MutableStateFlow(false)
    val isAnnotationRunning = MutableStateFlow(false)
}

class CameraOverlayService : LifecycleService() {

    private lateinit var windowManager: WindowManager
    private var container: FrameLayout? = null
    private var previewView: PreviewView? = null
    private var borderView: View? = null
    private var resizeHandle: TextView? = null
    private var snapTopBadge: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var currentZoomRatio = 1.0f

    override fun onCreate() {
        super.onCreate()
        OverlayState.isCameraOverlayRunning.value = true
        startForegroundWithCameraType()

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = resources.displayMetrics
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels

        setupOverlayWindow()
        startFrontCamera()
        observeSettings()
    }

    private fun startForegroundWithCameraType() {
        val channelId = "facecam_overlay_channel"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(channelId, "FaceCam Floating Overlay", NotificationManager.IMPORTANCE_LOW)
        )

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("FaceCam Overlay Active")
            .setContentText("Drag to move • Drag corner to resize • Lock via Pencil menu")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(1001, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(1001, notification)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupOverlayWindow() {
        val initialWidth = screenWidth
        val initialHeight = (screenHeight * OverlayState.heightPercent.value).roundToInt()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            clipChildren = true
            clipToPadding = true
        }

        // Proportional PreviewView: height scales with current rectangle width so shrinking keeps exact same face framing
        val preview = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            scaleX = if (OverlayState.isMirrored.value) -1f else 1f
        }

        val initialPreviewHeight = max(initialHeight, (initialWidth * 4) / 3)
        root.addView(
            preview,
            FrameLayout.LayoutParams(
                initialWidth,
                initialPreviewHeight,
                Gravity.CENTER
            )
        )

        // Subtle cyan border shown ONLY when unlocked (disappears when locked)
        val border = View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), Color.parseColor("#CC00E5FF"))
            }
        }
        root.addView(
            border,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Top-left quick Snap-to-Top-Strip button (visible ONLY when unlocked)
        val snapBadge = TextView(this).apply {
            text = "⤒ Top"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#B3161B26"))
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener {
                snapToTopStrip(OverlayState.heightPercent.value)
            }
        }
        root.addView(
            snapBadge,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply {
                leftMargin = dp(8)
                topMargin = dp(8)
            }
        )

        // Bottom-right corner Resize Handle (visible ONLY when unlocked)
        val handle = TextView(this).apply {
            text = "⤡"
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E600E5FF"))
                setStroke(dp(1), Color.WHITE)
            }
        }
        root.addView(
            handle,
            FrameLayout.LayoutParams(dp(30), dp(30), Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = dp(6)
                bottomMargin = dp(6)
            }
        )

        // Resize handle drag listener (shrinks/expands rectangle smoothly while keeping exact same face framing)
        var resizeStartRawX = 0f
        var resizeStartRawY = 0f
        var resizeStartW = 0
        var resizeStartH = 0

        handle.setOnTouchListener { _, event ->
            if (OverlayState.isCameraLocked.value) return@setOnTouchListener false
            val params = layoutParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    resizeStartRawX = event.rawX
                    resizeStartRawY = event.rawY
                    resizeStartW = params.width
                    resizeStartH = params.height
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val minW = dp(115)
                    val minH = dp(90)
                    val maxH = (screenHeight * 0.75f).roundToInt()

                    val newW = (resizeStartW + (event.rawX - resizeStartRawX).roundToInt())
                        .coerceIn(minW, screenWidth)
                    val newH = (resizeStartH + (event.rawY - resizeStartRawY).roundToInt())
                        .coerceIn(minH, maxH)

                    params.width = newW
                    params.height = newH
                    params.x = params.x.coerceIn(0, (screenWidth - newW).coerceAtLeast(0))
                    params.y = params.y.coerceIn(0, (screenHeight - newH).coerceAtLeast(0))

                    updatePreviewProportionalFrame(newW, newH)
                    windowManager.updateViewLayout(root, params)
                    true
                }
                else -> true
            }
        }

        // Camera body touch listener:
        // - 1-finger drag: Move FaceCam window anywhere on screen
        // - 2-finger pinch: Zoom in/out
        // - 2-finger vertical drag: Pan face up/down inside the frame
        var moveStartRawX = 0f
        var moveStartRawY = 0f
        var moveStartWinX = 0
        var moveStartWinY = 0
        var lastTwoFingerY = 0f
        var isScalingOrPanning = false

        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    isScalingOrPanning = true
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val cam = boundCamera ?: return false
                    val state = cam.cameraInfo.zoomState.value ?: return false
                    currentZoomRatio = (currentZoomRatio * detector.scaleFactor)
                        .coerceIn(state.minZoomRatio, state.maxZoomRatio)
                    cam.cameraControl.setZoomRatio(currentZoomRatio)
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    isScalingOrPanning = false
                }
            }
        )

        root.setOnTouchListener { _, event ->
            if (OverlayState.isCameraLocked.value) return@setOnTouchListener false
            val params = layoutParams ?: return@setOnTouchListener false

            scaleDetector.onTouchEvent(event)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    moveStartRawX = event.rawX
                    moveStartRawY = event.rawY
                    moveStartWinX = params.x
                    moveStartWinY = params.y
                    isScalingOrPanning = false
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount == 2) {
                        isScalingOrPanning = true
                        lastTwoFingerY = (event.getY(0) + event.getY(1)) / 2f
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount == 1 && !isScalingOrPanning) {
                        val dx = (event.rawX - moveStartRawX).roundToInt()
                        val dy = (event.rawY - moveStartRawY).roundToInt()
                        params.x = (moveStartWinX + dx).coerceIn(0, (screenWidth - params.width).coerceAtLeast(0))
                        params.y = (moveStartWinY + dy).coerceIn(0, (screenHeight - params.height).coerceAtLeast(0))
                        windowManager.updateViewLayout(root, params)
                    } else if (event.pointerCount == 2) {
                        val midY = (event.getY(0) + event.getY(1)) / 2f
                        val dy = midY - lastTwoFingerY
                        lastTwoFingerY = midY
                        val pView = previewView
                        if (pView != null) {
                            val maxPan = ((pView.layoutParams.height - params.height) / 2f).coerceAtLeast(1f)
                            val deltaRatio = dy / maxPan
                            OverlayState.facePanRatio.value =
                                (OverlayState.facePanRatio.value + deltaRatio).coerceIn(-1f, 1f)
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isScalingOrPanning = false
                }
            }
            true
        }

        val params = WindowManager.LayoutParams(
            initialWidth,
            initialHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            buildWindowFlags(OverlayState.isCameraLocked.value),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }

        container = root
        previewView = preview
        borderView = border
        resizeHandle = handle
        snapTopBadge = snapBadge
        layoutParams = params

        windowManager.addView(root, params)
        applyLockVisuals(OverlayState.isCameraLocked.value)
        applyFacePan()
    }

    private fun buildWindowFlags(locked: Boolean): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (locked) {
            // When locked, touches pass straight through to apps underneath!
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return flags
    }

    private fun applyLockVisuals(locked: Boolean) {
        val visibility = if (locked) View.GONE else View.VISIBLE
        borderView?.visibility = visibility
        resizeHandle?.visibility = visibility
        snapTopBadge?.visibility = visibility
    }

    private fun updatePreviewProportionalFrame(winWidth: Int, winHeight: Int) {
        val pView = previewView ?: return
        val newPreviewHeight = max(winHeight, (winWidth * 4) / 3)
        val lp = pView.layoutParams as FrameLayout.LayoutParams
        if (lp.width != winWidth || lp.height != newPreviewHeight) {
            lp.width = winWidth
            lp.height = newPreviewHeight
            pView.layoutParams = lp
        }
        val maxPan = ((newPreviewHeight - winHeight) / 2f).coerceAtLeast(0f)
        pView.translationY = OverlayState.facePanRatio.value * maxPan
    }

    private fun applyFacePan() {
        val params = layoutParams ?: return
        val pView = previewView ?: return
        val maxPan = ((pView.layoutParams.height - params.height) / 2f).coerceAtLeast(0f)
        pView.translationY = OverlayState.facePanRatio.value * maxPan
    }

    private fun snapToTopStrip(percent: Float) {
        val params = layoutParams ?: return
        val root = container ?: return
        val newWidth = screenWidth
        val newHeight = (screenHeight * percent).roundToInt()
        params.width = newWidth
        params.height = newHeight
        params.x = 0
        params.y = 0
        updatePreviewProportionalFrame(newWidth, newHeight)
        windowManager.updateViewLayout(root, params)
    }

    private fun startFrontCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            cameraProvider = provider

            val preview = Preview.Builder().build().also {
                it.surfaceProvider = previewView?.surfaceProvider
            }

            try {
                provider.unbindAll()
                val cam = provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    preview
                )
                boundCamera = cam

                var appliedMinZoom = false
                cam.cameraInfo.zoomState.observe(this) { state ->
                    if (!appliedMinZoom) {
                        appliedMinZoom = true
                        currentZoomRatio = state.minZoomRatio
                        cam.cameraControl.setZoomRatio(state.minZoomRatio)
                    }
                }
                applyBrightness(OverlayState.brightnessBoost.value)
            } catch (_: Exception) {
                stopSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun observeSettings() {
        lifecycleScope.launch {
            OverlayState.snapToTopSignal.collect { signal ->
                if (signal > 0) {
                    snapToTopStrip(OverlayState.heightPercent.value)
                }
            }
        }

        lifecycleScope.launch {
            OverlayState.isCameraLocked.collect { locked ->
                val params = layoutParams ?: return@collect
                val root = container ?: return@collect
                params.flags = buildWindowFlags(locked)
                applyLockVisuals(locked)
                windowManager.updateViewLayout(root, params)
            }
        }

        lifecycleScope.launch {
            OverlayState.isMirrored.collect { mirrored ->
                previewView?.scaleX = if (mirrored) -1f else 1f
            }
        }

        lifecycleScope.launch {
            OverlayState.facePanRatio.collect {
                applyFacePan()
            }
        }

        lifecycleScope.launch {
            OverlayState.brightnessBoost.collect { boost ->
                applyBrightness(boost)
            }
        }
    }

    private fun applyBrightness(boost: Float) {
        val cam = boundCamera ?: return
        val range = cam.cameraInfo.exposureState.exposureCompensationRange
        if (range.upper > range.lower) {
            val normalized = (boost + 1f) / 2f
            val idx = (range.lower + normalized * (range.upper - range.lower))
                .roundToInt()
                .coerceIn(range.lower, range.upper)
            cam.cameraControl.setExposureCompensationIndex(idx)
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).roundToInt()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    override fun onDestroy() {
        OverlayState.isCameraOverlayRunning.value = false
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        container?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        container = null
        previewView = null
        super.onDestroy()
    }
}
