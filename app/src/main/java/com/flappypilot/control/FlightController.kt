package com.flappypilot.control

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.flappypilot.Diagnostics
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object FlightController {
    @Volatile var autopilotEnabled = false
    @Volatile var lastStatus = "Ожидание захвата экрана"
    @Volatile var lastBirdY = Float.NaN
    @Volatile var lastGapY = Float.NaN
    @Volatile var confidence = 0f
    @Volatile var framesReceived = 0L
    @Volatile var frameInfo = "Кадры ещё не поступали"
    @Volatile var latestDetection: Detection? = null

    @Volatile var offsetFraction = 0.024f
    @Volatile var cooldownMs = 140L
    @Volatile var capSMin = 40
    @Volatile var capSMax = 170
    @Volatile var capVMin = 200
    @Volatile var capVMax = 255
    @Volatile var debugOverlayEnabled = true

    private var lastTapAt = 0L

    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }
    data class Detection(
        val birdX: Float,
        val birdY: Float,
        val gapY: Float,
        val gapTop: Float,
        val gapBottom: Float,
        val confidence: Float,
        val birdBox: Box,
        val upperCap: Box,
        val lowerCap: Box,
        val targetY: Float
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
        capSMin = p.getInt("cap_s_min", 40).coerceIn(0, 255)
        capSMax = p.getInt("cap_s_max", 170).coerceIn(capSMin, 255)
        capVMin = p.getInt("cap_v_min", 200).coerceIn(0, 255)
        capVMax = p.getInt("cap_v_max", 255).coerceIn(capVMin, 255)
        debugOverlayEnabled = p.getBoolean("debug_overlay", true)
        Diagnostics.event("SETTINGS", "Loaded offset=$offsetFraction cooldown=$cooldownMs capS=$capSMin..$capSMax capV=$capVMin..$capVMax debug=$debugOverlayEnabled")
    }

    fun saveSettings(context: Context, settings: Settings) {
        val sMin = settings.capSMin.coerceIn(0, 255)
        val vMin = settings.capVMin.coerceIn(0, 255)
        val normalized = settings.copy(
            offsetFraction = settings.offsetFraction.coerceIn(-0.08f, 0.12f),
            cooldownMs = settings.cooldownMs.coerceIn(60L, 1000L),
            capSMin = sMin,
            capSMax = settings.capSMax.coerceIn(sMin, 255),
            capVMin = vMin,
            capVMax = settings.capVMax.coerceIn(vMin, 255)
        )
        context.getSharedPreferences("flappypilot_settings", Context.MODE_PRIVATE).edit()
            .putFloat("offset_fraction", normalized.offsetFraction)
            .putLong("cooldown_ms", normalized.cooldownMs)
            .putInt("cap_s_min", normalized.capSMin)
            .putInt("cap_s_max", normalized.capSMax)
            .putInt("cap_v_min", normalized.capVMin)
            .putInt("cap_v_max", normalized.capVMax)
            .putBoolean("debug_overlay", normalized.debugOverlayEnabled)
            .apply()
        offsetFraction = normalized.offsetFraction
        cooldownMs = normalized.cooldownMs
        capSMin = normalized.capSMin
        capSMax = normalized.capSMax
        capVMin = normalized.capVMin
        capVMax = normalized.capVMax
        debugOverlayEnabled = normalized.debugOverlayEnabled
        Diagnostics.event("SETTINGS", "Saved offset=$offsetFraction cooldown=$cooldownMs capS=$capSMin..$capSMax capV=$capVMin..$capVMax debug=$debugOverlayEnabled")
    }

    @Synchronized
    fun reset() {
        lastBirdY = Float.NaN
        lastGapY = Float.NaN
        confidence = 0f
        framesReceived = 0L
        frameInfo = "Кадры ещё не поступали"
        latestDetection = null
        lastTapAt = 0L
        lastStatus = "Сброшено"
    }

    @Synchronized
    fun onFrame(bitmap: Bitmap, now: Long = System.currentTimeMillis()): Boolean {
        framesReceived++
        val detection = detect(bitmap)
        latestDetection = detection
        if (detection == null) {
            confidence = 0f
            lastBirdY = Float.NaN
            lastGapY = Float.NaN
            lastStatus = "Шапка или пара торцов не найдены"
            if (framesReceived % 15L == 0L) {
                Diagnostics.event("DETECT", "miss frame=$framesReceived size=${bitmap.width}x${bitmap.height}")
            }
            return false
        }

        confidence = detection.confidence
        lastBirdY = detection.birdY
        lastGapY = detection.targetY
        frameInfo = "${bitmap.width}x${bitmap.height}; birdX=${detection.birdX.roundToInt()}; caps=${detection.gapTop.roundToInt()}..${detection.gapBottom.roundToInt()}"

        if (!autopilotEnabled) {
            lastStatus = "Распознано · ожидание включения автопилота"
            return false
        }

        val elapsed = now - lastTapAt
        if (detection.birdY > detection.targetY && elapsed > cooldownMs) {
            lastTapAt = now
            lastStatus = "Прыжок · birdY=${detection.birdY.roundToInt()} targetY=${detection.targetY.roundToInt()}"
            Diagnostics.event("CONTROL", "tap condition true birdY=${detection.birdY} targetY=${detection.targetY} cooldown=$elapsed")
            return true
        }

        lastStatus = if (elapsed <= cooldownMs) "Ожидание cooldown" else "Сопровождение · птица ниже линии цели не требуется"
        if (framesReceived % 15L == 0L) {
            Diagnostics.event("DETECT", "ok birdY=${detection.birdY} targetY=${detection.targetY} confidence=${detection.confidence}")
        }
        return false
    }

    private data class Component(val left: Int, val top: Int, val right: Int, val bottom: Int, val area: Int) {
        val width: Int get() = right - left + 1
        val height: Int get() = bottom - top + 1
        fun box(scale: Int) = Box(
            left * scale.toFloat(), top * scale.toFloat(),
            (right + 1) * scale.toFloat(), (bottom + 1) * scale.toFloat()
        )
    }

    private fun detect(bitmap: Bitmap): Detection? {
        val width = bitmap.width
        val height = bitmap.height
        if (width < 240 || height < 400) return null

        // Sampling at <= 1.5 px on typical phone captures preserves the small pixel-art hat.
        val scale = max(3, (width + 359) / 360)
        val gw = (width + scale - 1) / scale
        val gh = (height + scale - 1) / scale
        // Read only sampled rows. A full-resolution frame-sized IntArray caused
        // avoidable allocation and memory-bandwidth pressure on mid-range phones.
        val rowPixels = IntArray(width)
        val hsv = FloatArray(3)
        val redMask = BooleanArray(gw * gh)
        val cyanMask = BooleanArray(gw * gh)

        val birdXEnd = (width * 0.30f).roundToInt()
        val birdYStart = (height * 0.19f).roundToInt()
        val birdYEnd = (height * 0.90f).roundToInt()
        val sMin = capSMin.coerceIn(0, 255) / 255f
        val sMax = capSMax.coerceIn(capSMin, 255) / 255f
        val vMin = capVMin.coerceIn(0, 255) / 255f
        val vMax = capVMax.coerceIn(capVMin, 255) / 255f

        for (gy in 0 until gh) {
            val y = min(height - 1, gy * scale)
            bitmap.getPixels(rowPixels, 0, width, 0, y, width, 1)
            for (gx in 0 until gw) {
                val x = min(width - 1, gx * scale)
                val color = rowPixels[x]
                Color.RGBToHSV(Color.red(color), Color.green(color), Color.blue(color), hsv)
                val hue = hsv[0]
                val sat = hsv[1]
                val value = hsv[2]
                val index = gy * gw + gx

                if (x < birdXEnd && y >= birdYStart && y <= birdYEnd &&
                    sat >= 140f / 255f && value >= 120f / 255f &&
                    (hue <= 20f || hue >= 336f)
                ) redMask[index] = true

                // OpenCV H 86..104 -> Android HSV H 172..208 degrees.
                if (hue in 172f..208f && sat in sMin..sMax && value in vMin..vMax) {
                    cyanMask[index] = true
                }
            }
        }

        val redComponents = components(redMask, gw, gh, scale)
        val bird = redComponents.maxByOrNull { it.area } ?: return null
        val birdBox = bird.box(scale)
        val birdX = birdBox.right
        val birdCenterY = birdBox.bottom + (height * 0.017f).roundToInt()

        val cyanComponents = components(cyanMask, gw, gh, scale)
            .filter { c ->
                val box = c.box(scale)
                box.width >= width * 0.13f &&
                    box.width > box.height * 2.2f &&
                    box.right > birdX
            }
            .sortedBy { it.left }

        if (cyanComponents.size < 2) return null
        val nextX = cyanComponents.minOf { it.left }
        val tolerance = width * 0.055f
        val pair = cyanComponents
            .filter { kotlin.math.abs(it.left - nextX) * scale < tolerance }
            .sortedBy { it.top }
            .take(2)
        if (pair.size < 2) return null

        val upper = pair[0]
        val lower = pair[1]
        val gapTop = upper.bottom * scale
        val gapBottom = lower.top * scale
        if (gapBottom <= gapTop) return null
        val targetY = (gapTop + gapBottom) / 2f + offsetFraction * height
        val confidence = (0.65f + min(0.25f, bird.area / 120f) + min(0.10f, (upper.area + lower.area) / 400f)).coerceAtMost(0.99f)

        return Detection(
            birdX = birdX,
            birdY = birdCenterY.toFloat(),
            gapY = (gapTop + gapBottom) / 2f,
            gapTop = gapTop.toFloat(),
            gapBottom = gapBottom.toFloat(),
            confidence = confidence,
            birdBox = birdBox,
            upperCap = upper.box(scale),
            lowerCap = lower.box(scale),
            targetY = targetY
        )
    }

    /** 8-connected components with bounding boxes; all coordinates are in sampled-grid pixels. */
    private fun components(mask: BooleanArray, width: Int, height: Int, scale: Int): List<Component> {
        val visited = BooleanArray(mask.size)
        val queue = IntArray(mask.size)
        val result = ArrayList<Component>()
        for (start in mask.indices) {
            if (!mask[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var minX = width
            var minY = height
            var maxX = 0
            var maxY = 0
            var area = 0
            while (head < tail) {
                val index = queue[head++]
                val x = index % width
                val y = index / width
                minX = min(minX, x)
                minY = min(minY, y)
                maxX = max(maxX, x)
                maxY = max(maxY, y)
                area++
                val y0 = max(0, y - 1)
                val y1 = min(height - 1, y + 1)
                val x0 = max(0, x - 1)
                val x1 = min(width - 1, x + 1)
                for (ny in y0..y1) for (nx in x0..x1) {
                    val ni = ny * width + nx
                    if (mask[ni] && !visited[ni]) {
                        visited[ni] = true
                        queue[tail++] = ni
                    }
                }
            }
            // Ignore isolated colour noise; preserve all plausible cap components.
            if (area >= 2) result.add(Component(minX, minY, maxX, maxY, area))
        }
        return result
    }
}
