package com.facecam.streamstudio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Range
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF00E5FF),
                    secondary = Color(0xFFFF2D55),
                    background = Color(0xFF0F1117),
                    surface = Color(0xFF1A1D27)
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    FaceCamStudioScreen()
                }
            }
        }
    }
}

@Composable
fun FaceCamStudioScreen() {
    val context = LocalContext.current
    val lifecycleOwner = context as LifecycleOwner

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Optional on Android 13+; service still runs */ }

    val heightPercent by OverlayState.heightPercent.collectAsState()
    val isMirrored by OverlayState.isMirrored.collectAsState()
    val brightnessBoost by OverlayState.brightnessBoost.collectAsState()
    val facePanRatio by OverlayState.facePanRatio.collectAsState()
    val isCameraLocked by OverlayState.isCameraLocked.collectAsState()
    val isCameraOverlayRunning by OverlayState.isCameraOverlayRunning.collectAsState()
    val isAnnotationRunning by OverlayState.isAnnotationRunning.collectAsState()

    var splitScreenCleanMode by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun requestOverlayPermissionIfNeeded(): Boolean {
        if (!Settings.canDrawOverlays(context)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
            context.startActivity(intent)
            return false
        }
        return true
    }

    fun toggleCameraOverlay() {
        if (isCameraOverlayRunning) {
            context.stopService(Intent(context, CameraOverlayService::class.java))
        } else {
            if (!hasCameraPermission) {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                return
            }
            if (!requestOverlayPermissionIfNeeded()) return
            ContextCompat.startForegroundService(
                context,
                Intent(context, CameraOverlayService::class.java)
            )
        }
    }

    fun toggleAnnotationOverlay() {
        if (isAnnotationRunning) {
            context.stopService(Intent(context, AnnotationOverlayService::class.java))
        } else {
            if (!requestOverlayPermissionIfNeeded()) return
            ContextCompat.startForegroundService(
                context,
                Intent(context, AnnotationOverlayService::class.java)
            )
        }
    }

    if (splitScreenCleanMode && hasCameraPermission && !isCameraOverlayRunning) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            InAppSmartCameraPreview(
                lifecycleOwner = lifecycleOwner,
                isMirrored = isMirrored,
                brightnessBoost = brightnessBoost,
                modifier = Modifier.fillMaxSize()
            )
            FilledTonalButton(
                onClick = { splitScreenCleanMode = false },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(12.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.55f),
                    contentColor = Color.White
                )
            ) {
                Text("Controls", fontSize = 12.sp)
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "FaceCam Stream Studio",
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height((220 * (heightPercent / 0.35f)).coerceIn(140f, 280f).dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF141720)),
            contentAlignment = Alignment.Center
        ) {
            when {
                !hasCameraPermission -> {
                    Button(onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) }) {
                        Text("Grant Camera Permission")
                    }
                }
                isCameraOverlayRunning -> {
                    Text(
                        text = if (isCameraLocked) {
                            "FaceCam LOCKED (100% Solid Quality)\nTap 🔒 on top-left corner anytime to unlock"
                        } else {
                            "FaceCam UNLOCKED\nDrag to move • Drag outer edge bars to crop • Drag ⤡ to resize\nTap 🔓 top-left to Lock • Tap ✎ top-right for Pencil"
                        },
                        color = if (isCameraLocked) Color(0xFF00FF9D) else Color(0xFF00E5FF),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
                else -> {
                    InAppSmartCameraPreview(
                        lifecycleOwner = lifecycleOwner,
                        isMirrored = isMirrored,
                        brightnessBoost = brightnessBoost,
                        modifier = Modifier.fillMaxSize()
                    )
                    Text(
                        text = "Pinch: Zoom • Drag: Pan",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 11.sp,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Stream Overlays", fontWeight = FontWeight.SemiBold, color = Color.White)

                Button(
                    onClick = { toggleCameraOverlay() },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isCameraOverlayRunning) Color(0xFFFF2D55) else Color(0xFF00E5FF),
                        contentColor = if (isCameraOverlayRunning) Color.White else Color.Black
                    )
                ) {
                    Text(
                        text = if (isCameraOverlayRunning) "Stop Floating FaceCam" else "Launch Floating FaceCam (Mode B)",
                        fontWeight = FontWeight.Bold
                    )
                }

                if (isCameraOverlayRunning) {
                    FilledTonalButton(
                        onClick = { OverlayState.isCameraLocked.value = !isCameraLocked },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = if (isCameraLocked) Color(0xFF1F3B2C) else Color(0xFF282C3A),
                            contentColor = if (isCameraLocked) Color(0xFF00FF9D) else Color.White
                        )
                    ) {
                        Text(
                            text = if (isCameraLocked) "🔒 Locked (Tap to Unlock)" else "🔓 Unlocked (Tap to Lock)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Button(
                    onClick = { toggleAnnotationOverlay() },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isAnnotationRunning) Color(0xFFFF2D55) else Color(0xFFFFE600),
                        contentColor = Color.Black
                    )
                ) {
                    Text(
                        text = if (isAnnotationRunning) "Stop Screen Annotation Tool" else "Launch Screen Annotation Tool",
                        fontWeight = FontWeight.Bold
                    )
                }

                OutlinedButton(
                    onClick = { splitScreenCleanMode = true },
                    enabled = hasCameraPermission && !isCameraOverlayRunning,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Mode A: Clean Split-Screen Preview")
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val pct = (heightPercent * 100).roundToInt()
                Text(
                    text = "Top Strip Preset: $pct% Cam / ${100 - pct}% App",
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "20/80" to 0.20f,
                        "30/70" to 0.30f,
                        "40/60" to 0.40f,
                        "50/50" to 0.50f
                    ).forEach { (label, ratio) ->
                        val selected = kotlin.math.abs(heightPercent - ratio) < 0.01f
                        FilledTonalButton(
                            onClick = {
                                OverlayState.heightPercent.value = ratio
                                OverlayState.snapToTopSignal.value += 1
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = if (selected) Color(0xFF00E5FF) else Color(0xFF282C3A),
                                contentColor = if (selected) Color.Black else Color.White
                            )
                        ) {
                            Text(label, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }

                Slider(
                    value = heightPercent,
                    onValueChange = {
                        OverlayState.heightPercent.value = it
                        OverlayState.snapToTopSignal.value += 1
                    },
                    valueRange = 0.20f..0.55f
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Camera Framing & Look", fontWeight = FontWeight.SemiBold, color = Color.White)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Mirror / Flip Front Camera", color = Color.White)
                    Switch(
                        checked = isMirrored,
                        onCheckedChange = { OverlayState.isMirrored.value = it }
                    )
                }

                Text(
                    text = "Face Vertical Position: ${(facePanRatio * 100).roundToInt()}%",
                    color = Color.White,
                    fontSize = 14.sp
                )
                Slider(
                    value = facePanRatio,
                    onValueChange = { OverlayState.facePanRatio.value = it },
                    valueRange = -1.0f..1.0f
                )

                Text(
                    text = "Brightness Boost: ${(brightnessBoost * 100).roundToInt()}%",
                    color = Color.White,
                    fontSize = 14.sp
                )
                Slider(
                    value = brightnessBoost,
                    onValueChange = { OverlayState.brightnessBoost.value = it },
                    valueRange = -1.0f..1.0f
                )
            }
        }

        Text(
            text = "Battery Saver Active: 720p @ 30fps Opaque Pipeline • Zero Mic Access.",
            color = Color.Gray,
            fontSize = 12.sp
        )
    }
}

