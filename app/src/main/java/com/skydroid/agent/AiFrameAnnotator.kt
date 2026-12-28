package com.skydroid.agent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * Renders the virtual mouse cursor, last-action marker, subtle 0..1000 coordinate ruler,
 * and virtual keyboard/WASD state directly onto the offscreen frame sent ONLY to the AI.
 * Nothing here is ever drawn over the user's screen.
 */
class AiFrameAnnotator {
    private var lastX = 500f
    private var lastY = 500f
    private var hasCursor = false
    private var lastKey = ""
    private var lastSwipe: FloatArray? = null

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(46, 255, 255, 255)
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }
    private val rulerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 255, 255, 255)
        textSize = 11f
    }
    private val shadowBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 0, 0, 0)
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
        color = Color.argb(200, 129, 201, 149)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12f
        isFakeBoldText = true
    }
    private val keyRect = RectF()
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

    /** Returns a mutable copy annotated with AI-only cursor, grid, and virtual keyboard bar. */
    fun annotateForAi(src: Bitmap, gameMode: Boolean): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val w = out.width.toFloat()
        val h = out.height.toFloat()

        // Subtle 0..1000 reference grid for accurate small-model grounding
        for (tick in listOf(250, 500, 750)) {
            val gx = tick / 1000f * w
            val gy = tick / 1000f * h
            c.drawLine(gx, 0f, gx, h, gridPaint)
            c.drawLine(0f, gy, w, gy, gridPaint)
            c.drawText(tick.toString(), gx + 2f, 12f, rulerPaint)
            c.drawText(tick.toString(), 3f, gy - 3f, rulerPaint)
        }

        // Last swipe vector
        lastSwipe?.let { s ->
            c.drawLine(s[0] / 1000f * w, s[1] / 1000f * h, s[2] / 1000f * w, s[3] / 1000f * h, trailPaint)
        }

        // AI-only virtual mouse pointer
        if (hasCursor) {
            val px = (lastX / 1000f * w).coerceIn(0f, w - 1f)
            val py = (lastY / 1000f * h).coerceIn(0f, h - 1f)
            c.drawCircle(px, py, 10f, trailPaint)
            arrow.reset()
            arrow.moveTo(px, py)
            arrow.lineTo(px + 14f, py + 8f)
            arrow.lineTo(px + 8f, py + 10f)
            arrow.lineTo(px + 5f, py + 17f)
            arrow.close()
            c.drawPath(arrow, cursorFill)
            c.drawPath(arrow, cursorStroke)
        }

        // AI-only compact virtual keyboard indicator along bottom edge
        if (gameMode || lastKey.isNotEmpty()) {
            val barH = 22f
            val y0 = h - barH - 4f
            keyRect.set(4f, y0, w - 4f, h - 4f)
            c.drawRoundRect(keyRect, 6f, 6f, shadowBg)
            val label = if (gameMode) {
                "KEYS[W A S D SPACE FIRE]  CURSOR(${lastX.toInt()},${lastY.toInt()})${if (lastKey.isNotEmpty()) "  LAST:$lastKey" else ""}"
            } else {
                "CURSOR(${lastX.toInt()},${lastY.toInt()})  LAST_KEY:$lastKey"
            }
            c.drawText(label, 10f, y0 + 15f, textPaint)
        }

        return out
    }
}
