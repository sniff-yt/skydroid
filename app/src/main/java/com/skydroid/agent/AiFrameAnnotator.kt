package com.skydroid.agent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * Renders crisp Set-of-Marks numbered boxes (either 4x6 / 6x4 game grid, 6x8 / 8x6 fine grid,
 * or interactive UI element boxes), optional 3x3 sub-boxes, last diff status badge, the
 * AI-only virtual mouse cursor, last swipe trail, and the ALWAYS-ON AI-only virtual keyboard
 * strip directly onto the offscreen frame sent ONLY to the AI. Nothing here is ever drawn over
 * the user's screen.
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
    private val subBoxStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 193, 7)
        strokeWidth = 1.5f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(6f, 4f), 0f)
    }
    private val subBadgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 38, 28, 0)
        style = Paint.Style.FILL
    }
    private val subBadgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 213, 79)
        textSize = 11f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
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
        color = Color.argb(205, 8, 10, 16)
        style = Paint.Style.FILL
    }
    private val diffBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 18, 24, 38)
        style = Paint.Style.FILL
    }
    private val diffStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 255, 193, 7)
        strokeWidth = 1.2f
        style = Paint.Style.STROKE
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
        textSize = 10.5f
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

    /**
     * Returns a mutable copy annotated with numbered boxes, optional 3x3 amber sub-boxes,
     * optional top-right diff badge, AI-only cursor/swipe trail, and the ALWAYS-ON AI-only
     * virtual keyboard strip.
     */
    fun annotateForAi(
        src: Bitmap,
        gameMode: Boolean,
        boxes: List<ScreenBox> = emptyList(),
        subBoxes: List<ScreenBox> = emptyList(),
        lastDiffNote: String = ""
    ): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val w = out.width.toFloat()
        val h = out.height.toFloat()
        val activeBoxes = boxes.ifEmpty { ScreenGridMapper.buildGrid(out.width, out.height) }

        // Crisp Set-of-Marks numbered boxes — TOP-LEFT corner badges NEVER cover buttons or targets!
        val tSize = (minOf(w, h) * 0.032f).coerceIn(9f, 15f)
        badgeText.textSize = tSize
        boxStroke.color = Color.argb(90, 78, 141, 245)
        badgeBg.color = Color.argb(155, 11, 12, 18)
        val padX = tSize * 0.34f
        val padY = tSize * 0.22f

        for (b in activeBoxes) {
            val l = (b.left / 1000f * w).coerceIn(0f, w - 1f)
            val t = (b.top / 1000f * h).coerceIn(0f, h - 1f)
            val r = (b.right / 1000f * w).coerceIn(l + 1f, w)
            val bt = (b.bottom / 1000f * h).coerceIn(t + 1f, h)
            rect.set(l, t, r, bt)
            c.drawRect(rect, if (b.isUiElement) uiBoxStroke else boxStroke)

            val num = b.id.toString()
            val tw = badgeText.measureText(num)
            val bx = (l + tw / 2f + padX + 2f).coerceIn(tw / 2f + 2f, w - tw / 2f - 2f)
            val by = (t + tSize * 0.65f + 2f).coerceIn(tSize, h - tSize)
            badgeRect.set(
                bx - tw / 2f - padX,
                by - tSize * 0.65f - padY,
                bx + tw / 2f + padX,
                by + tSize * 0.25f + padY
            )
            c.drawRoundRect(badgeRect, 5f, 5f, badgeBg)
            c.drawText(num, bx, by + tSize * 0.14f, badgeText)
        }

        // Optional 3x3 precision sub-boxes in crisp dashed amber/gold
        if (subBoxes.isNotEmpty()) {
            val sSize = (minOf(w, h) * 0.032f).coerceIn(8f, 14f)
            subBadgeText.textSize = sSize
            val sPadX = sSize * 0.32f
            val sPadY = sSize * 0.22f
            for (sb in subBoxes) {
                val l = (sb.left / 1000f * w).coerceIn(0f, w - 1f)
                val t = (sb.top / 1000f * h).coerceIn(0f, h - 1f)
                val r = (sb.right / 1000f * w).coerceIn(l + 1f, w)
                val bt = (sb.bottom / 1000f * h).coerceIn(t + 1f, h)
                rect.set(l, t, r, bt)
                c.drawRect(rect, subBoxStroke)

                val num = sb.id.toString()
                val tw = subBadgeText.measureText(num)
                val bx = rect.centerX()
                val by = rect.centerY()
                badgeRect.set(
                    bx - tw / 2f - sPadX,
                    by - sSize * 0.65f - sPadY,
                    bx + tw / 2f + sPadX,
                    by + sSize * 0.25f + sPadY
                )
                c.drawRoundRect(badgeRect, 4f, 4f, subBadgeBg)
                c.drawText(num, bx, by + sSize * 0.14f, subBadgeText)
            }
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

        // Compact top-right diff badge when present
        val note = lastDiffNote.trim()
        if (note.isNotEmpty()) {
            val clipped = note.take(28)
            textPaint.textSize = (minOf(w, h) * 0.028f).coerceIn(9f, 12f)
            val nw = textPaint.measureText(clipped)
            val pad = 6f
            val bh = textPaint.textSize + 8f
            val rEdge = w - 4f
            val lEdge = (rEdge - nw - pad * 2f).coerceAtLeast(4f)
            rect.set(lEdge, 4f, rEdge, 4f + bh)
            c.drawRoundRect(rect, 5f, 5f, diffBg)
            c.drawRoundRect(rect, 5f, 5f, diffStroke)
            c.drawText(clipped, lEdge + pad, 4f + bh - 5.5f, textPaint)
        }

        // ALWAYS-ON AI-only virtual keyboard strip along bottom edge (never shown to user, no toggle)
        val barH = (h * 0.046f).coerceIn(18f, 24f)
        val y0 = h - barH - 2f
        rect.set(3f, y0, w - 3f, h - 2f)
        c.drawRoundRect(rect, 5f, 5f, shadowBg)
        textPaint.textSize = (barH * 0.50f).coerceIn(8.5f, 11.5f)
        val keyHint = if (lastKey.isNotEmpty()) " $lastKey" else ""
        val label = if (gameMode) {
            "MOVE[UP/DN/LT/RT] KEYS[W A S D SPACE E F] | B1-${activeBoxes.size} (${lastX.toInt()},${lastY.toInt()})$keyHint"
        } else {
            "KEYS[TYPE BACK HOME ENTER] | B1-${activeBoxes.size} (${lastX.toInt()},${lastY.toInt()})$keyHint"
        }
        c.drawText(label, 8f, y0 + barH * 0.68f, textPaint)

        return out
    }
}
