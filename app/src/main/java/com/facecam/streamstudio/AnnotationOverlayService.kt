package com.facecam.streamstudio

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.*
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlin.math.*

class AnnotationOverlayService : LifecycleService() {

    enum class DrawTool { ARROW, RECTANGLE, CIRCLE }

    data class ShapeItem(
        val tool: DrawTool,
        val color: Int,
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float
    )

    private lateinit var windowManager: WindowManager
    private lateinit var canvasView: AnnotationCanvasView
    private lateinit var canvasParams: WindowManager.LayoutParams

    private lateinit var controlContainer: LinearLayout
    private lateinit var controlParams: WindowManager.LayoutParams
    private lateinit var triggerButton: TextView
    private lateinit var toolbarLayout: LinearLayout

    private var isDrawingMode = false
    private var activeTool = DrawTool.ARROW
    private var activeColor = Color.parseColor("#FF2D55")

    private val colorRed = Color.parseColor("#FF2D55")
    private val colorYellow = Color.parseColor("#FFE600")
    private val colorCyan = Color.parseColor("#00F0FF")

    private lateinit var btnArrow: TextView
    private lateinit var btnRect: TextView
    private lateinit var btnCircle: TextView
    private lateinit var btnCamLock: TextView
    private lateinit var dotRed: View
    private lateinit var dotYellow: View
    private lateinit var dotCyan: View

    override fun onCreate() {
        super.onCreate()
        OverlayState.isAnnotationRunning.value = true
        startForegroundServiceNotification()

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        setupCanvasOverlay()
        setupFloatingControls()
        observeSignals()
    }

