package com.flappypilot.control

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Pure JVM pixel detector. Pixels are Android-compatible ARGB ints; no Android APIs are used. */
object PixelDetector {
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerY: Float get() = (top + bottom) / 2f
    }
    data class GapMemory(val top: Float, val bottom: Float, val atMs: Long)
    data class Result(
        val birdX: Float,
        /** Hat lower edge plus 1.7% frame-height offset; not the bird's geometric center. */
        val birdReferenceY: Float,
        val gapTop: Float,
        val gapBottom: Float,
        val targetY: Float,
        val confidence: Float,
        val birdBox: Box,
        val upperCap: Box,
        val lowerCap: Box,
        val usedSingleCap: Boolean
    )

    private data class Component(val l: Int, val t: Int, val r: Int, val b: Int, val area: Int) {
        val width get() = r - l + 1
        val height get() = b - t + 1
        fun box(scale: Int) = Box(l * scale.toFloat(), t * scale.toFloat(), (r + 1) * scale.toFloat(), (b + 1) * scale.toFloat())
    }

    fun detect(
        pixels: IntArray,
        width: Int,
        height: Int,
        capSMin: Int,
        capSMax: Int,
        capVMin: Int,
        capVMax: Int,
        offsetFraction: Float,
        nowMs: Long,
        previousGap: GapMemory? = null
    ): Result? {
        if (width < 240 || height < 400 || pixels.size < width * height) return null
        // Keep roughly the original source-pixel sampling density after half-resolution capture.
        // At a typical 540 px capture width, step=2 gives ~270 columns (about 4 source px per sample).
        val scale = samplingStep(width)
        val gw = (width + scale - 1) / scale
        val gh = (height + scale - 1) / scale
        val red = BooleanArray(gw * gh)
        val cyan = BooleanArray(gw * gh)
        val sMin = capSMin.coerceIn(0, 255)
        val sMax = capSMax.coerceIn(sMin, 255)
        val vMin = capVMin.coerceIn(0, 255)
        val vMax = capVMax.coerceIn(vMin, 255)
        val birdXEnd = (width * BIRD_X_END).toInt()
        val birdYStart = (height * BIRD_Y_START).toInt()
        val birdYEnd = (height * BIRD_Y_END).toInt()
        val pipeXStart = (width * PIPE_X_START).toInt()

        for (gy in 0 until gh) {
            val y = min(height - 1, gy * scale)
            for (gx in 0 until gw) {
                val x = min(width - 1, gx * scale)
                val argb = pixels[y * width + x]
                val r = (argb ushr 16) and 255
                val g = (argb ushr 8) and 255
                val b = argb and 255
                val hi = max(r, max(g, b))
                val lo = min(r, min(g, b))
                val delta = hi - lo
                val sat = if (hi == 0) 0 else delta * 255 / hi
                val idx = gy * gw + gx

                if (x < birdXEnd && y in birdYStart..birdYEnd && sat >= 140 && hi >= 120 && isRedHue(r, g, b, hi, delta)) {
                    red[idx] = true
                }
                if (x >= pipeXStart && sat in sMin..sMax && hi in vMin..vMax && isCyanHue(r, g, b, hi, delta)) {
                    cyan[idx] = true
                }
            }
        }

        val bird = components(red, gw, gh).maxByOrNull { it.area } ?: return null
        val birdBox = bird.box(scale)
        val birdReferenceY = birdBox.bottom + height * HAT_BASE_OFFSET
        val caps = components(cyan, gw, gh)
            .filter { it.width * scale >= width * MIN_CAP_WIDTH && it.width > it.height * CAP_ASPECT }
            .sortedBy { it.l }
        if (caps.isEmpty()) return null

        val nearestX = caps.minOf { it.l }
        val pair = caps.filter { abs(it.l - nearestX) * scale < width * CAP_X_TOLERANCE }.sortedBy { it.t }.take(2)
        var upper: Box
        var lower: Box
        var single = false
        if (pair.size >= 2) {
            upper = pair[0].box(scale)
            lower = pair[1].box(scale)
        } else {
            val memory = previousGap?.takeIf { nowMs - it.atMs in 0..SINGLE_CAP_MEMORY_MS } ?: return null
            val cap = pair.firstOrNull()?.box(scale) ?: caps.first().box(scale)
            val oldHeight = memory.bottom - memory.top
            if (cap.centerY <= (memory.top + memory.bottom) / 2f) {
                upper = cap
                val lowerTop = cap.bottom + oldHeight
                lower = Box(cap.left, lowerTop, cap.right, lowerTop + max(1f, cap.height))
            } else {
                lower = cap
                val upperBottom = cap.top - oldHeight
                upper = Box(cap.left, upperBottom - max(1f, cap.height), cap.right, upperBottom)
            }
            single = true
        }
        val gapTop = upper.bottom
        val gapBottom = lower.top
        if (gapBottom <= gapTop) return null
        val target = (gapTop + gapBottom) / 2f + offsetFraction * height
        val confidence = (0.65f + min(0.25f, bird.area / 120f) + min(0.10f, ((pair.sumOf { it.area }) / 400f))).coerceAtMost(0.99f) - if (single) 0.12f else 0f
        return Result(birdBox.right, birdReferenceY, gapTop, gapBottom, target, confidence, birdBox, upper, lower, single)
    }

    private fun isRedHue(r: Int, g: Int, b: Int, hi: Int, d: Int): Boolean {
        if (d == 0) return false
        val hue6 = when (hi) {
            r -> (g - b).toFloat() / d
            g -> 2f + (b - r).toFloat() / d
            else -> 4f + (r - g).toFloat() / d
        }
        val degrees = ((hue6 * 60f) % 360f + 360f) % 360f
        return degrees <= 20f || degrees >= 336f
    }

    private fun isCyanHue(r: Int, g: Int, b: Int, hi: Int, d: Int): Boolean {
        if (d == 0) return false
        val hue6 = when (hi) {
            r -> (g - b).toFloat() / d
            g -> 2f + (b - r).toFloat() / d
            else -> 4f + (r - g).toFloat() / d
        }
        val degrees = ((hue6 * 60f) % 360f + 360f) % 360f
        return degrees in 172f..208f
    }

    private fun components(mask: BooleanArray, width: Int, height: Int): List<Component> {
        val seen = BooleanArray(mask.size)
        val queue = IntArray(mask.size)
        val out = ArrayList<Component>()
        for (start in mask.indices) {
            if (!mask[start] || seen[start]) continue
            var head = 0; var tail = 0
            queue[tail++] = start; seen[start] = true
            var l = width; var t = height; var r = 0; var b = 0; var area = 0
            while (head < tail) {
                val i = queue[head++]; val x = i % width; val y = i / width
                l = min(l, x); t = min(t, y); r = max(r, x); b = max(b, y); area++
                for (ny in max(0, y - 1)..min(height - 1, y + 1)) for (nx in max(0, x - 1)..min(width - 1, x + 1)) {
                    val ni = ny * width + nx
                    if (mask[ni] && !seen[ni]) { seen[ni] = true; queue[tail++] = ni }
                }
            }
            if (area >= 2) out += Component(l, t, r, b, area)
        }
        return out
    }

    /** Sampling stride used by both the detector and capture conversion. */
    fun samplingStep(width: Int): Int = max(1, (width + 359) / 360)

    const val BIRD_X_END = 0.30f
    const val BIRD_Y_START = 0.19f
    const val BIRD_Y_END = 0.90f
    const val PIPE_X_START = 0.30f
    const val MIN_CAP_WIDTH = 0.13f
    const val CAP_ASPECT = 2.2f
    const val CAP_X_TOLERANCE = 0.055f
    const val HAT_BASE_OFFSET = 0.017f // Hat bottom is used as proxy; offset approximates body reference.
    const val SINGLE_CAP_MEMORY_MS = 600L
}
