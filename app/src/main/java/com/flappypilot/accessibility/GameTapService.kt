package com.flappypilot.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.atomic.AtomicLong
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.flappypilot.Diagnostics
import com.flappypilot.control.FlightController

class GameTapService : AccessibilityService() {
    private var windowManager: WindowManager? = null
    private var overlay: DetectionOverlay? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    // 0 means no gesture in flight; otherwise the dispatch time in elapsedRealtime milliseconds.
    private val gestureInFlightSinceMs = AtomicLong(0L)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() {
        stopAutopilotIfRunning("Служба специальных возможностей прервана · автопилот выключен")
        Diagnostics.event("ACCESSIBILITY", "Service interrupted; autopilot stopped")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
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
            Diagnostics.event("ACCESSIBILITY", "Service connected; FLAG_NOT_TOUCHABLE overlay ready")
            view.update(null, 0f, "ОЖИДАНИЕ КАДРА")
        } catch (e: Exception) {
            overlayReady = false
            overlay = null
            FlightController.lastStatus = "Ошибка оверлея: ${e.javaClass.simpleName}"
            Diagnostics.event("ERROR", "Overlay create failed: " + e.javaClass.simpleName + ": " + e.message)
            Log.e(TAG, "Could not create accessibility overlay", e)
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopAutopilotIfRunning("Служба специальных возможностей отключена · автопилот выключен")
        return super.onUnbind(intent)
    }

    private fun stopAutopilotIfRunning(reason: String) {
        if (FlightController.autopilotEnabled) FlightController.stopAutopilot(reason)
    }

    override fun onDestroy() {
        stopAutopilotIfRunning("Служба специальных возможностей остановлена")
        overlayReady = false
        try { overlay?.let { windowManager?.removeView(it) } }
        catch (e: Exception) { Log.e(TAG, "Could not remove overlay", e) }
        overlay = null
        windowManager = null
        if (instance === this) instance = null
        Diagnostics.event("ACCESSIBILITY", "Service destroyed")
        super.onDestroy()
    }

    fun updateOverlay(detection: FlightController.Detection?, confidence: Float, status: String) {
        overlay?.update(detection, confidence, status)
    }

