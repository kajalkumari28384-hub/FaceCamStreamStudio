package com.facecam.streamstudio

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.WindowManager
import android.widget.FrameLayout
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
    val isCameraOverlayRunning = MutableStateFlow(false)
    val isAnnotationRunning = MutableStateFlow(false)
}

class CameraOverlayService : LifecycleService() {

    private lateinit var windowManager: WindowManager
    private var container: FrameLayout? = null
    private var previewView: PreviewView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var currentZoomRatio = 1.0f
    private var panY = 0f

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
        val channel = NotificationChannel(
            channelId,
            "FaceCam Top Overlay",
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("FaceCam Overlay Active")
            .setContentText("Pinch camera to zoom • Drag vertically to frame")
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
        val overlayHeight = (screenHeight * OverlayState.heightPercent.value).roundToInt()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            clipChildren = true
            clipToPadding = true
        }

        val previewHeight = max((screenWidth * 4) / 3, (screenHeight * 0.65f).roundToInt())
        val preview = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            scaleX = if (OverlayState.isMirrored.value) -1f else 1f
        }

        root.addView(
            preview,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                previewHeight,
                Gravity.CENTER
            )
        )

        var lastY = 0f
        var isScaling = false

        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    isScaling = true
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
                    isScaling = false
                }
            }
        )

        root.setOnTouchListener { view, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> lastY = event.y
                MotionEvent.ACTION_MOVE -> {
                    if (!isScaling && event.pointerCount == 1) {
                        val dy = event.y - lastY
                        lastY = event.y
                        val maxPan = ((preview.height - view.height) / 2f).coerceAtLeast(0f)
                        panY = (panY + dy).coerceIn(-maxPan, maxPan)
                        preview.translationY = panY
                    }
                }
            }
            true
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }

        container = root
        previewView = preview
        layoutParams = params
        windowManager.addView(root, params)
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
            OverlayState.heightPercent.collect { percent ->
                val params = layoutParams ?: return@collect
                val root = container ?: return@collect
                val newHeight = (screenHeight * percent).roundToInt()
                params.height = newHeight
                windowManager.updateViewLayout(root, params)

                val preview = previewView
                if (preview != null) {
                    val maxPan = ((preview.height - newHeight) / 2f).coerceAtLeast(0f)
                    panY = panY.coerceIn(-maxPan, maxPan)
                    preview.translationY = panY
                }
            }
        }

        lifecycleScope.launch {
            OverlayState.isMirrored.collect { mirrored ->
                previewView?.scaleX = if (mirrored) -1f else 1f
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
