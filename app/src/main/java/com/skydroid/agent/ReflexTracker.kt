package com.skydroid.agent

import android.graphics.Bitmap

/**
 * Fast pure-Kotlin bitmap target finder (<20ms on ~360px frame, zero ML dependencies)
 * that detects vivid red/orange/cyan/neon moving game targets against a dark or neutral scene.
 */
object ReflexTracker {
    private const val GRID = 12
    private const val MIN_CLUSTER_HITS = 3
    private const val MAX_VIVID_RATIO = 0.32f
    private const val MAX_SPREAD_NORM = 380f

    /**
     * Scans a sampled stride of [bitmap] for an isolated vivid red/orange/cyan/neon cluster
     * standing out against a dark or neutral background.
     * Returns normalized `0..1000` centroid `(nx, ny)` or `null` if no clear target exists.
     */
    fun findBrightTarget(bitmap: Bitmap): Pair<Float, Float>? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 12 || h < 12) return null

        val step = maxOf(2, minOf(w, h) / 72)
        val xStart = (w * 0.04f).toInt().coerceAtLeast(0)
        val xEnd = (w * 0.96f).toInt().coerceAtMost(w)
        val yStart = (h * 0.08f).toInt().coerceAtLeast(0)
        val yEnd = (h * 0.88f).toInt().coerceAtMost(h)
        if (xEnd <= xStart || yEnd <= yStart) return null

        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        // Pass 1: estimate background luminance & reject washed-out bright frames
        var totalSamples = 0
        var lumaSum = 0L
        var y = yStart
        while (y < yEnd) {
            val rowOff = y * w
            var x = xStart
            while (x < xEnd) {
                val p = pixels[rowOff + x]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                lumaSum += (r * 3 + g * 6 + b) / 10
                totalSamples++
                x += step
            }
            y += step
        }
        if (totalSamples < 16) return null
        val meanLuma = lumaSum.toFloat() / totalSamples

        // Pass 2: bin vivid target pixels into a 12x12 spatial grid
        val cellHits = IntArray(GRID * GRID)
        val cellSumX = FloatArray(GRID * GRID)
        val cellSumY = FloatArray(GRID * GRID)
        var totalHits = 0
        val invW = 1000f / w
        val invH = 1000f / h
        val spanW = (xEnd - xStart).toFloat()
        val spanH = (yEnd - yStart).toFloat()

        y = yStart
        while (y < yEnd) {
            val rowOff = y * w
            val gy = (((y - yStart) / spanH) * GRID).toInt().coerceIn(0, GRID - 1)
            var x = xStart
            while (x < xEnd) {
                val p = pixels[rowOff + x]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val luma = (r * 3 + g * 6 + b) / 10

                if (isVividTarget(r, g, b, luma, meanLuma)) {
                    val gx = (((x - xStart) / spanW) * GRID).toInt().coerceIn(0, GRID - 1)
                    val idx = gy * GRID + gx
                    cellHits[idx]++
                    cellSumX[idx] += x * invW
                    cellSumY[idx] += y * invH
                    totalHits++
                }
                x += step
            }
            y += step
        }

        if (totalHits < MIN_CLUSTER_HITS) return null
        if (totalHits.toFloat() / totalSamples > MAX_VIVID_RATIO) return null

        // Find peak 3x3 neighborhood across the 12x12 grid
        var bestScore = 0
        var bestGx = -1
        var bestGy = -1
        for (gy in 0 until GRID) {
            for (gx in 0 until GRID) {
                var score = 0
                for (dy in -1..1) {
                    val ny = gy + dy
                    if (ny !in 0 until GRID) continue
                    for (dx in -1..1) {
                        val nx = gx + dx
                        if (nx !in 0 until GRID) continue
                        score += cellHits[ny * GRID + nx]
                    }
                }
                if (score > bestScore) {
                    bestScore = score
                    bestGx = gx
                    bestGy = gy
                }
            }
        }
        if (bestScore < MIN_CLUSTER_HITS || bestGx < 0 || bestGy < 0) return null

        // Centroid of the winning 3x3 cluster + isolation check
        var cHits = 0
        var sumX = 0f
        var sumY = 0f
        var minX = 1000f
        var maxX = 0f
        var minY = 1000f
        var maxY = 0f
        for (dy in -1..1) {
            val ny = bestGy + dy
            if (ny !in 0 until GRID) continue
            for (dx in -1..1) {
                val nx = bestGx + dx
                if (nx !in 0 until GRID) continue
                val idx = ny * GRID + nx
                val hits = cellHits[idx]
                if (hits > 0) {
                    val cx = cellSumX[idx] / hits
                    val cy = cellSumY[idx] / hits
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy
                    sumX += cellSumX[idx]
                    sumY += cellSumY[idx]
                    cHits += hits
                }
            }
        }
        if (cHits < MIN_CLUSTER_HITS) return null
        if (maxX - minX > MAX_SPREAD_NORM || maxY - minY > MAX_SPREAD_NORM) return null
        // Require the winning cluster to represent a meaningful share of all vivid pixels
        if (cHits.toFloat() / totalHits < 0.35f) return null

        return (sumX / cHits).coerceIn(0f, 1000f) to (sumY / cHits).coerceIn(0f, 1000f)
    }

    private fun isVividTarget(r: Int, g: Int, b: Int, luma: Int, meanLuma: Float): Boolean {
        val maxC = maxOf(r, maxOf(g, b))
        val minC = minOf(r, minOf(g, b))
        val sat = maxC - minC
        if (maxC < 160 || sat < 95) return false
        // Contrast against dark/neutral background (allow bright targets even on mid-gray scenes)
        if (meanLuma > 185f && luma <= meanLuma + 10f) return false

        val isRedOrange = r >= 175 && r - g >= 45 && r - b >= 60
        val isCyan = b >= 165 && g >= 145 && b - r >= 55
        val isNeonLime = g >= 185 && g - r >= 40 && g - b >= 55
        val isNeonMagenta = r >= 175 && b >= 155 && g <= 110
        return isRedOrange || isCyan || isNeonLime || isNeonMagenta
    }
}
