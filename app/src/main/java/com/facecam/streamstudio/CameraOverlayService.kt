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
    val facePanRatio = MutableStateFlow(0.0f)
    val isCameraLocked = MutableStateFlow(false) // true = locked + touch pass-through
    val snapToTopSignal = MutableStateFlow(0)
    val toggleAnnotationSignal = MutableStateFlow(0)
    val isCameraOverlayRunning = MutableStateFlow(false)
    val isAnnotationRunning = MutableStateFlow(false)
}

class CameraOverlayService : LifecycleService() {

    private lateinit var windowManager: WindowManager
    private var container: FrameLayout? = null
    private var previewView: PreviewView? = null
    private var borderView: View? = null
    private var resizeHandle: TextView? = null

    // 4-side edge crop bars (visible ONLY when unlocked)
    private var cropTopHandle: View? = null
    private var cropBottomHandle: View? = null
    private var cropLeftHandle: View? = null
    private var cropRightHandle: View? = null

    // Separate tiny always-tappable corner buttons pinned to FaceCam top-left (Lock) & top-right (Pencil)
    // Keeping them in separate tiny overlay windows means even when FaceCam is LOCKED (FLAG_NOT_TOUCHABLE),
    // touches pass through FaceCam to apps behind it while Lock & Pencil remain 1-tap accessible!
    private var lockButtonOverlay: TextView? = null
    private var lockButtonParams: WindowManager.LayoutParams? = null
    private var pencilButtonOverlay: TextView? = null
    private var pencilButtonParams: WindowManager.LayoutParams? = null

    private var layoutParams: WindowManager.LayoutParams? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var currentZoomRatio = 1.0f

    // Track preview translation for clean 4-side cropping
    private var previewOffsetX = 0f
    private var previewOffsetY = 0f

    override fun onCreate() {
        super.onCreate()
        OverlayState.isCameraOverlayRunning.value = true
        startForegroundWithCameraType()

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = resources.displayMetrics
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels

        setupOverlayWindow()
        setupCornerControlOverlays()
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
            .setContentText("Top-left 🔒 to Lock/Unlock • Top-right ✎ for Pencil")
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

        // Cyan edit border (visible ONLY when unlocked)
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

        // --- 4-Side Edge Crop Handles (visible ONLY when unlocked) ---
        val topCrop = makeEdgeCropHandle(isHorizontal = true)
        root.addView(
            topCrop,
            FrameLayout.LayoutParams(dp(56), dp(22), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        )

        val bottomCrop = makeEdgeCropHandle(isHorizontal = true)
        root.addView(
            bottomCrop,
            FrameLayout.LayoutParams(dp(56), dp(22), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        )

        val leftCrop = makeEdgeCropHandle(isHorizontal = false)
        root.addView(
            leftCrop,
            FrameLayout.LayoutParams(dp(22), dp(56), Gravity.START or Gravity.CENTER_VERTICAL)
        )

        val rightCrop = makeEdgeCropHandle(isHorizontal = false)
        root.addView(
            rightCrop,
            FrameLayout.LayoutParams(dp(22), dp(56), Gravity.END or Gravity.CENTER_VERTICAL)
        )

        attachCropListener(topCrop, EdgeSide.TOP)
        attachCropListener(bottomCrop, EdgeSide.BOTTOM)
        attachCropListener(leftCrop, EdgeSide.LEFT)
        attachCropListener(rightCrop, EdgeSide.RIGHT)

        // --- Bottom-Right Corner Resize Handle (returns to normal proportional resize & resets crop) ---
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

                    // Resizing returns frame cleanly to normal proportional framing (clears edge crop)
                    resetToProportionalFrame(newW, newH)
                    windowManager.updateViewLayout(root, params)
                    syncCornerButtons()
                    true
                }
                else -> true
            }
        }

        // --- Camera Body Touch Listener (Move Window / 2-Finger Pinch Zoom & Vertical Pan) ---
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
                        syncCornerButtons()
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
        cropTopHandle = topCrop
        cropBottomHandle = bottomCrop
        cropLeftHandle = leftCrop
        cropRightHandle = rightCrop
        layoutParams = params

