package com.flappypilot.control

import org.junit.Assert.*
import org.junit.Test

class FlightControlPolicyTest {
    @Test fun frameGapResetsVelocityInsteadOfExtrapolatingStaleSample() {
        val p = FlightControlPolicy()
        p.onDetection(100f, 300f, 1_000L, 100L, 100L, true)
        p.onDetection(110f, 300f, 1_050L, 100L, 100L, true)
        val afterGap = p.onDetection(200f, 300f, 1_550L, 100L, 100L, true)
        assertEquals(0f, afterGap.velocityY, 0.001f)
        assertEquals(200f, afterGap.predictedY!!, 0.001f)
    }

    @Test fun normalFrameIntervalKeepsVelocity() {
        val p = FlightControlPolicy()
        p.onDetection(100f, 300f, 1_000L, 100L, 100L, true)
        val d = p.onDetection(110f, 300f, 1_050L, 100L, 100L, true)
        assertTrue(d.velocityY > 0f)
    }

    @Test fun disabledAutopilotNeverTaps() {
        val p = FlightControlPolicy()
        assertFalse(p.onDetection(200f, 100f, 1_000L, 140L, 140L, false).tap)
    }

    @Test fun downwardThresholdTriggersOnlyOnceUntilRearmed() {
        val p = FlightControlPolicy()
        assertTrue(p.onDetection(120f, 100f, 1_000L, 100L, 100L, true).tap)
        assertFalse(p.onDetection(130f, 100f, 1_050L, 100L, 100L, true).tap)
        assertFalse(p.onDetection(140f, 100f, 1_100L, 100L, 100L, true).tap)
    }

    @Test fun predictionUsesSmoothedVerticalVelocity() {
        val p = FlightControlPolicy()
        p.onDetection(100f, 300f, 1_000L, 200L, 60L, true)
        val next = p.onDetection(120f, 110f, 1_100L, 200L, 60L, true)
        assertTrue(next.predictedY!! > 120f)
        assertTrue(next.velocityY > 0f)
        assertTrue(next.tap)
    }

    @Test fun safetyCorridorBlocksTapOnlyWhenBirdIsAboveCorridor() {
        val p = FlightControlPolicy()
        val decision = p.onDetection(60f, 150f, 1_000L, 60L, 60L, true, 80f, 220f)
        assertFalse(decision.tap)
        assertTrue(decision.reason.contains("выше безопасной зоны"))
    }

    @Test fun birdBelowCorridorIsLiftedNotIgnored() {
        val p = FlightControlPolicy()
        // Regression: the previous corridor check blocked this tap and the bird fell to the ground.
        val decision = p.onDetection(230f, 150f, 1_000L, 60L, 60L, true, 80f, 220f)
        assertTrue(decision.tap)
    }

    @Test fun consecutiveMissesWaitForDetectionWithoutDisarmingAutopilot() {
        val p = FlightControlPolicy()
        p.onDetection(100f, 200f, 1_000L, 100L, 100L, true)
        repeat(8) { index ->
            val miss = p.onMiss(1_010L + index * 10, 100L, 100L)
            assertFalse(miss.tap)
            assertFalse(miss.disarmed)
        }
        val recovered = p.onDetection(110f, 200f, 1_200L, 100L, 100L, true)
        assertFalse(recovered.disarmed)
        assertEquals(0, recovered.misses)
    }


    @Test fun cancelledGestureRearmsButStillHonorsCooldown() {
        val p = FlightControlPolicy(rearmLatencyMultiplier = 2L)
        assertTrue(p.onDetection(120f, 100f, 1_000L, 100L, 100L, true).tap)
        p.onGestureCancelled()
        assertFalse(p.onDetection(125f, 100f, 1_050L, 100L, 100L, true).tap)
        assertTrue(p.onDetection(135f, 100f, 1_100L, 100L, 100L, true).tap)
    }

    @Test fun rearmLatencyMultiplierIsConfigurable() {
        val p = FlightControlPolicy(rearmLatencyMultiplier = 3L)
        assertTrue(p.onDetection(120f, 100f, 1_000L, 100L, 100L, true).tap)
        // At 200ms the default 2x policy could rearm; this instance requires 300ms.
        p.onDetection(120f, 100f, 1_100L, 100L, 100L, true)
        assertFalse(p.onDetection(125f, 100f, 1_200L, 100L, 100L, true).tap)
        assertTrue(p.onDetection(130f, 100f, 1_300L, 100L, 100L, true).tap)
    }

    @Test fun upwardMotionRearmsAfterTap() {
        val p = FlightControlPolicy()
        assertTrue(p.onDetection(150f, 100f, 1_000L, 60L, 60L, true).tap)
        p.onDetection(120f, 100f, 1_100L, 60L, 60L, true)
        val next = p.onDetection(90f, 100f, 1_200L, 60L, 60L, true)
        assertFalse(next.tap)
        val downwardAgain = p.onDetection(130f, 100f, 1_400L, 60L, 60L, true)
        assertTrue(downwardAgain.tap)
    }
}
