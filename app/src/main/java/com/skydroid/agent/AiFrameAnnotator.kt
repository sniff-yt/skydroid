package com.skydroid.agent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * Renders crisp Set-of-Marks numbered boxes (either 4x6 / 6x4 game grid OR interactive UI element
 * boxes), the AI-only virtual mouse cursor, last swipe trail, and keyboard bar directly onto the
 * offscreen frame sent ONLY to the AI. Nothing here is ever drawn over the user's screen.
 */
class AiFrameAnnotator {
    private var lastX = 500f
    private var lastY = 500f
    private var hasCursor = false
    private var lastKey = ""
    private var lastSwipe: FloatArray? = null

    private val boxStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 78, 141, 245)
        strokeWidth = 1.6f
        style = Paint.Style.STROKE
    }
    private val uiBoxStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(195, 52, 199, 123)
        strokeWidth = 2.0f
        style = Paint.Style.STROKE
    }
    private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 11, 12, 18)
        style = Paint.Style.FILL
    }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 14f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val shadowBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(185, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val cursorFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(168, 199, 250)
        style = Paint.Style.FILL
    }
    private val cursorStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 129, 201, 149)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11f
        isFakeBoldText = true
    }
    private val rect = RectF()
    private val badgeRect = RectF()
    private val arrow = Path()

    fun recordTap(nx: Float, ny: Float) {
        lastX = nx
        lastY = ny
        lastSwipe = null
        hasCursor = true
    }

    fun recordSwipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        lastX = x2
        lastY = y2
        lastSwipe = floatArrayOf(x1, y1, x2, y2)
        hasCursor = true
    }

    fun recordKey(key: String) {
        lastKey = key.uppercase().take(12)
    }

    fun reset() {
        hasCursor = false
        lastSwipe = null
        lastKey = ""
    }

    /** Returns a mutable copy annotated with numbered boxes, cursor, trail, and keyboard bar. */
    fun annotateForAi(
        src: Bitmap,
        gameMode: Boolean,
        boxes: List<ScreenBox> = emptyList()
    ): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val w = out.width.toFloat()
        val h = out.height.toFloat()
        val activeBoxes = boxes.ifEmpty { ScreenGridMapper.buildGrid(out.width, out.height) }

        // Crisp Set-of-Marks numbered boxes (high contrast for ultra-fast small-model grounding!)
        val tSize = (minOf(w, h) * 0.044f).coerceIn(11f, 20f)
        badgeText.textSize = tSize
        val padX = tSize * 0.42f
        val padY = tSize * 0.28f

        for (b in activeBoxes) {
            val l = (b.left / 1000f * w).coerceIn(0f, w - 1f)
            val t = (b.top / 1000f * h).coerceIn(0f, h - 1f)
            val r = (b.right / 1000f * w).coerceIn(l + 1f, w)
            val bt = (b.bottom / 1000f * h).coerceIn(t + 1f, h)
            rect.set(l, t, r, bt)
            c.drawRect(rect, if (b.isUiElement) uiBoxStroke else boxStroke)

            val num = b.id.toString()
            val tw = badgeText.measureText(num)
            val bx = if (b.isUiElement) (l + tw / 2f + padX).coerceIn(tw / 2f + 2f, w - tw / 2f - 2f) else rect.centerX()
            val by = if (b.isUiElement) (t + tSize * 0.55f + 2f).coerceIn(tSize, h - tSize) else rect.centerY()
            badgeRect.set(
                bx - tw / 2f - padX,
                by - tSize * 0.65f - padY,
                bx + tw / 2f + padX,
                by + tSize * 0.25f + padY
            )
            c.drawRoundRect(badgeRect, 6f, 6f, badgeBg)
            c.drawText(num, bx, by + tSize * 0.14f, badgeText)
        }

        // Last swipe vector
        lastSwipe?.let { s ->
            c.drawLine(s[0] / 1000f * w, s[1] / 1000f * h, s[2] / 1000f * w, s[3] / 1000f * h, trailPaint)
        }

        // AI-only virtual mouse pointer
        if (hasCursor) {
            val px = (lastX / 1000f * w).coerceIn(0f, w - 1f)
            val py = (lastY / 1000f * h).coerceIn(0f, h - 1f)
            c.drawCircle(px, py, 9f, trailPaint)
            arrow.reset()
            arrow.moveTo(px, py)
            arrow.lineTo(px + 13f, py + 7f)
            arrow.lineTo(px + 7f, py + 9f)
            arrow.lineTo(px + 4f, py + 16f)
            arrow.close()
            c.drawPath(arrow, cursorFill)
            c.drawPath(arrow, cursorStroke)
        }

        // AI-only compact virtual keyboard indicator along bottom edge
        if (gameMode || lastKey.isNotEmpty()) {
            val barH = 20f
            val y0 = h - barH - 2f
            rect.set(3f, y0, w - 3f, h - 2f)
            c.drawRoundRect(rect, 5f, 5f, shadowBg)
            val label = if (gameMode) {
                "BOX 1-${activeBoxes.size} | KEYS[WASD SPACE E F] | (${lastX.toInt()},${lastY.toInt()})${if (lastKey.isNotEmpty()) " $lastKey" else ""}"
            } else {
                "BOX 1-${activeBoxes.size} | (${lastX.toInt()},${lastY.toInt()}) $lastKey"
            }
            c.drawText(label, 8f, y0 + 14f, textPaint)
        }

        return out
    }
}