    fun tap(captureTimestampNanos: Long) {
        // dispatchGesture is marshalled to the service main thread; the frame timestamp
        // is retained so the measured frame-to-gesture latency includes this queueing.
        mainHandler.post {
            // The decision was made on a frame earlier; the user may have switched autopilot off since then.
            if (!FlightController.autopilotEnabled) {
                Diagnostics.event("TAP_SKIPPED", "autopilot disabled before dispatch")
                return@post
            }
            val nowMs = SystemClock.elapsedRealtime()
            val busySince = gestureInFlightSinceMs.get()
            if (busySince != 0L) {
                val elapsed = nowMs - busySince
                if (elapsed >= GESTURE_IN_FLIGHT_TIMEOUT_MS) {
                    Diagnostics.event("GESTURE_TIMEOUT", "Previous gesture callback missing after ${elapsed}ms; stopping to prevent overlap")
                    FlightController.stopAutopilot("Android не завершил предыдущее касание · автопилот остановлен")
                } else {
                    Diagnostics.event("TAP_SKIPPED", "previous gesture still in flight (${elapsed}ms)")
                }
                return@post
            }
            gestureInFlightSinceMs.set(nowMs)
            val dispatchAt = SystemClock.elapsedRealtimeNanos()
            val frameToGestureMs = ((dispatchAt - captureTimestampNanos).coerceAtLeast(0L) / 1_000_000L)
            Diagnostics.recordGestureDispatch(frameToGestureMs)
            try {
                val dm = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
                val path = Path().apply { moveTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.55f) }
                val accepted = dispatchGesture(
                    GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 45)).build(),
                    object : GestureResultCallback() {
                        override fun onCompleted(gesture: GestureDescription?) {
                            val duration = (SystemClock.elapsedRealtimeNanos() - dispatchAt) / 1_000_000L
                            gestureInFlightSinceMs.set(0L)
                            Diagnostics.recordGestureResult(true, duration)
                            FlightController.lastStatus = "Касание выполнено Android"
                        }
                        override fun onCancelled(gesture: GestureDescription?) {
                            val duration = (SystemClock.elapsedRealtimeNanos() - dispatchAt) / 1_000_000L
                            gestureInFlightSinceMs.set(0L)
                            Diagnostics.recordGestureResult(false, duration)
                            FlightController.onGestureCancelled()
                            FlightController.lastStatus = "Android отменил касание · повтор ограничен cooldown"
                        }
                    }, null
                )
                FlightController.lastStatus = if (accepted) "Android принял касание · выполнение" else "Android отклонил касание"
                if (!accepted) {
                    gestureInFlightSinceMs.set(0L)
                    Diagnostics.recordGestureRejected("dispatchGesture returned false")
                }
                Diagnostics.event(if (accepted) "TAP" else "TAP_ERROR", "dispatchGesture accepted=$accepted")
                if (!accepted) FlightController.stopAutopilot("Android отклонил касание")
            } catch (e: Exception) {
                gestureInFlightSinceMs.set(0L)
                Diagnostics.recordGestureRejected("dispatchGesture exception: ${e.javaClass.simpleName}")
                FlightController.stopAutopilot("Ошибка отправки касания: ${e.javaClass.simpleName}")
                Diagnostics.event("TAP_ERROR", "Gesture exception: ${e.javaClass.simpleName}: ${e.message}")
                Log.e(TAG, "Gesture dispatch failed", e)
            }
        }
    }

    private class DetectionOverlay(context: GameTapService) : View(context) {
        @Volatile private var detection: FlightController.Detection? = null
        @Volatile private var currentConfidence = 0f
        @Volatile private var currentStatus = "ОЖИДАНИЕ КАДРА"
        private val updatePosted = java.util.concurrent.atomic.AtomicBoolean(false)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; textSize = 27f; color = Color.WHITE }

        fun update(newDetection: FlightController.Detection?, confidence: Float, status: String) {
            // Publish the newest frame immediately; enqueue at most one UI refresh.
            // This prevents a backlog of stale overlay updates when detection is slower
            // than the screen refresh rate.
            detection = newDetection
            currentConfidence = confidence
            currentStatus = status
            if (updatePosted.compareAndSet(false, true)) {
                post {
                    updatePosted.set(false)
                    invalidate()
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            // Keep diagnostics visible during autopilot; the overlay is non-touchable.
            if (!FlightController.debugOverlayEnabled) return
            val d = detection
            if (d != null) {
                canvas.save()
                canvas.scale(FlightController.overlayScale, FlightController.overlayScale)
                paint.color = Color.MAGENTA // Avoid feeding a red detector outline back as a false bird candidate.
                canvas.drawRect(rect(d.birdBox), paint)
                paint.color = Color.CYAN
                canvas.drawRect(rect(d.upperCap), paint)
                canvas.drawRect(rect(d.lowerCap), paint)
                paint.color = Color.YELLOW
                canvas.drawLine(0f, d.targetY, width / FlightController.overlayScale, d.targetY, paint)
                canvas.restore()
                paint.style = Paint.Style.FILL
                paint.color = Color.argb(190, 0, 0, 0)
                canvas.drawRoundRect(RectF(12f, 42f, width - 12f, 126f), 10f, 10f, paint)
                textPaint.color = Color.WHITE
                canvas.drawText("hatBaseY=${d.birdReferenceY.toInt()} targetY=${d.targetY.toInt()} · ${(currentConfidence * 100).toInt()}%", 25f, 78f, textPaint)
                canvas.drawText(currentStatus.take(48), 25f, 111f, textPaint)
                paint.style = Paint.Style.STROKE
            } else {
                paint.style = Paint.Style.FILL
                paint.color = Color.argb(190, 0, 0, 0)
                canvas.drawRoundRect(RectF(12f, 42f, width - 12f, 96f), 10f, 10f, paint)
                textPaint.color = Color.WHITE
                canvas.drawText(currentStatus.take(48), 25f, 78f, textPaint)
            }
        }

        private fun rect(box: FlightController.Box) = RectF(box.left, box.top, box.right, box.bottom)
    }

    companion object {
        private const val TAG = "FlappyPilotOverlay"
        @Volatile var instance: GameTapService? = null
        @Volatile var overlayReady = false
        private const val GESTURE_IN_FLIGHT_TIMEOUT_MS = 300L
    }
}
