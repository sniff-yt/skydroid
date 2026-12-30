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

    /**
     * Generates a finer 48-box numbered grid covering the entire screen:
     * - Portrait (h >= w): 6 columns x 8 rows = 48 boxes (1..48)
     * - Landscape (w > h): 8 columns x 6 rows = 48 boxes (1..48)
     */
    fun buildFineGrid(screenW: Int, screenH: Int): List<ScreenBox> {
        val landscape = screenW > screenH
        val cols = if (landscape) 8 else 6
        val rows = if (landscape) 6 else 8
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

    /**
     * Generates 3x3 = 9 numbered sub-boxes (1..9) strictly inside [parent]'s bounds
     * for precision tap refinement.
     */
    fun buildSubBoxes(parent: ScreenBox): List<ScreenBox> {
        val pLeft = parent.left.coerceIn(0f, 1000f)
        val pTop = parent.top.coerceIn(0f, 1000f)
        val pRight = parent.right.coerceIn(pLeft, 1000f)
        val pBottom = parent.bottom.coerceIn(pTop, 1000f)
        val cellW = (pRight - pLeft) / 3f
        val cellH = (pBottom - pTop) / 3f
        val out = ArrayList<ScreenBox>(9)
        var id = 1
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                val l = (pLeft + c * cellW).coerceIn(pLeft, pRight)
                val t = (pTop + r * cellH).coerceIn(pTop, pBottom)
                val rgt = (if (c == 2) pRight else pLeft + (c + 1) * cellW).coerceIn(l, pRight)
                val btm = (if (r == 2) pBottom else pTop + (r + 1) * cellH).coerceIn(t, pBottom)
                val curId = id++
                out.add(
                    ScreenBox(
                        id = curId,
                        left = l,
                        top = t,
                        right = rgt,
                        bottom = btm,
                        label = "${parent.id}.$curId",
                        isUiElement = false
                    )
                )
            }
        }
        return out
    }
}
