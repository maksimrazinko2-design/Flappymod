
package com.flappypilot.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.flappypilot.control.FlightController

class GameTapService : AccessibilityService() {

    private var windowManager: WindowManager? = null
    private var overlay: DetectionOverlay? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this

        try {
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

            val view = DetectionOverlay()
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )

            params.gravity = Gravity.TOP or Gravity.START
            windowManager?.addView(view, params)
            overlay = view
        } catch (_: Exception) {
            overlay = null
        }
    }

    override fun onDestroy() {
        try {
            overlay?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {
        }

        overlay = null
        windowManager = null

        if (instance === this) instance = null
        super.onDestroy()
    }

    fun updateOverlay(
        detection: FlightController.Detection?,
        confidence: Float,
        status: String
    ) {
        overlay?.update(detection, confidence, status)
    }

    fun tap() {
        val dm = android.util.DisplayMetrics()

        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager)
            .defaultDisplay.getRealMetrics(dm)

        val path = Path().apply {
            moveTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.55f)
        }

        val stroke = GestureDescription.StrokeDescription(path, 0, 45)

        dispatchGesture(
            GestureDescription.Builder().addStroke(stroke).build(),
            null,
            null
        )
    }

    private class DetectionOverlay : View(instance) {

        @Volatile
        private var detection: FlightController.Detection? = null

        @Volatile
        private var currentConfidence = 0f

        @Volatile
        private var currentStatus = "Ожидание распознавания"

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
        }

        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            textSize = 30f
            color = Color.WHITE
        }

        fun update(
            newDetection: FlightController.Detection?,
            confidence: Float,
            status: String
        ) {
            post {
                detection = newDetection
                currentConfidence = confidence
                currentStatus = status
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)

            val d = detection

            if (d == null) {
                paint.color = Color.RED
                paint.style = Paint.Style.FILL
                canvas.drawRoundRect(
                    RectF(16f, 50f, width - 16f, 105f),
                    12f, 12f, paint
                )

                textPaint.color = Color.WHITE
                canvas.drawText(
                    "НЕТ РАСПОЗНАВАНИЯ",
                    30f, 87f, textPaint
                )
                paint.style = Paint.Style.STROKE
                return
            }

            // Синяя рамка — птица.
            paint.color = Color.BLUE
            canvas.drawRect(
                d.birdLeft,
                d.birdTop,
                d.birdRight,
                d.birdBottom,
                paint
            )

            // Зелёные рамки — верхняя и нижняя трубы.
            paint.color = Color.GREEN

            canvas.drawRect(
                d.pipeLeft,
                d.upperPipeTop,
                d.pipeRight,
                d.upperPipeBottom,
                paint
            )

            canvas.drawRect(
                d.pipeLeft,
                d.lowerPipeTop,
                d.pipeRight,
                d.lowerPipeBottom,
                paint
            )

            // Жёлтая линия — середина прохода.
            paint.color = Color.YELLOW
            canvas.drawLine(
                d.pipeLeft,
                d.gapY,
                d.pipeRight,
                d.gapY,
                paint
            )

            // Информация о распознавании.
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(190, 0, 0, 0)

            canvas.drawRoundRect(
                RectF(16f, 50f, width - 16f, 105f),
                12f, 12f, paint
            )

            textPaint.color = Color.WHITE
            canvas.drawText(
                "РАСПОЗНАНО · ${(currentConfidence * 100).toInt()}%",
                30f, 87f, textPaint
            )

            paint.style = Paint.Style.STROKE
        }
    }

    companion object {
        @Volatile
        var instance: GameTapService? = null
    }
}
