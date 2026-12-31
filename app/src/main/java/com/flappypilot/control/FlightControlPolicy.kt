package com.flappypilot.control

/** Pure control state machine; screen coordinates use positive Y downward. */
class FlightControlPolicy(
    // Four misses tolerate up to three transient bad frames, then fail closed; this is a conservative starting point, not a measured optimum.
    private val missLimit: Int = 4,
    private val maxExtrapolationMs: Long = 120L,
    private val hysteresisPx: Float = 8f,
    private val upwardVelocityPxPerSec: Float = 35f,
    private val rearmLatencyMultiplier: Long = 2L
) {
    data class Decision(val tap: Boolean, val predictedY: Float?, val velocityY: Float, val misses: Int, val disarmed: Boolean, val reason: String)

    private companion object {
        /** Longer gaps between detections mean frames were lost; velocity from the old sample is not trusted. */
        const val MAX_VELOCITY_GAP_MS = 200L
    }

    private var previousY = Float.NaN
    private var previousAtMs = 0L
    private var velocityY = 0f
    private var lastTapAtMs = Long.MIN_VALUE / 2
    private var armed = true
    private var misses = 0
    private var lastBirdY = Float.NaN
    private var lastTargetY = Float.NaN
    private var lastDetectionAtMs = 0L
    private var disarmed = false
    private var safeTop = Float.NEGATIVE_INFINITY
    private var safeBottom = Float.POSITIVE_INFINITY
    @Synchronized fun isDisarmed(): Boolean = disarmed

    @Synchronized fun reset() {
        previousY = Float.NaN; previousAtMs = 0L; velocityY = 0f
        lastTapAtMs = Long.MIN_VALUE / 2; armed = true; misses = 0
        lastBirdY = Float.NaN; lastTargetY = Float.NaN; lastDetectionAtMs = 0L; disarmed = false
        safeTop = Float.NEGATIVE_INFINITY; safeBottom = Float.POSITIVE_INFINITY
    }

    @Synchronized fun onMiss(nowMs: Long, pipelineLatencyMs: Long, cooldownMs: Long): Decision {
        misses++
        // Missing frames are not proof that the service is broken. Never tap without
        // a fresh or safely extrapolated detection; wait for the next valid frame.
        if (misses >= missLimit) {
            return Decision(false, null, velocityY, misses, false, "Нет распознавания · ожидание кадра ($misses)")
        }
        val age = nowMs - lastDetectionAtMs
        if (lastBirdY.isFinite() && age in 0..maxExtrapolationMs) {
            val predicted = lastBirdY + velocityY * (age / 1000f + pipelineLatencyMs.coerceAtLeast(0) / 1000f)
            return evaluate(predicted, lastTargetY, nowMs, pipelineLatencyMs, cooldownMs, "Экстраполяция после промаха $misses/$missLimit")
        }
        return Decision(false, null, velocityY, misses, false, "Нет детекции · ожидание")
    }

    @Synchronized fun onDetection(
        birdY: Float, targetY: Float, timestampMs: Long, pipelineLatencyMs: Long, cooldownMs: Long,
        enabled: Boolean, safeTopY: Float = Float.NEGATIVE_INFINITY, safeBottomY: Float = Float.POSITIVE_INFINITY
    ): Decision {
        if (disarmed) return Decision(false, null, velocityY, misses, true, "Автопилот заблокирован после потери детекции")
        if (!enabled) return Decision(false, birdY, velocityY, misses, false, "Автопилот выключен")
        misses = 0
        val gapMs = timestampMs - previousAtMs
        if (previousY.isFinite() && gapMs > MAX_VELOCITY_GAP_MS) {
            velocityY = 0f
        } else if (previousY.isFinite() && gapMs > 0L) {
            val dt = gapMs.coerceAtLeast(8L) / 1000f
            val instant = (birdY - previousY) / dt
            velocityY = velocityY * 0.65f + instant * 0.35f
        }
        previousY = birdY; previousAtMs = timestampMs
        lastBirdY = birdY; lastTargetY = targetY; lastDetectionAtMs = timestampMs
        safeTop = safeTopY; safeBottom = safeBottomY
        val latency = pipelineLatencyMs.coerceIn(60L, 2_000L)
        val predicted = birdY + velocityY * (latency / 1000f)
        return evaluate(predicted, targetY, timestampMs, latency, cooldownMs, "Сопровождение")
    }

    /** Re-arm after Android cancels a dispatched gesture; normal cooldown still applies. */
    @Synchronized fun onGestureCancelled() {
        if (!disarmed) armed = true
    }

    private fun evaluate(predictedY: Float, targetY: Float, nowMs: Long, latencyMs: Long, cooldownMs: Long, base: String): Decision {
        val effectiveCooldown = maxOf(60L, cooldownMs, latencyMs)
        val elapsed = nowMs - lastTapAtMs
        if (!armed && ((velocityY < -upwardVelocityPxPerSec && predictedY < targetY - hysteresisPx) || elapsed >= maxOf(effectiveCooldown, latencyMs * rearmLatencyMultiplier.coerceAtLeast(1L)))) {
            armed = true
        }
        // Block taps only when the bird is ABOVE the safe corridor: lifting it would push it out of the gap.
        // Below the corridor a tap is required; blocking it there let the bird fall to the ground.
        val tooHigh = predictedY < safeTop
        val shouldTap = armed && !tooHigh && predictedY > targetY + hysteresisPx && elapsed >= effectiveCooldown
        if (shouldTap) {
            armed = false
            lastTapAtMs = nowMs
            return Decision(true, predictedY, velocityY, misses, false, "Касание · прогноз=${predictedY.toInt()} цель=${targetY.toInt()}")
        }
        val reason = when {
            tooHigh -> "Птица выше безопасной зоны проёма"
            !armed -> "Повторное касание заблокировано"
            else -> base
        }
        return Decision(false, predictedY, velocityY, misses, false, reason)
    }
}
