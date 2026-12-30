package com.skydroid.agent

/**
 * Single numbered box on the normalized 0..1000 screen grid.
 * Used both for Set-of-Marks UI elements (App Mode) and fast 4x6 / 6x4 Game Mode cells.
 */
data class ScreenBox(
    val id: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val label: String = "",
    val isUiElement: Boolean = false
) {
    val centerX: Float get() = ((left + right) / 2f).coerceIn(0f, 1000f)
    val centerY: Float get() = ((top + bottom) / 2f).coerceIn(0f, 1000f)
}

/**
 * Maps any Android screen into ultra-fast numbered boxes so the AI can reply with
 * tiny 4-token JSON like {"action":"tap","box":14} or {"action":"swipe","from_box":14,"to_box":10}
 * instead of guessing 0..1000 coordinates.
 */
object ScreenGridMapper {

    /**
     * Generates a clean numbered grid covering the entire screen:
     * - Portrait (h >= w): 4 columns x 6 rows = 24 boxes (1..24)
     * - Landscape (w > h): 6 columns x 4 rows = 24 boxes (1..24)
     */
    fun buildGrid(screenW: Int, screenH: Int): List<ScreenBox> {
        val landscape = screenW > screenH
        val cols = if (landscape) 6 else 4
        val rows = if (landscape) 4 else 6
        val cellW = 1000f / cols
        val cellH = 1000f / rows
        val out = ArrayList<ScreenBox>(cols * rows)
        var id = 1
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                out.add(
                    ScreenBox(
                        id = id++,
                        left = c * cellW,
                        top = r * cellH,
                        right = (c + 1) * cellW,
                        bottom = (r + 1) * cellH,
                        label = "",
                        isUiElement = false
                    )
                )
            }
        }
        return out
    }

    /** Formats a compact prompt table of UI boxes for ultra-fast text-only or vision grounding. */
    fun formatBoxTable(boxes: List<ScreenBox>, maxItems: Int = 24): String {
        if (boxes.isEmpty()) return ""
        return boxes.take(maxItems).joinToString(" | ") { b ->
            val lbl = b.label.take(22)
            if (lbl.isNotEmpty()) "[${b.id}] $lbl" else "[${b.id}]"
        }
    }

    fun resolveCenter(boxes: List<ScreenBox>, id: Int): Pair<Float, Float>? {
        val box = boxes.firstOrNull { it.id == id } ?: return null
        return box.centerX to box.centerY
    }

    fun gridDims(screenW: Int, screenH: Int): Pair<Int, Int> =
        if (screenW > screenH) 6 to 4 else 4 to 6
}
