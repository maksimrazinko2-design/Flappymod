package com.flappypilot.control

import com.flappypilot.capture.FrameTimestampMapper
import org.junit.Assert.*
import org.junit.Test

class FrameTimestampMapperTest {
    @Test fun convertsMonotonicTimestampIntoElapsedRealtimeDomain() {
        val mapped = FrameTimestampMapper.map(
            imageTimestampNanos = 9_900_000_000L,
            arrivalElapsedRealtimeNanos = 20_100_000_000L,
            arrivalMonotonicNanos = 10_000_000_000L
        )
        assertTrue(mapped.usedImageTimestamp)
        assertEquals(20_000_000_000L, mapped.elapsedRealtimeNanos)
        assertEquals(100L, mapped.ageMs)
    }

    @Test fun fallsBackWhenClockDomainsCannotBeMappedPlausibly() {
        val arrival = 20_100_000_000L
        val mapped = FrameTimestampMapper.map(
            imageTimestampNanos = 30_000_000_000L,
            arrivalElapsedRealtimeNanos = arrival,
            arrivalMonotonicNanos = 10_000_000_000L
        )
        assertFalse(mapped.usedImageTimestamp)
        assertEquals(arrival, mapped.elapsedRealtimeNanos)
        assertEquals(0L, mapped.ageMs)
    }

    @Test fun missingImageTimestampUsesArrivalTime() {
        val arrival = 123_000_000L
        val mapped = FrameTimestampMapper.map(0L, arrival, 100_000_000L)
        assertFalse(mapped.usedImageTimestamp)
        assertEquals(arrival, mapped.elapsedRealtimeNanos)
    }
}
