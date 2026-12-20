
package com.flappypilot.control

import android.graphics.Bitmap
import com.flappypilot.Diagnostics
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Conservative visual controller. */
object FlightController {
    @Volatile var autopilotEnabled: Boolean = false
    @Volatile var lastStatus: String = "Ожидание захвата экрана"
    @Volatile var lastBirdY: Float = Float.NaN
    @Volatile var lastGapY: Float = Float.NaN
    @Volatile var confidence: Float = 0f
    @Volatile var framesReceived: Long = 0L
    @Volatile var frameInfo: String = "Кадры ещё не поступали"

    @Volatile var latestDetection: Detection? = null

    private var prevX = Float.NaN
    private var prevY = Float.NaN
    private var missedFrames = 0
    private var prevTime = 0L
    private var lastTap = 0L
    private var stableFrames = 0

    data class Detection(
        val birdY: Float,
        val gapY: Float,
        val gapTop: Int,
        val gapBottom: Int,
        val confidence: Float,
        val birdLeft: Float,
        val birdTop: Float,
        val birdRight: Float,
        val birdBottom: Float,
        val pipeLeft: Float,
        val pipeRight: Float,
        val upperPipeTop: Float,
        val upperPipeBottom: Float,
        val lowerPipeTop: Float,
        val lowerPipeBottom: Float
    )

    @Synchronized
    fun reset() {
        prevX = Float.NaN
        prevY = Float.NaN
        missedFrames = 0
        prevTime = 0
        lastTap = 0
        stableFrames = 0
        lastBirdY = Float.NaN
        lastGapY = Float.NaN
        confidence = 0f
        framesReceived = 0L
        frameInfo = "Кадры ещё не поступали"
        latestDetection = null
        lastStatus = "Сброшено"
    }

    /** Returns true when a tap should be sent. */
    @Synchronized
    fun onFrame(bitmap: Bitmap, now: Long = System.currentTimeMillis()): Boolean {
        framesReceived++
        if (framesReceived % 20L == 0L) Diagnostics.event("FRAME", "count=$framesReceived status=$lastStatus confidence=$confidence autopilot=$autopilotEnabled")
        // Diagnostic sampling is deliberately less frequent than detection:
        // it must not compete with the per-frame detector on mid-range phones.
        if (framesReceived == 1L || framesReceived % 8L == 0L) {
            frameInfo = inspectFrame(bitmap)
        }
        val d = detect(bitmap)

        if (d == null) {
            stableFrames = 0
            confidence = 0f
            latestDetection = null

            // Menus and post-death results have no tall gameplay pipes.
            // Treat them as an idle state rather than a detector failure.
            if (!hasPipeEvidence(bitmap)) {
                missedFrames = 0
                // Keep the user's armed state while the game is in a menu/result.
                // No taps are sent without a fresh complete detection.
                prevX = Float.NaN
                prevY = Float.NaN
                prevTime = 0
                lastBirdY = Float.NaN
                lastGapY = Float.NaN
                lastStatus = "Меню / результат · ожидание начала полёта"
                return false
            }

            // Pipes are visible but a complete bird+gap detection is not ready.
            // Keep checking, but never tap without a fresh complete detection.
            missedFrames++
            if (missedFrames >= 8) {
                // Pause control, but do not switch off the user's toggle.
                // Resume automatically when bird and pipes are detected again.
                lastStatus = "Нет распознавания 8 кадров — ожидание, автопилот включён"
                prevX = Float.NaN
                prevY = Float.NaN
                prevTime = 0
            } else {
                lastStatus = "Кадр без распознавания · повторная проверка " + missedFrames + "/8"
            }
            return false
        }

        missedFrames = 0
        stableFrames++
        latestDetection = d
        lastBirdY = d.birdY
        lastGapY = d.gapY
        confidence = d.confidence

        val dt = if (prevTime > 0) {
            ((now - prevTime).coerceIn(1, 200)) / 1000f
        } else 0f

        val vy = if (prevY.isFinite() && dt > 0f) {
            (d.birdY - prevY) / dt
        } else 0f

        prevX = d.birdLeft + (d.birdRight - d.birdLeft) / 2f
        prevY = d.birdY
        prevTime = now

        if (!autopilotEnabled) {
            lastStatus = "Распознано · ожидание включения автопилота"
            return false
        }

        if (stableFrames < 4 || d.confidence < 0.72f) {
            lastStatus = "Проверка стабильности кадра"
            return false
        }

        val h = bitmap.height.toFloat()
        val birdY = d.birdY
        val gapCenter = d.gapY
        val safeHalf = (d.gapBottom - d.gapTop) * 0.34f

        if (safeHalf < 18f || birdY < 0.08f * h || birdY > 0.90f * h) {
            lastStatus = "Опасная зона — пауза"
            return false
        }

        val projected = birdY + max(0f, vy) * 0.22f
        val needsLift = projected > gapCenter + safeHalf * 0.35f
        val tooHigh = birdY < gapCenter - safeHalf * 0.70f

        if (needsLift && !tooHigh && now - lastTap > 430) {
            lastTap = now
            lastStatus = "Импульс отправлен · визуальная модель"
            Diagnostics.event("CONTROL", "Jump command generated frame=$framesReceived birdY=$birdY gapY=$gapCenter")
            return true
        }

        lastStatus = "Сопровождение · v=${"%.0f".format(vy)} px/с"
        return false
    }


