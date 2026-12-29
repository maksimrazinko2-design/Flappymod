package com.flappypilot.capture

/** Maps Image.timestamp (normally CLOCK_MONOTONIC) onto elapsed-realtime.
 * If the clock relationship is implausible, uses callback arrival time instead.
 * The fallback is intentionally fail-safe: it avoids dropping every frame because
 * two Android clock domains differ, while diagnostics expose the fallback mode.
 */
internal object FrameTimestampMapper {
    data class Mapped(val elapsedRealtimeNanos: Long, val ageMs: Long, val usedImageTimestamp: Boolean, val clockOffsetNanos: Long)

    fun map(
        imageTimestampNanos: Long,
        arrivalElapsedRealtimeNanos: Long,
        arrivalMonotonicNanos: Long,
        maxAcceptedAgeMs: Long = 1_000L,
        maxFutureSkewMs: Long = 50L
    ): Mapped {
        val offset = arrivalElapsedRealtimeNanos - arrivalMonotonicNanos
        if (imageTimestampNanos > 0L) {
            val mapped = imageTimestampNanos + offset
            val ageNanos = arrivalElapsedRealtimeNanos - mapped
            val minAge = -maxFutureSkewMs * 1_000_000L
            val maxAge = maxAcceptedAgeMs * 1_000_000L
            if (ageNanos in minAge..maxAge) {
                return Mapped(mapped, (ageNanos.coerceAtLeast(0L) / 1_000_000L), true, offset)
            }
        }
        return Mapped(arrivalElapsedRealtimeNanos, 0L, false, offset)
    }
}
