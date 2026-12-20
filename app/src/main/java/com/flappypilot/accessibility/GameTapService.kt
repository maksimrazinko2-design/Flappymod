
package com.flappypilot.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.flappypilot.Diagnostics
import com.flappypilot.control.FlightController

class GameTapService : AccessibilityService() {

    private var windowManager: WindowManager? = null
    private var overlay: DetectionOverlay? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlayReady = false

        try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            windowManager = wm

            val view = DetectionOverlay(this)
            view.setBackgroundColor(Color.TRANSPARENT)
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO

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

            wm.addView(view, params)

            overlay = view
            overlayReady = true

            FlightController.lastStatus = "Оверлей подключён"
            Diagnostics.event("ACCESSIBILITY", "Service connected; overlay ready")
            Log.i(TAG, "Accessibility overlay successfully added")
            view.update(null, 0f, "ОЖИДАНИЕ КАДРА")
        } catch (e: Exception) {
            overlayReady = false
            overlay = null

            val message = "Ошибка оверлея: ${e.javaClass.simpleName}"
            FlightController.lastStatus = message

            Log.e(TAG, "Could not create accessibility overlay", e)
        }
    }

    override fun onDestroy() {
        overlayReady = false

        try {
            overlay?.let { view ->
                windowManager?.removeView(view)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not remove overlay", e)
        }

        overlay = null
        windowManager = null

        if (instance === this) {
            instance = null
        }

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
        try {
            val dm = android.util.DisplayMetrics()

            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager)
                .defaultDisplay.getRealMetrics(dm)

            val path = Path().apply {
                moveTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.55f)
            }

            val stroke = GestureDescription.StrokeDescription(path, 0, 45)

            val accepted = dispatchGesture(
                GestureDescription.Builder()
                    .addStroke(stroke)
                    .build(),
                object : GestureResultCallback() {
                    override fun onCompleted(gesture: GestureDescription?) {
                        FlightController.lastStatus = "Касание выполнено Android"
                        Diagnostics.event("TAP", "Android completed gesture")
                        Log.i(TAG, "Tap gesture completed")
                    }

                    override fun onCancelled(gesture: GestureDescription?) {
                        FlightController.lastStatus = "Android отменил касание · повторная попытка"
                        Diagnostics.event("TAP_ERROR", "Android cancelled gesture")
                        Log.w(TAG, "Tap gesture was cancelled")
                    }
                },
                null
            )

            if (accepted) {
                FlightController.lastStatus = "Android принял касание · выполнение"
                Diagnostics.event("TAP", "Android accepted gesture")
                Log.i(TAG, "Tap gesture accepted")
            } else {
                FlightController.lastStatus = "Android не принял касание · повторная попытка"
                Diagnostics.event("TAP_ERROR", "Android rejected gesture")
                Log.w(TAG, "Tap gesture was rejected")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gesture dispatch failed", e)
            FlightController.lastStatus = "Ошибка отправки касания · автопилот ожидает"
            Diagnostics.event("TAP_ERROR", "Gesture exception: " + e.javaClass.simpleName + ": " + e.message)
        }
    }

    private class DetectionOverlay(context: GameTapService) : View(context) {

        @Volatile
        private var detection: FlightController.Detection? = null

        @Volatile
        private var currentConfidence = 0f

        @Volatile
        private var currentStatus = "ОЖИДАНИЕ КАДРА"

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

            if (d != null) {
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

                // Жёлтая линия — центр прохода.
                paint.color = Color.YELLOW
                canvas.drawLine(
                    d.pipeLeft,
                    d.gapY,
                    d.pipeRight,
                    d.gapY,
                    paint
                )
            }

            // Диагностическая панель отображается даже без распознавания.
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(210, 0, 0, 0)

            canvas.drawRoundRect(
                RectF(16f, 50f, width - 16f, 145f),
                12f,
                12f,
                paint
            )

            textPaint.color = if (d == null) Color.RED else Color.GREEN

            val firstLine = if (d == null) {
                "НЕТ РАСПОЗНАВАНИЯ"
            } else {
                "РАСПОЗНАНО · ${(currentConfidence * 100).toInt()}%"
            }

            canvas.drawText(firstLine, 30f, 87f, textPaint)

            textPaint.color = Color.WHITE
            canvas.drawText(
                currentStatus.take(42),
                30f,
                125f,
                textPaint
            )

            paint.style = Paint.Style.STROKE
        }
    }

    companion object {
        private const val TAG = "FlappyPilotOverlay"

        @Volatile
        var instance: GameTapService? = null

        @Volatile
        var overlayReady: Boolean = false
    }
}
