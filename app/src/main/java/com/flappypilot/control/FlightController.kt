package com.flappypilot.control

import android.content.Context
import com.flappypilot.Diagnostics
import kotlin.math.roundToInt

object FlightController {
    @Volatile var autopilotEnabled = false
    @Volatile var lastStatus = "Ожидание захвата экрана"
    @Volatile var lastBirdY = Float.NaN
    @Volatile var lastGapY = Float.NaN
    @Volatile var confidence = 0f
    @Volatile var framesReceived = 0L
    @Volatile var frameInfo = "Кадры ещё не поступали"
    @Volatile var overlayScale = 2f
    @Volatile var latestDetection: Detection? = null

    @Volatile var offsetFraction = 0.024f
    @Volatile var cooldownMs = 140L
    @Volatile var capSMin = 40
    @Volatile var capSMax = 170
    @Volatile var capVMin = 200
    @Volatile var capVMax = 255
    // Diagnostic overlay remains visible during autopilot; detector-safe colors prevent red-outline feedback.
    @Volatile var debugOverlayEnabled = true

    private val policy = FlightControlPolicy()
    private const val SAFE_GAP_MARGIN_FRACTION = 0.12f
    private var previousGap: PixelDetector.GapMemory? = null

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }
    data class Detection(
        val birdX: Float,
        /** Hat bottom + 1.7% frame-height offset; not the bird's geometric center. */
        val birdReferenceY: Float,
        val gapY: Float,
        val gapTop: Float,
        val gapBottom: Float,
        val confidence: Float,
        val birdBox: Box,
        val upperCap: Box,
        val lowerCap: Box,
        val targetY: Float,
        val usedSingleCap: Boolean
    )

    data class Settings(
        val offsetFraction: Float = 0.024f,
        val cooldownMs: Long = 140L,
        val capSMin: Int = 40,
        val capSMax: Int = 170,
        val capVMin: Int = 200,
        val capVMax: Int = 255,
        val debugOverlayEnabled: Boolean = true
    )

    fun loadSettings(context: Context) {
        val p = context.getSharedPreferences("flappypilot_settings", Context.MODE_PRIVATE)
        offsetFraction = p.getFloat("offset_fraction", 0.024f).coerceIn(-0.08f, 0.12f)
        cooldownMs = p.getLong("cooldown_ms", 140L).coerceIn(60L, 1000L)
        capSMin = p.getInt("cap_s_min", 40).coerceIn(0, 254)
        capSMax = p.getInt("cap_s_max", 170).coerceIn(capSMin, 254)
        capVMin = p.getInt("cap_v_min", 200).coerceIn(0, 255)
        capVMax = p.getInt("cap_v_max", 255).coerceIn(capVMin, 255)
        val overlayMigrated = p.getBoolean("debug_overlay_migrated", false)
        if (!overlayMigrated) {
            // One-time migration: enable after upgrade, then preserve the user's choice.
            debugOverlayEnabled = true
            p.edit().putBoolean("debug_overlay", true).putBoolean("debug_overlay_migrated", true).apply()
        } else {
            debugOverlayEnabled = p.getBoolean("debug_overlay", true)
        }
        Diagnostics.event("SETTINGS", "Loaded offset=$offsetFraction cooldown=$cooldownMs capS=$capSMin..$capSMax capV=$capVMin..$capVMax overlay=$debugOverlayEnabled")
    }

    fun saveSettings(context: Context, settings: Settings) {
        val sMin = settings.capSMin.coerceIn(0, 254)
        val vMin = settings.capVMin.coerceIn(0, 255)
        val normalized = settings.copy(
            offsetFraction = settings.offsetFraction.coerceIn(-0.08f, 0.12f),
            cooldownMs = settings.cooldownMs.coerceIn(60L, 1000L),
            capSMin = sMin, capSMax = settings.capSMax.coerceIn(sMin, 254),
            capVMin = vMin, capVMax = settings.capVMax.coerceIn(vMin, 255)
        )
        context.getSharedPreferences("flappypilot_settings", Context.MODE_PRIVATE).edit()
            .putFloat("offset_fraction", normalized.offsetFraction).putLong("cooldown_ms", normalized.cooldownMs)
            .putInt("cap_s_min", normalized.capSMin).putInt("cap_s_max", normalized.capSMax)
            .putInt("cap_v_min", normalized.capVMin).putInt("cap_v_max", normalized.capVMax)
            .putBoolean("debug_overlay", normalized.debugOverlayEnabled)
            .putBoolean("debug_overlay_migrated", true).apply()
        offsetFraction = normalized.offsetFraction; cooldownMs = normalized.cooldownMs
        capSMin = normalized.capSMin; capSMax = normalized.capSMax
        capVMin = normalized.capVMin; capVMax = normalized.capVMax
        debugOverlayEnabled = normalized.debugOverlayEnabled
        Diagnostics.event("SETTINGS", "Saved offset=$offsetFraction cooldown=$cooldownMs overlay=$debugOverlayEnabled")
    }

    @Synchronized fun reset() {
        lastBirdY = Float.NaN; lastGapY = Float.NaN; confidence = 0f; framesReceived = 0L
        frameInfo = "Кадры ещё не поступали"; latestDetection = null; previousGap = null
        policy.reset(); lastStatus = "Сброшено"
    }

    /** captureTimestampMs must use the elapsed-realtime monotonic time base. */
    @Synchronized fun onPixels(pixels: IntArray, width: Int, height: Int, captureTimestampMs: Long, pipelineLatencyMs: Long): Boolean {
        framesReceived++
        Diagnostics.recordDetectionFrame()
        val detectStart = android.os.SystemClock.elapsedRealtimeNanos()
        val result = PixelDetector.detect(pixels, width, height, capSMin, capSMax, capVMin, capVMax, offsetFraction, captureTimestampMs, previousGap)
        Diagnostics.recordDetectDuration((android.os.SystemClock.elapsedRealtimeNanos() - detectStart) / 1_000_000L)
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val detection = result?.let {
            if (!it.usedSingleCap) previousGap = PixelDetector.GapMemory(it.gapTop, it.gapBottom, captureTimestampMs)
            Detection(it.birdX, it.birdReferenceY, (it.gapTop + it.gapBottom) / 2f, it.gapTop, it.gapBottom,
                it.confidence, Box(it.birdBox.left, it.birdBox.top, it.birdBox.right, it.birdBox.bottom),
                Box(it.upperCap.left, it.upperCap.top, it.upperCap.right, it.upperCap.bottom),
                Box(it.lowerCap.left, it.lowerCap.top, it.lowerCap.right, it.lowerCap.bottom), it.targetY, it.usedSingleCap)
        }
        latestDetection = detection
        if (detection == null) {
            Diagnostics.recordMiss()
            confidence = 0f
            lastBirdY = Float.NaN
            lastGapY = Float.NaN
            frameInfo = "${width}x${height}; детекция не найдена"
            if (!autopilotEnabled) {
                lastStatus = if (policy.isDisarmed()) "Автопилот заблокирован после потери детекции" else "Детекция не найдена · автопилот выключен"
                return false
            }
            val decision = policy.onMiss(nowMs, pipelineLatencyMs, cooldownMs)
            lastStatus = decision.reason
            if (decision.disarmed) {
                autopilotEnabled = false
                Diagnostics.event("SAFETY", "Autopilot disabled: ${decision.reason}")
            }
            if (framesReceived % 15L == 0L) Diagnostics.event("DETECT", "miss frame=$framesReceived size=${width}x$height consecutive=${decision.misses}")
            return false
        }

        confidence = detection.confidence
        lastBirdY = detection.birdReferenceY
        lastGapY = detection.targetY
        frameInfo = "${width}x${height}; hatBase=${detection.birdReferenceY.roundToInt()}; caps=${detection.gapTop.roundToInt()}..${detection.gapBottom.roundToInt()}${if (detection.usedSingleCap) " (1 cap)" else ""}"
        val gapHeight = detection.gapBottom - detection.gapTop
        val safeMargin = gapHeight * SAFE_GAP_MARGIN_FRACTION
        val decision = policy.onDetection(
            detection.birdReferenceY, detection.targetY, captureTimestampMs, pipelineLatencyMs, cooldownMs,
            autopilotEnabled, detection.gapTop + safeMargin, detection.gapBottom - safeMargin
        )
        lastStatus = decision.reason
        if (framesReceived % 15L == 0L) Diagnostics.event("DETECT", "ok y=${detection.birdReferenceY} predicted=${decision.predictedY} target=${detection.targetY} v=${decision.velocityY} conf=${detection.confidence}")
        if (decision.tap) Diagnostics.event("CONTROL", "tap predicted=${decision.predictedY} velocity=${decision.velocityY} latency=$pipelineLatencyMs")
        return decision.tap
    }

    @Synchronized fun onDroppedFrame(reason: String, pipelineLatencyMs: Long) {
        Diagnostics.recordMiss()
        if (!autopilotEnabled) return
        val decision = policy.onMiss(android.os.SystemClock.elapsedRealtime(), pipelineLatencyMs, cooldownMs)
        lastStatus = if (decision.disarmed) decision.reason else reason
        if (decision.disarmed) autopilotEnabled = false
    }

    @Synchronized fun onGestureCancelled() {
        if (autopilotEnabled) {
            policy.onGestureCancelled()
            lastStatus = "Жест отменён · повтор после защитной паузы"
            Diagnostics.event("CONTROL", "Gesture cancelled; policy re-armed with cooldown")
        }
    }

    @Synchronized fun updateAutopilotState(enabled: Boolean) {
        if (enabled && !autopilotEnabled) policy.reset()
        autopilotEnabled = enabled
        if (!enabled) policy.reset()
        lastStatus = if (enabled) "Автопилот включён · ожидание распознавания" else "Автопилот выключен"
    }

    @Synchronized fun stopAutopilot(reason: String) {
        autopilotEnabled = false
        lastStatus = reason
        policy.reset()
        previousGap = null
        Diagnostics.event("SAFETY", "Autopilot OFF: $reason")
    }
}
