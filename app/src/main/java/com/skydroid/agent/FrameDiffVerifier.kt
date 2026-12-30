package com.skydroid.agent

import android.graphics.Bitmap
import java.util.Locale
import kotlin.math.abs

/**
 * Pure-Kotlin frame change detector with lightweight Bitmap sampling.
 * Detects whether an agent action actually changed the screen so SkyDroid can
 * recover quickly from dead taps, loading screens, and Roblox Play button hovers.
 */
object FrameDiffVerifier {
    const val DEFAULT_THRESHOLD = 3.2f

    data class DiffResult(
        val changed: Boolean,
        val mad: Float,
        val note: String,
        val badge: String
    )

    private val lock = Any()

    @Volatile
    private var previousSample: IntArray? = null

    @Volatile
    var lastDiffNote: String = ""
        private set

    @Volatile
    var lastDiffMad: Float = 0f
        private set

    @Volatile
    var lastChanged: Boolean = true
        private set

    @Volatile
    var noChangeStreak: Int = 0
        private set

    /**
     * Mean absolute RGB channel difference in 0..255 between two ARGB pixel sample arrays.
     * Pure Kotlin (no android.graphics.Color dependency) so JVM unit tests run directly.
     */
    fun computeMad(before: IntArray, after: IntArray): Float {
        val n = minOf(before.size, after.size)
        if (n <= 0) return 0f
        var total = 0L
        for (i in 0 until n) {
            val c1 = before[i]
            val c2 = after[i]
            val dr = abs(((c1 ushr 16) and 0xFF) - ((c2 ushr 16) and 0xFF))
            val dg = abs(((c1 ushr 8) and 0xFF) - ((c2 ushr 8) and 0xFF))
            val db = abs((c1 and 0xFF) - (c2 and 0xFF))
            total += dr + dg + db
        }
        return total.toFloat() / (n * 3f)
    }

    /** Returns true when mean absolute RGB difference meets or exceeds [threshold]. */
    fun didScreenChange(before: IntArray, after: IntArray, threshold: Float = DEFAULT_THRESHOLD): Boolean {
        if (before.isEmpty() || after.isEmpty()) return false
        return computeMad(before, after) >= threshold
    }

    /** Samples an evenly spaced [gridW]x[gridH] ARGB grid from [bmp] with zero extra Bitmap allocations. */
    fun sampleBitmap(bmp: Bitmap, gridW: Int = 16, gridH: Int = 16): IntArray {
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0 || bmp.config == Bitmap.Config.HARDWARE) return IntArray(0)
        val w = gridW.coerceIn(1, 64)
        val h = gridH.coerceIn(1, 64)
        val out = IntArray(w * h)
        val bw = bmp.width
        val bh = bmp.height
        for (gy in 0 until h) {
            val y = (((gy + 0.5f) / h) * bh).toInt().coerceIn(0, bh - 1)
            val rowOff = gy * w
            for (gx in 0 until w) {
                val x = (((gx + 0.5f) / w) * bw).toInt().coerceIn(0, bw - 1)
                out[rowOff + gx] = bmp.getPixel(x, y)
            }
        }
        return out
    }

    fun formatDiffNote(changed: Boolean, mad: Float): String {
        val d = String.format(Locale.US, "%.1f", mad)
        return if (changed) {
            "CHANGED (diff $d)"
        } else {
            "NO_CHANGE (diff $d) — tap had no effect, try firmer hold/different spot/scroll!"
        }
    }

    fun formatBadge(changed: Boolean): String = if (changed) "OK" else "NO_CHG"

    /** Compares [before] and [after], updates internal state, and returns a concise [DiffResult]. */
    fun compareAndRecord(before: IntArray, after: IntArray, threshold: Float = DEFAULT_THRESHOLD): DiffResult {
        val mad = computeMad(before, after)
        val changed = before.isNotEmpty() && after.isNotEmpty() && mad >= threshold
        val note = formatDiffNote(changed, mad)
        val badge = formatBadge(changed)
        synchronized(lock) {
            previousSample = if (after.isNotEmpty()) after.copyOf() else previousSample
            lastDiffMad = mad
            lastChanged = changed
            lastDiffNote = note
            noChangeStreak = if (changed) 0 else (noChangeStreak + 1)
        }
        return DiffResult(changed, mad, note, badge)
    }

    /**
     * Records the latest captured frame sample and compares it against the previous sample if present.
     * Returns null on the very first frame after [reset].
     */
    fun recordFrame(sample: IntArray, threshold: Float = DEFAULT_THRESHOLD): DiffResult? {
        if (sample.isEmpty()) return null
        return synchronized(lock) {
            val prev = previousSample
            previousSample = sample.copyOf()
            if (prev == null) return@synchronized null
            val mad = computeMad(prev, sample)
            val changed = mad >= threshold
            val note = formatDiffNote(changed, mad)
            val badge = formatBadge(changed)
            lastDiffMad = mad
            lastChanged = changed
            lastDiffNote = note
            noChangeStreak = if (changed) 0 else (noChangeStreak + 1)
            DiffResult(changed, mad, note, badge)
        }
    }

    fun reset() {
        synchronized(lock) {
            previousSample = null
            lastDiffNote = ""
            lastDiffMad = 0f
            lastChanged = true
            noChangeStreak = 0
        }
    }
}
