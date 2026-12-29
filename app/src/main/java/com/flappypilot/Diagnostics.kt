package com.flappypilot

import android.content.Context
import android.os.Build
import com.flappypilot.control.FlightController
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Diagnostics {
    private const val MAX_EVENTS = 1800
    private val lock = Any()
    private val events = ArrayDeque<String>()
    private val frameAges = ArrayList<Long>()
    private val detectDurations = ArrayList<Long>()
    private val frameToGesture = ArrayList<Long>()
    private val gestureCallbackDurations = ArrayList<Long>()
    private var frameCount = 0L
    private var detectionFrameCount = 0L
    private var missCount = 0L
    private var tapCount = 0L
    private var cancelledCount = 0L
    private var completedCount = 0L
    private var rejectedCount = 0L
    @Volatile private var medianFrameToGestureCache: Long? = null
    private var startedAt = System.currentTimeMillis()
    private val eventFormat = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
    private val exportFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    @Volatile var totalEvents: Long = 0
        private set

    fun reset() = synchronized(lock) {
        events.clear(); frameAges.clear(); detectDurations.clear(); frameToGesture.clear(); gestureCallbackDurations.clear()
        frameCount = 0; detectionFrameCount = 0; missCount = 0; tapCount = 0; cancelledCount = 0; completedCount = 0; rejectedCount = 0; medianFrameToGestureCache = null
        startedAt = System.currentTimeMillis(); totalEvents = 0
        addLocked("SESSION", "Диагностическая сессия начата")
    }

    fun event(category: String, message: String) = synchronized(lock) { addLocked(category, message.replace("\n", " ").take(360)) }
    private fun addLocked(category: String, message: String) {
        val time = eventFormat.get().format(Date())
        events.add("$time [$category] $message"); totalEvents++
        while (events.size > MAX_EVENTS) events.removeFirst()
    }

    fun recordFrameAge(ageMs: Long) = synchronized(lock) {
        frameCount++; addSample(frameAges, ageMs.coerceAtLeast(0)); if (frameCount % 30L == 0L) addLocked("METRIC", "frameAgeMs=$ageMs")
    }
    fun recordDetectionFrame() = synchronized(lock) { detectionFrameCount++ }
    fun recordDetectDuration(durationMs: Long) = synchronized(lock) { addSample(detectDurations, durationMs.coerceAtLeast(0)) }
    fun recordMiss() = synchronized(lock) { missCount++ }
    fun recordGestureDispatch(frameAgeMs: Long) = synchronized(lock) {
        tapCount++; addSample(frameToGesture, frameAgeMs.coerceAtLeast(0))
        medianFrameToGestureCache = percentile(frameToGesture, .50)
        addLocked("GESTURE", "dispatch frameToGestureMs=$frameAgeMs")
    }
    fun recordGestureResult(completed: Boolean, durationMs: Long) = synchronized(lock) {
        addSample(gestureCallbackDurations, durationMs.coerceAtLeast(0))
        if (completed) completedCount++ else cancelledCount++
        addLocked(if (completed) "GESTURE_DONE" else "GESTURE_CANCELLED", "gestureDurationMs=$durationMs")
    }
    fun recordGestureRejected(reason: String) = synchronized(lock) {
        rejectedCount++
        addLocked("GESTURE_REJECTED", reason.take(180))
    }

    private fun addSample(list: ArrayList<Long>, value: Long) {
        list.add(value)
        if (list.size > 2000) list.removeAt(0)
    }
    private fun percentile(values: List<Long>, p: Double): Long? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        return sorted[((sorted.size - 1) * p).toInt()]
    }
    fun medianFrameToGestureMs(): Long? = medianFrameToGestureCache
    fun uiMetrics(): String = synchronized(lock) {
        "Кадр→жест: ${percentile(frameToGesture, .50) ?: "—"}/${percentile(frameToGesture, .90) ?: "—"} мс (медиана/p90) · detect p90 ${percentile(detectDurations, .90) ?: "—"} мс · промахи $missCount/$frameCount · попытки $tapCount · выполнено $completedCount · отмены $cancelledCount · отклонено $rejectedCount"
    }

    fun export(context: Context): String = synchronized(lock) {
        val missesPct = if (frameCount == 0L) 0.0 else missCount * 100.0 / frameCount
        buildString {
            appendLine("FLAPPYPILOT DIAGNOSTICS")
            appendLine("Created: ${exportFormat.format(Date())}")
            appendLine("Session started: ${exportFormat.format(Date(startedAt))}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Package: ${context.packageName}")
            appendLine("Autopilot: ${FlightController.autopilotEnabled}")
            appendLine("Status: ${FlightController.lastStatus}")
            appendLine("Frames: ${FlightController.framesReceived}")
            appendLine("Measured frames: $frameCount")
            appendLine("Processed detection frames: $detectionFrameCount")
            appendLine("Missed frames (detector + stale): $missCount (${"%.2f".format(Locale.US, missesPct)}%)")
            appendLine("Gesture dispatch attempts: $tapCount")
            appendLine("Completed gestures: $completedCount")
            appendLine("Cancelled gestures: $cancelledCount")
            appendLine("Rejected dispatch requests: $rejectedCount")
            appendLine("Frame age ms: median=${percentile(frameAges, .50) ?: "n/a"}, p90=${percentile(frameAges, .90) ?: "n/a"}")
            appendLine("Detect duration ms: median=${percentile(detectDurations, .50) ?: "n/a"}, p90=${percentile(detectDurations, .90) ?: "n/a"}")
            appendLine("Frame -> gesture ms: median=${percentile(frameToGesture, .50) ?: "n/a"}, p90=${percentile(frameToGesture, .90) ?: "n/a"}")
            appendLine("Gesture -> onCompleted/onCancelled ms: median=${percentile(gestureCallbackDurations, .50) ?: "n/a"}, p90=${percentile(gestureCallbackDurations, .90) ?: "n/a"}")
            appendLine("Confidence: ${FlightController.confidence}")
            appendLine("HatBaseY: ${FlightController.lastBirdY}")
            appendLine("GapY: ${FlightController.lastGapY}")
            appendLine("FrameInfo: ${FlightController.frameInfo}")
            appendLine("Event count: $totalEvents")
            appendLine("--- EVENTS ---")
            appendLine(events.joinToString("\n").ifBlank { "No events recorded." })
        }
    }
}