@OptIn(ExperimentalCamera2Interop::class)
@SuppressLint("ClickableViewAccessibility")
@Composable
fun InAppSmartCameraPreview(
    lifecycleOwner: LifecycleOwner,
    isMirrored: Boolean,
    brightnessBoost: Float,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    LaunchedEffect(isMirrored) {
        previewViewRef?.scaleX = if (isMirrored) -1f else 1f
    }

    LaunchedEffect(brightnessBoost, boundCamera) {
        val cam = boundCamera ?: return@LaunchedEffect
        val range = cam.cameraInfo.exposureState.exposureCompensationRange
        if (range.upper > range.lower) {
            val normalized = (brightnessBoost + 1f) / 2f
            val index = (range.lower + normalized * (range.upper - range.lower))
                .roundToInt()
                .coerceIn(range.lower, range.upper)
            cam.cameraControl.setExposureCompensationIndex(index)
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val container = FrameLayout(ctx).apply {
                clipChildren = true
                clipToPadding = true
            }

            val previewView = PreviewView(ctx).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
                scaleX = if (isMirrored) -1f else 1f
            }
            previewViewRef = previewView

            val screenWidth = ctx.resources.displayMetrics.widthPixels
            val tallHeight = (screenWidth * 4) / 3
            container.addView(
                previewView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    tallHeight,
                    Gravity.CENTER
                )
            )

            var currentZoom = 1f
            var panY = 0f
            var lastY = 0f
            var isScaling = false

            val scaleDetector = ScaleGestureDetector(
                ctx,
                object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                        isScaling = true
                        return true
                    }

                    override fun onScale(detector: ScaleGestureDetector): Boolean {
                        val cam = boundCamera ?: return false
                        val state = cam.cameraInfo.zoomState.value ?: return false
                        currentZoom = (currentZoom * detector.scaleFactor)
                            .coerceIn(state.minZoomRatio, state.maxZoomRatio)
                        cam.cameraControl.setZoomRatio(currentZoom)
                        return true
                    }

                    override fun onScaleEnd(detector: ScaleGestureDetector) {
                        isScaling = false
                    }
                }
            )

            container.setOnTouchListener { view, event ->
                scaleDetector.onTouchEvent(event)
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> lastY = event.y
                    MotionEvent.ACTION_MOVE -> {
                        if (!isScaling && event.pointerCount == 1) {
                            val dy = event.y - lastY
                            lastY = event.y
                            val maxPan = ((previewView.height - view.height) / 2f).coerceAtLeast(0f)
                            panY = (panY + dy).coerceIn(-maxPan, maxPan)
                            previewView.translationY = panY
                        }
                    }
                }
                true
            }

            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
            cameraProviderFuture.addListener({
                val provider = cameraProviderFuture.get()
                val resSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(720, 960),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()
                val previewBuilder = Preview.Builder().setResolutionSelector(resSelector)
                Camera2Interop.Extender(previewBuilder)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(24, 30))
                val preview = previewBuilder.build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                try {
                    provider.unbindAll()
                    val cam = provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_FRONT_CAMERA,
                        preview
                    )
                    boundCamera = cam
                    var appliedMinZoom = false
                    cam.cameraInfo.zoomState.observe(lifecycleOwner) { zoomState ->
                        if (!appliedMinZoom) {
                            appliedMinZoom = true
                            currentZoom = zoomState.minZoomRatio
                            cam.cameraControl.setZoomRatio(zoomState.minZoomRatio)
                        }
                    }
                } catch (_: Exception) {
                }
            }, ContextCompat.getMainExecutor(ctx))

            container
        }
    )
}
