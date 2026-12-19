
package com.flappypilot.control

import android.graphics.Bitmap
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

    @Volatile var latestDetection: Detection? = null
    @Volatile var detectorDiagnostic: String = "Ожидание первого кадра"

    private var missedFrames = 0
    private var prevY = Float.NaN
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
        prevY = Float.NaN
        prevTime = 0
        lastTap = 0
        stableFrames = 0
        missedFrames = 0
        autopilotEnabled = false
        detectorDiagnostic = "Отслеживание сброшено"
        lastBirdY = Float.NaN
        lastGapY = Float.NaN
        confidence = 0f
        latestDetection = null
        lastStatus = "Сброшено"
    }

    /** Returns true when a tap should be sent. */
    @Synchronized
    fun onFrame(bitmap: Bitmap, now: Long = System.currentTimeMillis()): Boolean {
        val d = detect(bitmap)

        if (d == null) {
            missedFrames++
            stableFrames = 0
            confidence = 0f
            latestDetection = null
            lastBirdY = Float.NaN
            lastGapY = Float.NaN
            if (missedFrames >= 3) {
                autopilotEnabled = false
            }
            lastStatus = if (autopilotEnabled) {
                "$detectorDiagnostic · пропуск $missedFrames/3"
            } else {
                "$detectorDiagnostic — автопилот выключен"
            }
            prevY = Float.NaN
            prevTime = 0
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
            return true
        }

        lastStatus = "Сопровождение · v=${"%.0f".format(vy)} px/с"
        return false
    }

    fun detect(b: Bitmap): Detection? {
        val w = b.width
        val h = b.height
        if (w < 240 || h < 500) {
            detectorDiagnostic = "Кадр слишком маленький: ${w}x${h}"
            return null
        }
        detectorDiagnostic = "Проверка изображения"

        val step = max(2, w / 360)
        val sw = w / step
        val sh = h / step

        val red = Array(sh) { BooleanArray(sw) }
        val blue = Array(sh) { BooleanArray(sw) }
        val orange = Array(sh) { BooleanArray(sw) }
        val cyan = Array(sh) { BooleanArray(sw) }

        for (gy in 0 until sh) {
            val y = gy * step
            for (gx in 0 until sw) {
                val c = b.getPixel(gx * step, y)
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

        // Find the bird in the left part of the screen.
        val winW = max(22, (w * 0.17f / step).toInt())
        val winH = max(22, (h * 0.105f / step).toInt())
        var bestScore = 0f
        var birdCx = -1
        var birdCy = -1

        val yStart = (h * 0.20f / step).toInt().coerceAtLeast(0)
        val yEnd = (h * 0.90f / step).toInt().coerceAtMost(sh)
        val xEnd = (w * 0.36f / step).toInt().coerceAtMost(sw)
        val stride = max(2, 5 / step)

        for (cy in yStart until yEnd step stride) {
            val ya = (cy - winH / 2).coerceAtLeast(0)
            val yb = (cy + winH / 2).coerceAtMost(sh)

            for (cx in (w * 0.035f / step).toInt() until xEnd step stride) {
                val xa = (cx - winW / 2).coerceAtLeast(0)
                val xb = (cx + winW / 2).coerceAtMost(sw)

                var nr = 0
                var nb = 0
                var no = 0

                for (yy in ya until yb step 2) {
                    for (xx in xa until xb step 2) {
                        if (red[yy][xx]) nr++
                        if (blue[yy][xx]) nb++
                        if (orange[yy][xx]) no++
                    }
                }

                if (nr >= 7 && nb >= 12 && no >= 2) {
                    val score = nr * 2.2f + no * 3.2f + nb * 0.28f
                    if (score > bestScore) {
                        bestScore = score
                        birdCx = cx
                        birdCy = cy
                    }
                }
            }
        }

        if (birdCx < 0) {
            detectorDiagnostic = "Птица не найдена: не совпали цвета шапки, тела и клюва"
            return null
        }

        // Refine bird position and estimate its visible bounding rectangle.
        val bx0 = (birdCx - winW / 2).coerceAtLeast(0)
        val bx1 = (birdCx + winW / 2).coerceAtMost(sw)
        val by0 = (birdCy - winH / 2).coerceAtLeast(0)
        val by1 = (birdCy + winH / 2).coerceAtMost(sh)

        var sumX = 0L
        var sumY = 0L
        var count = 0
        var minBirdX = sw
        var minBirdY = sh
        var maxBirdX = -1
        var maxBirdY = -1

        for (yy in by0 until by1) {
            for (xx in bx0 until bx1) {
                if (red[yy][xx] || orange[yy][xx] ||
                    (blue[yy][xx] && yy > birdCy - winH / 3)
                ) {
                    sumX += xx
                    sumY += yy
                    count++

                    minBirdX = min(minBirdX, xx)
                    minBirdY = min(minBirdY, yy)
                    maxBirdX = max(maxBirdX, xx)
                    maxBirdY = max(maxBirdY, yy)
                }
            }
        }

        if (count < 18 || maxBirdX < minBirdX || maxBirdY < minBirdY) {
            detectorDiagnostic = "Кандидат птицы найден, но контур слишком слабый"
            return null
        }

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

        for (x in minX until maxX step max(1, 3 / step)) {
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

        val pair = chosen ?: run {
            detectorDiagnostic = "Птица найдена, но пара бирюзовых труб не найдена"
            return null
        }
        val top = pair.first.bottom * step
        val bottom = pair.second.top * step

        if (bottom <= top) {
            detectorDiagnostic = "Некорректная геометрия прохода между трубами"
            return null
        }

        val gapHeight = bottom - top
        if (gapHeight < h * 0.10f || gapHeight > h * 0.40f) {
            detectorDiagnostic = "Найденный проход не прошёл проверку размера"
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
            0.72f +
                min(0.16f, bestScore / 900f) +
                min(0.08f, chosenScore.toFloat() / (sh * 1.5f))
            ).coerceAtMost(0.96f)

        detectorDiagnostic = "Птица и проход найдены"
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
