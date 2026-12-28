package com.skydroid.agent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * Click-through Material 3 Expressive overlay:
 * - Virtual AI mouse cursor with halo, ripple, and hold ring
 * - Dual multi-touch rings (L/R) for simultaneous game controls
 * - Swipe/aim trail line
 * - Live compact Virtual Keyboard / WASD strip lighting up every AI keypress
 */
class CursorOverlayView(context: Context) : View(context) {
    private var cursorX = -200f
    private var cursorY = -200f
    private var showCursor = false
    private var gameMode = false

    private var rippleX = 0f
    private var rippleY = 0f
    private var rippleProgress = 1f

    private var dualActive = false
    private var dualX1 = 0f
    private var dualY1 = 0f
    private var dualX2 = 0f
    private var dualY2 = 0f
    private var dualAlpha = 0f

    private var swipeActive = false
    private var swipeX1 = 0f
    private var swipeY1 = 0f
    private var swipeX2 = 0f
    private var swipeY2 = 0f
    private var swipeAlpha = 0f

    private var activeKeyLabel = ""
    private var activeKeyHighlight = ""
    private var keyAlpha = 0f
    private var showHudStrip = true

    private val primaryColor = Color.parseColor("#78DCFF")
    private val mintColor = Color.parseColor("#6DF7B5")
    private val violetColor = Color.parseColor("#CDBBFF")
    private val surfaceBg = Color.argb(232, 16, 21, 34)
    private val surfaceKey = Color.argb(215, 30, 39, 59)

    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val cursorStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#090C14")
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeJoin = Paint.Join.ROUND
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F1F5FF")
        isFakeBoldText = true
    }

    private val arrowPath = Path()
    private val rect = RectF()
    private var moveAnim: ValueAnimator? = null
    private var rippleAnim: ValueAnimator? = null
    private var keyAnim: ValueAnimator? = null

    fun configure(isGameMode: Boolean, showVirtualHud: Boolean) {
        post {
            gameMode = isGameMode
            showHudStrip = showVirtualHud
            invalidate()
        }
    }

    fun animateTap(targetX: Float, targetY: Float, holdMs: Long = 320L) {
        post {
            showCursor = true
            val sx = if (cursorX < 0) targetX else cursorX
            val sy = if (cursorY < 0) targetY else cursorY
            moveAnim?.cancel()
            moveAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (gameMode) 95L else 155L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    cursorX = sx + (targetX - sx) * t
                    cursorY = sy + (targetY - sy) * t
                    invalidate()
                }
                start()
            }
            rippleX = targetX
            rippleY = targetY
            rippleAnim?.cancel()
            rippleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = holdMs.coerceIn(260L, 900L)
                addUpdateListener {
                    rippleProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    fun animateSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 280L) {
        post {
            showCursor = true
            swipeActive = true
            swipeX1 = x1; swipeY1 = y1
            swipeX2 = x2; swipeY2 = y2
            swipeAlpha = 1f
            cursorX = x1; cursorY = y1
            moveAnim?.cancel()
            moveAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs.coerceIn(120L, 650L)
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    cursorX = x1 + (x2 - x1) * t
                    cursorY = y1 + (y2 - y1) * t
                    swipeAlpha = 1f - t * 0.6f
                    invalidate()
                }
                start()
            }
            postDelayed({
                swipeActive = false
                invalidate()
            }, durationMs.coerceIn(180L, 650L) + 260L)
        }
    }

    fun animateDualTouch(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 450L) {
        post {
            dualActive = true
            dualX1 = x1; dualY1 = y1
            dualX2 = x2; dualY2 = y2
            dualAlpha = 1f
            invalidate()
            postDelayed({
                dualActive = false
                invalidate()
            }, durationMs.coerceIn(220L, 2000L) + 180L)
        }
    }

    fun flashKey(key: String, displayLabel: String = key) {
        post {
            activeKeyHighlight = key.uppercase().trim()
            activeKeyLabel = displayLabel.take(28)
            keyAnim?.cancel()
            keyAnim = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = if (gameMode) 750L else 950L
                addUpdateListener {
                    keyAlpha = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    fun hideAll() {
        post {
            showCursor = false
            swipeActive = false
            dualActive = false
            rippleProgress = 1f
            keyAlpha = 0f
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val accent = if (gameMode) violetColor else primaryColor

        // Swipe / aim trail
        if (swipeActive) {
            trailPaint.color = if (gameMode) violetColor else mintColor
            trailPaint.alpha = (swipeAlpha * 220).toInt().coerceIn(0, 255)
            canvas.drawLine(swipeX1, swipeY1, swipeX2, swipeY2, trailPaint)
        }

        // Dual multi-touch rings (L + R simultaneous thumbs)
        if (dualActive) {
            drawTouchRing(canvas, dualX1, dualY1, primaryColor, "L")
            drawTouchRing(canvas, dualX2, dualY2, mintColor, "R")
        }

        // Click / hold ripple
        if (rippleProgress < 1f) {
            val r = 20f + rippleProgress * 66f
            ripplePaint.color = if (gameMode) violetColor else mintColor
            ripplePaint.alpha = ((1f - rippleProgress) * 235).toInt().coerceIn(0, 255)
            canvas.drawCircle(rippleX, rippleY, r, ripplePaint)
        }

        // Virtual AI mouse cursor
        if (showCursor) {
            haloPaint.color = accent
            haloPaint.alpha = 52
            canvas.drawCircle(cursorX + 10f, cursorY + 12f, 34f, haloPaint)

            cursorPaint.color = accent
            arrowPath.reset()
            arrowPath.moveTo(cursorX, cursorY)
            arrowPath.lineTo(cursorX + 44f, cursorY + 25f)
            arrowPath.lineTo(cursorX + 24f, cursorY + 32f)
            arrowPath.lineTo(cursorX + 16f, cursorY + 52f)
            arrowPath.close()
            canvas.drawPath(arrowPath, cursorPaint)
            canvas.drawPath(arrowPath, cursorStroke)

            val label = if (gameMode) "GAME" else "AI"
            val w = if (gameMode) 82f else 56f
            val tx = (cursorX + 34f).coerceAtMost(width - w - 12f)
            val ty = (cursorY + 38f).coerceAtMost(height - 44f)
            rect.set(tx, ty, tx + w, ty + 32f)
            fillPaint.color = surfaceBg
            strokePaint.color = accent
            canvas.drawRoundRect(rect, 16f, 16f, fillPaint)
            canvas.drawRoundRect(rect, 16f, 16f, strokePaint)
            textPaint.color = accent
            textPaint.textSize = 19f
            textPaint.alpha = 255
            canvas.drawText(label, tx + (if (gameMode) 14f else 17f), ty + 23f, textPaint)
        }

        // Live Game Virtual Keyboard WASD/SPC strip at bottom when Game Mode + HUD enabled
        if (showHudStrip && gameMode) {
            drawGameKeyStrip(canvas)
        }

        // Keystroke / typed text pill toast
        if (keyAlpha > 0.04f && activeKeyLabel.isNotEmpty() && !(showHudStrip && gameMode)) {
            textPaint.textSize = 32f
            textPaint.color = Color.parseColor("#F1F5FF")
            val msg = "⌨  $activeKeyLabel"
            val tw = textPaint.measureText(msg)
            val pad = 28f
            val left = (width - tw) / 2f - pad
            val top = height * 0.78f
            rect.set(left, top, left + tw + pad * 2f, top + 68f)
            fillPaint.color = Color.argb((keyAlpha * 235).toInt(), 20, 27, 38)
            strokePaint.color = Color.argb((keyAlpha * 235).toInt(), 120, 220, 255)
            textPaint.alpha = (keyAlpha * 255).toInt()
            canvas.drawRoundRect(rect, 34f, 34f, fillPaint)
            canvas.drawRoundRect(rect, 34f, 34f, strokePaint)
            canvas.drawText(msg, left + pad, top + 45f, textPaint)
        }
    }

    private fun drawTouchRing(canvas: Canvas, x: Float, y: Float, color: Int, tag: String) {
        haloPaint.color = color
        haloPaint.alpha = 80
        canvas.drawCircle(x, y, 52f, haloPaint)
        ripplePaint.color = color
        ripplePaint.alpha = 240
        canvas.drawCircle(x, y, 52f, ripplePaint)
        textPaint.color = color
        textPaint.textSize = 26f
        textPaint.alpha = 255
        canvas.drawText(tag, x - 9f, y + 9f, textPaint)
    }

    private fun drawGameKeyStrip(canvas: Canvas) {
        val keys = listOf("W", "A", "S", "D", "SPACE", "FIRE")
        val stripW = (width * 0.86f).coerceAtMost(760f)
        val startX = (width - stripW) / 2f
        val top = height - 126f
        val gap = 10f
        val keyH = 54f
        val totalGap = gap * (keys.size - 1)
        val keyW = (stripW - totalGap) / keys.size

        rect.set(startX - 12f, top - 12f, startX + stripW + 12f, top + keyH + 12f)
        fillPaint.color = surfaceBg
        strokePaint.color = Color.argb(140, 205, 187, 255)
        canvas.drawRoundRect(rect, 32f, 32f, fillPaint)
        canvas.drawRoundRect(rect, 32f, 32f, strokePaint)

        var x = startX
        for (k in keys) {
            val lit = keyAlpha > 0.08f && (
                activeKeyHighlight == k ||
                    (k == "W" && activeKeyHighlight == "UP") ||
                    (k == "S" && activeKeyHighlight == "DOWN") ||
                    (k == "A" && activeKeyHighlight == "LEFT") ||
                    (k == "D" && activeKeyHighlight == "RIGHT")
                )
            rect.set(x, top, x + keyW, top + keyH)
            fillPaint.color = if (lit) violetColor else surfaceKey
            canvas.drawRoundRect(rect, 18f, 18f, fillPaint)
            textPaint.color = if (lit) Color.parseColor("#26145B") else Color.parseColor("#D6E0F5")
            textPaint.textSize = if (k.length > 2) 19f else 22f
            textPaint.alpha = 255
            val tw = textPaint.measureText(k)
            canvas.drawText(k, x + (keyW - tw) / 2f, top + keyH / 2f + 8f, textPaint)
            x += keyW + gap
        }
    }
}