        windowManager.addView(root, params)
        applyLockVisuals(OverlayState.isCameraLocked.value)
        applyFacePan()
    }

    private enum class EdgeSide { TOP, BOTTOM, LEFT, RIGHT }

    private fun makeEdgeCropHandle(isHorizontal: Boolean): FrameLayout {
        val touchBox = FrameLayout(this)
        val pill = View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6FFFFFF"))
                cornerRadius = dp(4).toFloat()
                setStroke(dp(1), Color.parseColor("#CC00E5FF"))
            }
        }
        val pillW = if (isHorizontal) dp(34) else dp(5)
        val pillH = if (isHorizontal) dp(5) else dp(34)
        touchBox.addView(pill, FrameLayout.LayoutParams(pillW, pillH, Gravity.CENTER))
        return touchBox
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachCropListener(handleView: View, side: EdgeSide) {
        var startRawX = 0f
        var startRawY = 0f
        var startWinX = 0
        var startWinY = 0
        var startWinW = 0
        var startWinH = 0
        var startOffX = 0f
        var startOffY = 0f

        handleView.setOnTouchListener { _, event ->
            if (OverlayState.isCameraLocked.value) return@setOnTouchListener false
            val params = layoutParams ?: return@setOnTouchListener false
            val root = container ?: return@setOnTouchListener false
            val pView = previewView ?: return@setOnTouchListener false
            val lp = pView.layoutParams as FrameLayout.LayoutParams

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startWinX = params.x
                    startWinY = params.y
                    startWinW = params.width
                    startWinH = params.height
                    startOffX = previewOffsetX
                    startOffY = previewOffsetY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val minW = dp(90)
                    val minH = dp(75)
                    val maxH = (screenHeight * 0.75f).roundToInt()

                    when (side) {
                        EdgeSide.TOP -> {
                            val dy = (event.rawY - startRawY).roundToInt()
                            val maxExpandUp = startWinY
                            val clampedDy = dy.coerceIn(-maxExpandUp, startWinH - minH)
                            val newH = (startWinH - clampedDy).coerceIn(minH, maxH)
                            val appliedDy = startWinH - newH

                            params.y = startWinY + appliedDy
                            params.height = newH
                            if (lp.height < newH) {
                                lp.height = newH
                                pView.layoutParams = lp
                            }
                            // Shift preview opposite to container center shift so image stays frozen while top crops
                            val maxPanY = ((lp.height - newH) / 2f).coerceAtLeast(0f)
                            previewOffsetY = (startOffY - appliedDy / 2f).coerceIn(-maxPanY, maxPanY)
                            pView.translationY = previewOffsetY
                        }
                        EdgeSide.BOTTOM -> {
                            val dy = (event.rawY - startRawY).roundToInt()
                            val maxBottomH = (screenHeight - startWinY).coerceAtMost(maxH)
                            val newH = (startWinH + dy).coerceIn(minH, maxBottomH)
                            val appliedDh = newH - startWinH

                            params.height = newH
                            if (lp.height < newH) {
                                lp.height = newH
                                pView.layoutParams = lp
                            }
                            val maxPanY = ((lp.height - newH) / 2f).coerceAtLeast(0f)
                            previewOffsetY = (startOffY - appliedDh / 2f).coerceIn(-maxPanY, maxPanY)
                            pView.translationY = previewOffsetY
                        }
                        EdgeSide.LEFT -> {
                            val dx = (event.rawX - startRawX).roundToInt()
                            val maxExpandLeft = startWinX
                            val clampedDx = dx.coerceIn(-maxExpandLeft, startWinW - minW)
                            val newW = (startWinW - clampedDx).coerceIn(minW, screenWidth)
                            val appliedDx = startWinW - newW

                            params.x = startWinX + appliedDx
                            params.width = newW
                            if (lp.width < newW) {
                                lp.width = newW
                                pView.layoutParams = lp
                            }
                            val maxPanX = ((lp.width - newW) / 2f).coerceAtLeast(0f)
                            previewOffsetX = (startOffX - appliedDx / 2f).coerceIn(-maxPanX, maxPanX)
                            pView.translationX = previewOffsetX
                        }
                        EdgeSide.RIGHT -> {
                            val dx = (event.rawX - startRawX).roundToInt()
                            val maxRightW = (screenWidth - startWinX).coerceAtMost(screenWidth)
                            val newW = (startWinW + dx).coerceIn(minW, maxRightW)
                            val appliedDw = newW - startWinW

                            params.width = newW
                            if (lp.width < newW) {
                                lp.width = newW
                                pView.layoutParams = lp
                            }
                            val maxPanX = ((lp.width - newW) / 2f).coerceAtLeast(0f)
                            previewOffsetX = (startOffX - appliedDw / 2f).coerceIn(-maxPanX, maxPanX)
                            pView.translationX = previewOffsetX
                        }
                    }

                    windowManager.updateViewLayout(root, params)
                    syncCornerButtons()
                    true
                }
                else -> true
            }
        }
    }

    private fun setupCornerControlOverlays() {
        val btnSize = dp(32)

        // 1) Top-Left Lock/Unlock Button (always tappable right on FaceCam's top-left corner)
        val lockBtn = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setOnClickListener {
                OverlayState.isCameraLocked.value = !OverlayState.isCameraLocked.value
            }
        }
        val lockParams = WindowManager.LayoutParams(
            btnSize,
            btnSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        // 2) Top-Right Pencil Launcher Button (launches or toggles Annotation Tool right from FaceCam)
        val pencilBtn = TextView(this).apply {
            text = "✎"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#88161B26"))
                setStroke(dp(1), Color.parseColor("#AA00E5FF"))
            }
            setOnClickListener {
                if (!OverlayState.isAnnotationRunning.value) {
                    ContextCompat.startForegroundService(
                        this@CameraOverlayService,
                        Intent(this@CameraOverlayService, AnnotationOverlayService::class.java)
                    )
                } else {
                    OverlayState.toggleAnnotationSignal.value += 1
                }
            }
        }
        val pencilParams = WindowManager.LayoutParams(
            btnSize,
            btnSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        lockButtonOverlay = lockBtn
        lockButtonParams = lockParams
        pencilButtonOverlay = pencilBtn
        pencilButtonParams = pencilParams

        windowManager.addView(lockBtn, lockParams)
        windowManager.addView(pencilBtn, pencilParams)
        updateLockButtonStyle(OverlayState.isCameraLocked.value)
        syncCornerButtons()
    }

    private fun updateLockButtonStyle(locked: Boolean) {
        val btn = lockButtonOverlay ?: return
        btn.text = if (locked) "🔒" else "🔓"
        btn.alpha = if (locked) 0.55f else 0.95f
        btn.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (locked) {
                setColor(Color.parseColor("#88161B26"))
                setStroke(dp(1), Color.parseColor("#AA00FF9D"))
            } else {
                setColor(Color.parseColor("#CC161B26"))
                setStroke(dp(1), Color.parseColor("#FFFFE600"))
            }
        }
        pencilButtonOverlay?.alpha = if (locked) 0.65f else 0.95f
    }

    private fun syncCornerButtons() {
        val cam = layoutParams ?: return
        val margin = dp(6)
        val btnSize = dp(32)

        lockButtonOverlay?.let { btn ->
            lockButtonParams?.let { lp ->
                lp.x = (cam.x + margin).coerceIn(0, screenWidth - btnSize)
                lp.y = (cam.y + margin).coerceIn(0, screenHeight - btnSize)
                try {
                    windowManager.updateViewLayout(btn, lp)
                } catch (_: Exception) {
                }
            }
        }

        pencilButtonOverlay?.let { btn ->
            pencilButtonParams?.let { lp ->
                lp.x = (cam.x + cam.width - btnSize - margin).coerceIn(0, screenWidth - btnSize)
                lp.y = (cam.y + margin).coerceIn(0, screenHeight - btnSize)
                try {
                    windowManager.updateViewLayout(btn, lp)
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun buildWindowFlags(locked: Boolean): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (locked) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return flags
    }

    private fun applyLockVisuals(locked: Boolean) {
        val visibility = if (locked) View.GONE else View.VISIBLE
        borderView?.visibility = visibility
        resizeHandle?.visibility = visibility
        cropTopHandle?.visibility = visibility
        cropBottomHandle?.visibility = visibility
        cropLeftHandle?.visibility = visibility
        cropRightHandle?.visibility = visibility
        updateLockButtonStyle(locked)
    }

    private fun resetToProportionalFrame(winWidth: Int, winHeight: Int) {
        val pView = previewView ?: return
        val newPreviewHeight = max(winHeight, (winWidth * 4) / 3)
        val lp = pView.layoutParams as FrameLayout.LayoutParams
        lp.width = winWidth
        lp.height = newPreviewHeight
        pView.layoutParams = lp

        previewOffsetX = 0f
        pView.translationX = 0f
        val maxPan = ((newPreviewHeight - winHeight) / 2f).coerceAtLeast(0f)
        previewOffsetY = OverlayState.facePanRatio.value * maxPan
        pView.translationY = previewOffsetY
    }

    private fun applyFacePan() {
        val params = layoutParams ?: return
        val pView = previewView ?: return
        val maxPan = ((pView.layoutParams.height - params.height) / 2f).coerceAtLeast(0f)
        previewOffsetY = OverlayState.facePanRatio.value * maxPan
        pView.translationY = previewOffsetY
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
        resetToProportionalFrame(newWidth, newHeight)
        windowManager.updateViewLayout(root, params)
        syncCornerButtons()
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
        listOf(lockButtonOverlay, pencilButtonOverlay, container).forEach { view ->
            view?.let {
                try {
                    windowManager.removeView(it)
                } catch (_: Exception) {
                }
            }
        }
        lockButtonOverlay = null
        pencilButtonOverlay = null
        container = null
        previewView = null
        super.onDestroy()
    }
}