    private fun startForegroundServiceNotification() {
        val channelId = "annotation_overlay_channel"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(channelId, "Screen Annotation", NotificationManager.IMPORTANCE_LOW)
        )

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Annotation Tool Ready")
            .setContentText("Tap pencil icon to draw on screen")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(1002, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1002, notification)
        }
    }

    private fun setupCanvasOverlay() {
        canvasView = AnnotationCanvasView(this)
        canvasParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(canvasView, canvasParams)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingControls() {
        val metrics = resources.displayMetrics
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        controlContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        triggerButton = TextView(this).apply {
            text = "✎"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            background = makeCircleBg(Color.parseColor("#CC161B26"), Color.parseColor("#00E5FF"), dp(2))
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        }

        toolbarLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(dp(6), dp(8), dp(6), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6161B26"))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.parseColor("#44FFFFFF"))
            }
        }

        btnArrow = makeToolButton("↗") { selectTool(DrawTool.ARROW) }
        btnRect = makeToolButton("▭") { selectTool(DrawTool.RECTANGLE) }
        btnCircle = makeToolButton("◯") { selectTool(DrawTool.CIRCLE) }

        dotRed = makeColorDot(colorRed) { selectColor(colorRed) }
        dotYellow = makeColorDot(colorYellow) { selectColor(colorYellow) }
        dotCyan = makeColorDot(colorCyan) { selectColor(colorCyan) }

        btnCamLock = makeToolButton("🔓") {
            val newLocked = !OverlayState.isCameraLocked.value
            OverlayState.isCameraLocked.value = newLocked
            updateCameraLockButton()
            if (!newLocked) {
                setDrawingMode(false)
            }
        }

        val btnClear = makeToolButton("🗑") { canvasView.clearAll() }
        val btnDone = makeToolButton("✓") { setDrawingMode(false) }.apply {
            setTextColor(Color.parseColor("#00FF9D"))
        }
        val btnClose = makeToolButton("✕") { stopSelf() }.apply {
            setTextColor(Color.parseColor("#FF5C5C"))
        }

        toolbarLayout.addView(btnArrow)
        toolbarLayout.addView(btnRect)
        toolbarLayout.addView(btnCircle)
        toolbarLayout.addView(makeDivider())
        toolbarLayout.addView(dotRed)
        toolbarLayout.addView(dotYellow)
        toolbarLayout.addView(dotCyan)
        toolbarLayout.addView(makeDivider())
        toolbarLayout.addView(btnCamLock)
        toolbarLayout.addView(btnClear)
        toolbarLayout.addView(btnDone)
        toolbarLayout.addView(btnClose)

        controlContainer.addView(triggerButton)
        controlContainer.addView(toolbarLayout)

        controlParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - dp(54)
            y = (screenHeight * 0.45f).roundToInt()
        }

        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var isDragging = false

        triggerButton.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = controlParams.x
                    startY = controlParams.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).roundToInt()
                    val dy = (event.rawY - downRawY).roundToInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val minSafeY = (screenHeight * 0.16f).roundToInt()
                        val maxSafeY = screenHeight - dp(80)
                        controlParams.x = (startX + dx).coerceIn(0, screenWidth - dp(50))
                        controlParams.y = (startY + dy).coerceIn(minSafeY, maxSafeY)
                        windowManager.updateViewLayout(controlContainer, controlParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        setDrawingMode(true)
                    }
                    true
                }
                else -> false
            }
        }

        updateToolHighlights()
        updateColorHighlights()
        updateCameraLockButton()
        windowManager.addView(controlContainer, controlParams)

        // When launched directly from FaceCam's top-right Pencil icon, open toolbar immediately!
        setDrawingMode(true)
    }

    private fun observeSignals() {
        var lastToggle = OverlayState.toggleAnnotationSignal.value
        lifecycleScope.launch {
            OverlayState.toggleAnnotationSignal.collect { count ->
                if (count != lastToggle) {
                    lastToggle = count
                    setDrawingMode(!isDrawingMode)
                }
            }
        }

        lifecycleScope.launch {
            OverlayState.isCameraLocked.collect {
                updateCameraLockButton()
            }
        }
    }

    private fun setDrawingMode(enabled: Boolean) {
        isDrawingMode = enabled
        triggerButton.visibility = if (enabled) View.GONE else View.VISIBLE
        toolbarLayout.visibility = if (enabled) View.VISIBLE else View.GONE
        if (enabled) {
            updateCameraLockButton()
        }

        canvasParams.flags = if (enabled) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        }
        windowManager.updateViewLayout(canvasView, canvasParams)
    }

    private fun updateCameraLockButton() {
        val locked = OverlayState.isCameraLocked.value
        btnCamLock.text = if (locked) "🔒" else "🔓"
        btnCamLock.background = if (locked) {
            makeCircleBg(Color.parseColor("#4000FF9D"), Color.parseColor("#00FF9D"), dp(1))
        } else {
            makeCircleBg(Color.parseColor("#33FFE600"), Color.parseColor("#FFE600"), dp(1))
        }
    }

    private fun selectTool(tool: DrawTool) {
        activeTool = tool
        updateToolHighlights()
    }

    private fun selectColor(color: Int) {
        activeColor = color
        updateColorHighlights()
    }

    private fun updateToolHighlights() {
        val activeBg = makeCircleBg(Color.parseColor("#4000E5FF"), Color.parseColor("#00E5FF"), dp(1))
        val idleBg = makeCircleBg(Color.TRANSPARENT, Color.TRANSPARENT, 0)
        btnArrow.background = if (activeTool == DrawTool.ARROW) activeBg else idleBg
        btnRect.background = if (activeTool == DrawTool.RECTANGLE) activeBg else idleBg
        btnCircle.background = if (activeTool == DrawTool.CIRCLE) activeBg else idleBg
    }

    private fun updateColorHighlights() {
        dotRed.background = makeCircleBg(colorRed, if (activeColor == colorRed) Color.WHITE else Color.TRANSPARENT, dp(2))
        dotYellow.background = makeCircleBg(colorYellow, if (activeColor == colorYellow) Color.WHITE else Color.TRANSPARENT, dp(2))
        dotCyan.background = makeCircleBg(colorCyan, if (activeColor == colorCyan) Color.WHITE else Color.TRANSPARENT, dp(2))
    }

    private fun makeToolButton(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(36)).apply {
                topMargin = dp(2)
                bottomMargin = dp(2)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeColorDot(color: Int, onClick: () -> Unit): View {
        return View(this).apply {
            background = makeCircleBg(color, Color.TRANSPARENT, 0)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeDivider(): View {
        return View(this).apply {
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(1)).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }
    }

    private fun makeCircleBg(fill: Int, stroke: Int, strokeWidth: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            if (strokeWidth > 0) setStroke(strokeWidth, stroke)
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
        OverlayState.isAnnotationRunning.value = false
        try {
            windowManager.removeView(controlContainer)
        } catch (_: Exception) {
        }
        try {
            windowManager.removeView(canvasView)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    inner class AnnotationCanvasView(context: Context) : View(context) {
        private val shapes = mutableListOf<ShapeItem>()
        private var currentShape: ShapeItem? = null

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(4).toFloat()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val arrowHeadPath = Path()

        fun clearAll() {
            shapes.clear()
            currentShape = null
            invalidate()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!isDrawingMode) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    currentShape = ShapeItem(
                        tool = activeTool,
                        color = activeColor,
                        startX = event.x,
                        startY = event.y,
                        endX = event.x,
                        endY = event.y
                    )
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    currentShape = currentShape?.copy(endX = event.x, endY = event.y)
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    currentShape?.let {
                        if (hypot((it.endX - it.startX).toDouble(), (it.endY - it.startY).toDouble()) > dp(8)) {
                            shapes.add(it)
                        }
                    }
                    currentShape = null
                    invalidate()
                }
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            for (shape in shapes) drawShape(canvas, shape)
            currentShape?.let { drawShape(canvas, it) }
        }

        private fun drawShape(canvas: Canvas, item: ShapeItem) {
            strokePaint.color = item.color
            when (item.tool) {
                DrawTool.ARROW -> drawArrow(canvas, item)
                DrawTool.RECTANGLE -> {
                    val left = min(item.startX, item.endX)
                    val top = min(item.startY, item.endY)
                    val right = max(item.startX, item.endX)
                    val bottom = max(item.startY, item.endY)
                    val rect = RectF(left, top, right, bottom)
                    fillPaint.color = Color.argb(38, Color.red(item.color), Color.green(item.color), Color.blue(item.color))
                    canvas.drawRoundRect(rect, dp(8).toFloat(), dp(8).toFloat(), fillPaint)
                    canvas.drawRoundRect(rect, dp(8).toFloat(), dp(8).toFloat(), strokePaint)
                }
                DrawTool.CIRCLE -> {
                    val left = min(item.startX, item.endX)
                    val top = min(item.startY, item.endY)
                    val right = max(item.startX, item.endX)
                    val bottom = max(item.startY, item.endY)
                    canvas.drawOval(RectF(left, top, right, bottom), strokePaint)
                }
            }
        }

        private fun drawArrow(canvas: Canvas, item: ShapeItem) {
            val dx = item.endX - item.startX
            val dy = item.endY - item.startY
            val angle = atan2(dy.toDouble(), dx.toDouble())
            val headLength = dp(20).toFloat()
            val headAngle = Math.toRadians(28.0)

            val shaftEndX = item.endX - (headLength * 0.6f * cos(angle)).toFloat()
            val shaftEndY = item.endY - (headLength * 0.6f * sin(angle)).toFloat()
            canvas.drawLine(item.startX, item.startY, shaftEndX, shaftEndY, strokePaint)

            val x1 = item.endX - headLength * cos(angle - headAngle).toFloat()
            val y1 = item.endY - headLength * sin(angle - headAngle).toFloat()
            val x2 = item.endX - headLength * cos(angle + headAngle).toFloat()
            val y2 = item.endY - headLength * sin(angle + headAngle).toFloat()

            arrowHeadPath.reset()
            arrowHeadPath.moveTo(item.endX, item.endY)
            arrowHeadPath.lineTo(x1, y1)
            arrowHeadPath.lineTo(x2, y2)
            arrowHeadPath.close()

            fillPaint.color = item.color
            canvas.drawPath(arrowHeadPath, fillPaint)
        }
    }
}