    /** Samples captured pixels to separate an empty capture from a detector miss. */
    private fun inspectFrame(bitmap: Bitmap): String {
        val w = bitmap.width
        val h = bitmap.height
        var nonDark = 0
        var redLike = 0
        var blueLike = 0
        var cyanLike = 0
        val nx = 32
        val ny = 48
        val sampleRow = IntArray(w)
        for (iy in 0 until ny) {
            val y = ((iy + 0.5f) * h / ny).toInt().coerceIn(0, h - 1)
            bitmap.getPixels(sampleRow, 0, w, 0, y, w, 1)
            for (ix in 0 until nx) {
                val x = ((ix + 0.5f) * w / nx).toInt().coerceIn(0, w - 1)
                val color = sampleRow[x]
                val r = (color ushr 16) and 255
                val g = (color ushr 8) and 255
                val b = color and 255
                if (r + g + b > 90) nonDark++
                if (r > 115 && r > g * 1.28f && r > b * 1.16f) redLike++
                if (b > 85 && b > r * 1.28f && b > g * 1.04f) blueLike++
                if (b > 125 && g > 85 && b > r * 1.45f && g > r * 1.65f) cyanLike++
            }
        }
        return "${w}x${h}; светлых ${nonDark}/1536; красн. ${redLike}, син. ${blueLike}, бир. ${cyanLike}"
    }

    /**
     * Detects tall cyan gameplay pipes independently of the bird.
     * Menu/result buttons are cyan too, but are not long vertical pipe bodies.
     */
    private fun hasPipeEvidence(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        val step = max(3, w / 240)
        val sw = w / step
        val sh = h / step
        val minRun = max(12, (h * 0.075f / step).toInt())
        val runs = IntArray(sw)
        val sampleRow = IntArray(w)

        // Read each sampled bitmap row once, then update all sampled columns.
        for (y in 0 until sh) {
            bitmap.getPixels(sampleRow, 0, w, 0, y * step, w, 1)
            for (x in 0 until sw step 2) {
                val c = sampleRow[x * step]
                val r = (c ushr 16) and 255
                val g = (c ushr 8) and 255
                val b = c and 255
                val pipeColor = b > 115 && g > 90 &&
                    g > r * 1.35f && b > r * 1.35f
                runs[x] = if (pipeColor) runs[x] + 1 else 0
                if (runs[x] >= minRun) return true
            }
        }
        return false
    }

