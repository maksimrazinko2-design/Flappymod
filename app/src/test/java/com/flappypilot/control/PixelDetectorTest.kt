package com.flappypilot.control

import org.junit.Assert.*
import org.junit.Test

class PixelDetectorTest {
    private fun frame(
        includeBird: Boolean = true, includeUpper: Boolean = true, includeLower: Boolean = true,
        w: Int = 360, h: Int = 600
    ): IntArray {
        val p = IntArray(w * h) { 0xff202020.toInt() }
        fun rect(x0: Int, y0: Int, x1: Int, y1: Int, color: Int) {
            for (y in y0 until y1) for (x in x0 until x1) p[y * w + x] = color
        }
        // Saturated red Santa hat.
        val sx = w / 360f; val sy = h / 600f
        if (includeBird) rect((30 * sx).toInt(), (180 * sy).toInt(), (51 * sx).toInt(), (201 * sy).toInt(), 0xffff0000.toInt())
        // Cyan hue 180°, saturation 160/255, inside default 40..170 cap range.
        val cap = 0xff5fffff.toInt()
        if (includeUpper) rect((190 * sx).toInt(), (120 * sy).toInt(), (270 * sx).toInt(), (144 * sy).toInt(), cap)
        if (includeLower) rect((190 * sx).toInt(), (252 * sy).toInt(), (270 * sx).toInt(), (276 * sy).toInt(), cap)
        return p
    }

    @Test fun birdAndGapAreDetected() {
        val result = PixelDetector.detect(frame(), 360, 600, 40, 170, 200, 255, 0f, 1_000L)
        assertNotNull(result)
        assertTrue(result!!.gapBottom > result.gapTop)
        assertFalse(result.usedSingleCap)
    }


    @Test fun halfResolution540x1080SamplingPathDetectsBirdAndGap() {
        val pixels = frame(w = 540, h = 1080)
        assertEquals(2, PixelDetector.samplingStep(540))
        val result = PixelDetector.detect(pixels, 540, 1080, 40, 170, 200, 255, 0f, 1_000L)
        assertNotNull(result)
        assertTrue(result!!.gapBottom > result.gapTop)
        assertFalse(result.usedSingleCap)
    }

    @Test fun detectedBirdBelowPredictedTargetCanTriggerTap() {
        val result = PixelDetector.detect(frame(), 360, 600, 40, 170, 200, 255, 0f, 1_000L)
        assertNotNull(result)
        val policy = FlightControlPolicy()
        val decision = policy.onDetection(result!!.birdReferenceY, result.targetY, 1_000L, 140L, 140L, true)
        assertTrue(decision.tap)
    }

    @Test fun missingBirdIsAMiss() {
        assertNull(PixelDetector.detect(frame(includeBird = false), 360, 600, 40, 170, 200, 255, 0f, 1_000L))
    }

    @Test fun magentaOverlayOutlineDoesNotPassBirdMask() {
        val pixels = frame(includeBird = false)
        for (y in 180 until 201) for (x in 30 until 51) pixels[y * 360 + x] = 0xffff00ff.toInt()
        assertNull(PixelDetector.detect(pixels, 360, 600, 40, 170, 200, 255, 0f, 1_000L))
    }

    @Test fun pureCyanOverlayColorDoesNotPassCapMask() {
        val pixels = frame()
        for (y in 120 until 144) for (x in 190 until 270) pixels[y * 360 + x] = 0xff00ffff.toInt()
        for (y in 252 until 276) for (x in 190 until 270) pixels[y * 360 + x] = 0xff00ffff.toInt()
        assertNull(PixelDetector.detect(pixels, 360, 600, 40, 170, 200, 255, 0f, 1_000L))
    }

    @Test fun oneCapUsesRecentGapMemory() {
        val memory = PixelDetector.GapMemory(144f, 252f, 900L)
        val result = PixelDetector.detect(frame(includeLower = false), 360, 600, 40, 170, 200, 255, 0f, 1_000L, memory)
        assertNotNull(result)
        assertTrue(result!!.usedSingleCap)
    }

    @Test fun oneCapWithoutMemoryIsRejected() {
        assertNull(PixelDetector.detect(frame(includeLower = false), 360, 600, 40, 170, 200, 255, 0f, 1_000L))
    }
}
