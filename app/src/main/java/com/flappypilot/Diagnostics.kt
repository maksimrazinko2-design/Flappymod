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
    private var startedAt = System.currentTimeMillis()
    @Volatile var totalEvents: Long = 0
        private set
    fun reset() = synchronized(lock) { events.clear(); startedAt = System.currentTimeMillis(); totalEvents = 0; addLocked("SESSION", "Диагностическая сессия начата") }
    fun event(category: String, message: String) = synchronized(lock) { addLocked(category, message.replace("\n", " ").take(360)) }
    private fun addLocked(category: String, message: String) {
        val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        events.addLast("$time [$category] $message"); totalEvents++
        while (events.size > MAX_EVENTS) events.removeFirst()
    }
    fun export(context: Context): String = synchronized(lock) {
        buildString {
            appendLine("FLAPPYPILOT DIAGNOSTICS")
            appendLine("Created: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
            appendLine("Session started: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(startedAt)))
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Package: ${context.packageName}")
            appendLine("Autopilot: ${FlightController.autopilotEnabled}")
            appendLine("Status: ${FlightController.lastStatus}")
            appendLine("Frames: ${FlightController.framesReceived}")
            appendLine("Confidence: ${FlightController.confidence}")
            appendLine("BirdY: ${FlightController.lastBirdY}")
            appendLine("GapY: ${FlightController.lastGapY}")
            appendLine("FrameInfo: ${FlightController.frameInfo}")
            appendLine("Event count: $totalEvents")
            appendLine("--- EVENTS ---")
            appendLine(events.joinToString("\n").ifBlank { "No events recorded." })
        }
    }
}