    fun detect(b: Bitmap): Detection? {
        val w = b.width
        val h = b.height
        if (w < 240 || h < 500) return null

        val step = max(2, w / 360)
        val sw = w / step
        val sh = h / step

        val red = Array(sh) { BooleanArray(sw) }
        val blue = Array(sh) { BooleanArray(sw) }
        val orange = Array(sh) { BooleanArray(sw) }
        val cyan = Array(sh) { BooleanArray(sw) }

        val sampleRow = IntArray(w)
        for (gy in 0 until sh) {
            val y = gy * step
            b.getPixels(sampleRow, 0, w, 0, y, w, 1)
            for (gx in 0 until sw) {
                val c = sampleRow[gx * step]
                val r = (c ushr 16) and 255
                val g = (c ushr 8) and 255
                val bl = c and 255

                red[gy][gx] = r > 115 && r > g * 1.28f && r > bl * 1.16f
                blue[gy][gx] = bl > 85 && bl > r * 1.28f && bl > g * 1.04f
                orange[gy][gx] = r > 145 && g > 65 &&
                    r > g * 1.22f && g > bl * 1.35f
                cyan[gy][gx] = bl > 125 && g > 85 &&
                    bl > r * 1.45f && g > r * 1.65f &&
                    bl > g * 1.08f
            }
        }

        // Rotation-tolerant search: the tilted pixel-art sprite changes its
        // bounding box, so use a wider scan and score stable warm body/beak colors.
        val winW = max(16, (w * 0.115f / step).toInt())
        val winH = max(16, (h * 0.075f / step).toInt())
        var bestScore = 0f
        var birdCx = -1
        var birdCy = -1

        val yStart = (h * 0.08f / step).toInt().coerceAtLeast(0)
        val yEnd = (h * 0.96f / step).toInt().coerceAtMost(sh)
        val xStart = (w * 0.015f / step).toInt().coerceAtLeast(0)
        val xEnd = (w * 0.62f / step).toInt().coerceAtMost(sw)
        // Coarse candidate scan; the selected window is refined below.
        // A 10-12 px stride avoids repeatedly rescanning almost identical windows.
        val stride = max(2, 12 / step)

        for (cy in yStart until yEnd step stride) {
            val ya = (cy - winH / 2).coerceAtLeast(0)
            val yb = (cy + winH / 2).coerceAtMost(sh)

            for (cx in xStart until xEnd step stride) {
                val xa = (cx - winW / 2).coerceAtLeast(0)
                val xb = (cx + winW / 2).coerceAtMost(sw)

                var nr = 0
                var nb = 0
                var no = 0

                for (yy in ya until yb step 3) {
                    for (xx in xa until xb step 3) {
                        if (red[yy][xx]) nr++
                        if (blue[yy][xx]) nb++
                        if (orange[yy][xx]) no++
                    }
                }

                val warm = nr + no
                // The winter skin has a blue body plus warm hat/beak pixels.
                // Requiring both colour families rejects most isolated UI reds,
                // while blue contributes enough to keep the candidate through tilt.
                if (warm >= 4 && nb >= 3) {
                    val centerX = cx * step.toFloat()
                    val centerY = cy * step.toFloat()
                    val continuityPenalty = if (prevX.isFinite() && prevY.isFinite()) {
                        val dx = (centerX - prevX) / (w * 0.22f)
                        val dy = (centerY - prevY) / (h * 0.18f)
                        min(12f, (dx * dx + dy * dy) * 3f)
                    } else 0f
                    val score = warm * 2.35f + no * 1.15f +
                        min(nb, 40) * 0.72f - continuityPenalty
                    if (score > bestScore) {
                        bestScore = score
                        birdCx = cx
                        birdCy = cy
                    }
                }
            }
        }

        if (birdCx < 0) return null

        // Refine bird position and estimate its visible bounding rectangle.
        val bx0 = (birdCx - winW / 2).coerceAtLeast(0)
        val bx1 = (birdCx + winW / 2).coerceAtMost(sw)
        val by0 = (birdCy - winH / 2).coerceAtLeast(0)
        val by1 = (birdCy + winH / 2).coerceAtMost(sh)

        var sumX = 0L
        var sumY = 0L
        var warmCount = 0
        var minBirdX = sw
        var minBirdY = sh
        var maxBirdX = -1
        var maxBirdY = -1

        // First lock onto the warm hat/beak pixels; these are more distinctive
        // than the blue game background.
        for (yy in by0 until by1) {
            for (xx in bx0 until bx1) {
                if (red[yy][xx] || orange[yy][xx]) {
                    sumX += xx
                    sumY += yy
                    warmCount++
                    minBirdX = min(minBirdX, xx)
                    minBirdY = min(minBirdY, yy)
                    maxBirdX = max(maxBirdX, xx)
                    maxBirdY = max(maxBirdY, yy)
                }
            }
        }

        if (warmCount < 4 || maxBirdX < minBirdX || maxBirdY < minBirdY) {
            return null
        }

        // Include the nearby blue body in the hitbox/centroid. A small margin
        // accommodates the sprite's changing tilt without swallowing the sky.
        val margin = 3
        val bodyLeft = (minBirdX - margin).coerceAtLeast(bx0)
        val bodyRight = (maxBirdX + margin).coerceAtMost(bx1 - 1)
        val bodyTop = (minBirdY - margin).coerceAtLeast(by0)
        val bodyBottom = (maxBirdY + margin).coerceAtMost(by1 - 1)
        var blueCount = 0
        for (yy in bodyTop..bodyBottom) {
            for (xx in bodyLeft..bodyRight) {
                if (blue[yy][xx] && !(red[yy][xx] || orange[yy][xx])) {
                    sumX += xx
                    sumY += yy
                    blueCount++
                    minBirdX = min(minBirdX, xx)
                    minBirdY = min(minBirdY, yy)
                    maxBirdX = max(maxBirdX, xx)
                    maxBirdY = max(maxBirdY, yy)
                }
            }
        }

        val count = warmCount + blueCount
        if (count < 7) return null

        val birdX = sumX.toFloat() / count * step
        val birdY = sumY.toFloat() / count * step

        // Find two long cyan pipe sections in the same column.
        val minX = ((birdX + w * 0.20f) / step).toInt().coerceAtLeast(0)
        val maxX = (w * 0.97f / step).toInt().coerceAtMost(sw)
        val minRun = (h * 0.105f / step).toInt()
        val minGap = (h * 0.10f / step).toInt()
        val maxGap = (h * 0.40f / step).toInt()

        data class Run(val top: Int, val bottom: Int)

        var chosen: Pair<Run, Run>? = null
        var chosenX = -1
        var chosenScore = -1

        // Pipe bodies are wide; an 8 px horizontal stride is enough and avoids
        // rescanning nearly identical columns on high-resolution phone frames.
        for (x in minX until maxX step max(2, 8 / step)) {
            val rows = BooleanArray(sh)

            for (y in 0 until sh) {
                var votes = 0
                for (dx in -2..2) {
                    if ((x + dx) in 0 until sw && cyan[y][x + dx]) votes++
                }
                rows[y] = votes >= 2
            }

            val runs = ArrayList<Run>()
            var runStart = -1

            for (y in 0..sh) {
                val on = y < sh && rows[y]
                if (on && runStart < 0) runStart = y

                if (!on && runStart >= 0) {
                    if (y - runStart >= minRun) {
                        runs.add(Run(runStart, y))
                    }
                    runStart = -1
                }
            }

            if (runs.size < 2) continue

            for (i in 0 until runs.lastIndex) {
                for (j in i + 1 until runs.size) {
                    val upper = runs[i]
                    val lower = runs[j]
                    val gap = lower.top - upper.bottom

                    if (gap !in minGap..maxGap) continue

                    val score = (upper.bottom - upper.top) +
                        (lower.bottom - lower.top)

                    if (chosenX < 0 || x < chosenX ||
                        (x == chosenX && score > chosenScore)
                    ) {
                        chosenScore = score
                        chosen = upper to lower
                        chosenX = x
                    }
                }
            }
        }

        val pair = chosen ?: return null
        val top = pair.first.bottom * step
        val bottom = pair.second.top * step

        if (bottom <= top) return null

        val gapHeight = bottom - top
        if (gapHeight < h * 0.10f || gapHeight > h * 0.40f) {
            return null
        }

        // Estimate pipe horizontal edges around the detected pipe column.
        fun horizontalPipeBounds(y: Int): Pair<Int, Int> {
            val row = y.coerceIn(0, sh - 1)
            var left = chosenX
            var right = chosenX
            var misses = 0

            var x = chosenX - 1
            while (x >= 0 && misses < 3) {
                if (cyan[row][x]) {
                    left = x
                    misses = 0
                } else {
                    misses++
                }
                x--
            }

            misses = 0
            x = chosenX + 1
            while (x < sw && misses < 3) {
                if (cyan[row][x]) {
                    right = x
                    misses = 0
                } else {
                    misses++
                }
                x++
            }

            return Pair(left * step, (right + 1) * step)
        }

        val upperBounds = horizontalPipeBounds(
            (pair.first.top + pair.first.bottom) / 2
        )
        val lowerBounds = horizontalPipeBounds(
            (pair.second.top + pair.second.bottom) / 2
        )

        val pipeLeft = min(upperBounds.first, lowerBounds.first).toFloat()
        val pipeRight = max(upperBounds.second, lowerBounds.second).toFloat()

        val confidence = (
            0.66f +
                min(0.20f, bestScore / 260f) +
                min(0.10f, chosenScore.toFloat() / (sh * 1.5f))
            ).coerceAtMost(0.96f)

        return Detection(
            birdY = birdY,
            gapY = (top + bottom) / 2f,
            gapTop = top,
            gapBottom = bottom,
            confidence = confidence,
            birdLeft = minBirdX * step.toFloat(),
            birdTop = minBirdY * step.toFloat(),
            birdRight = (maxBirdX + 1) * step.toFloat(),
            birdBottom = (maxBirdY + 1) * step.toFloat(),
            pipeLeft = pipeLeft,
            pipeRight = pipeRight,
            upperPipeTop = pair.first.top * step.toFloat(),
            upperPipeBottom = pair.first.bottom * step.toFloat(),
            lowerPipeTop = pair.second.top * step.toFloat(),
            lowerPipeBottom = pair.second.bottom * step.toFloat()
        )
    }
}
