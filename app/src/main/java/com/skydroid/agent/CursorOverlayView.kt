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
 * Click-through virtual AI mouse cursor, click ripple, swipe trail, and keystroke badge overlay.
 */
class CursorOverlayView(context: Context) : View(context) {
    private var cursorX = -200f
    private var cursorY = -200f
    private var showCursor = false

    private var rippleX = 0f
    private var rippleY = 0f
    private var rippleProgress = 1f

    private var swipeActive = false
    private var swipeX1 = 0f
    private var swipeY1 = 0f
    private var swipeX2 = 0f
    private var swipeY2 = 0f
    private var swipeAlpha = 0f

    private var keyBadgeText = ""
    private var keyBadgeAlpha = 0f

    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6AD8FF")
        style = Paint.Style.FILL
    }
    private val cursorStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#002736")
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeJoin = Paint.Join.ROUND
    }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#76F5B7")
        style = Paint.Style.STROKE
        strokeWidth = 7f
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#76F5B7")
        style = Paint.Style.STROKE
        strokeWidth = 10f
        strokeCap = Paint.Cap.ROUND
    }
    private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(238, 20, 27, 38)
        style = Paint.Style.FILL
    }
    private val badgeBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6AD8FF")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EEF3FC")
        textSize = 38f
        isFakeBoldText = true
    }

    private val arrowPath = Path()
    private val badgeRect = RectF()
    private var moveAnim: ValueAnimator? = null
    private var rippleAnim: ValueAnimator? = null
    private var keyAnim: ValueAnimator? = null

    fun animateTap(targetX: Float, targetY: Float) {
        post {
            showCursor = true
            val startX = if (cursorX < 0) targetX else cursorX
            val startY = if (cursorY < 0) targetY else cursorY
            moveAnim?.cancel()
            moveAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 170L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    cursorX = startX + (targetX - startX) * t
                    cursorY = startY + (targetY - startY) * t
                    invalidate()
                }
                start()
            }
            rippleX = targetX
            rippleY = targetY
            rippleAnim?.cancel()
            rippleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 460L
                addUpdateListener {
                    rippleProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    fun animateSwipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        post {
            showCursor = true
            swipeActive = true
            swipeX1 = x1; swipeY1 = y1
            swipeX2 = x2; swipeY2 = y2
            swipeAlpha = 1f
            cursorX = x1; cursorY = y1
            moveAnim?.cancel()
            moveAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 320L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    cursorX = x1 + (x2 - x1) * t
                    cursorY = y1 + (y2 - y1) * t
                    swipeAlpha = 1f - t * 0.65f
                    invalidate()
                }
                start()
            }
            postDelayed({
                swipeActive = false
                invalidate()
            }, 600L)
        }
    }

    fun flashKeyboardBadge(text: String) {
        post {
            keyBadgeText = "⌨ $text".take(36)
            keyAnim?.cancel()
            keyAnim = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 950L
                addUpdateListener {
                    keyBadgeAlpha = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    fun hideCursor() {
        post {
            showCursor = false
            swipeActive = false
            rippleProgress = 1f
            keyBadgeAlpha = 0f
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (swipeActive) {
            trailPaint.alpha = (swipeAlpha * 210).toInt().coerceIn(0, 255)
            canvas.drawLine(swipeX1, swipeY1, swipeX2, swipeY2, trailPaint)
        }

        if (rippleProgress < 1f) {
            val r = 18f + rippleProgress * 64f
            ripplePaint.alpha = ((1f - rippleProgress) * 230).toInt().coerceIn(0, 255)
            canvas.drawCircle(rippleX, rippleY, r, ripplePaint)
        }

        if (showCursor) {
            arrowPath.reset()
            arrowPath.moveTo(cursorX, cursorY)
            arrowPath.lineTo(cursorX + 44f, cursorY + 26f)
            arrowPath.lineTo(cursorX + 24f, cursorY + 32f)
            arrowPath.lineTo(cursorX + 16f, cursorY + 52f)
            arrowPath.close()
            canvas.drawPath(arrowPath, cursorPaint)
            canvas.drawPath(arrowPath, cursorStroke)

            // Small "AI" tag near cursor tip
            val tagX = (cursorX + 34f).coerceAtMost(width - 76f)
            val tagY = (cursorY + 38f).coerceAtMost(height - 34f)
            badgeRect.set(tagX, tagY, tagX + 60f, tagY + 32f)
            badgeBg.alpha = 230
            badgeBorder.alpha = 230
            canvas.drawRoundRect(badgeRect, 10f, 10f, badgeBg)
            canvas.drawRoundRect(badgeRect, 10f, 10f, badgeBorder)
            badgeText.textSize = 22f
            badgeText.alpha = 255
            canvas.drawText("AI", tagX + 17f, tagY + 24f, badgeText)
        }

        if (keyBadgeAlpha > 0.02f && keyBadgeText.isNotEmpty()) {
            badgeText.textSize = 36f
            val tw = badgeText.measureText(keyBadgeText)
            val pad = 28f
            val left = (width - tw) / 2f - pad
            val top = height * 0.72f
            badgeRect.set(left, top, left + tw + pad * 2f, top + 74f)
            badgeBg.alpha = (keyBadgeAlpha * 235).toInt()
            badgeBorder.alpha = (keyBadgeAlpha * 235).toInt()
            badgeText.alpha = (keyBadgeAlpha * 255).toInt()
            canvas.drawRoundRect(badgeRect, 20f, 20f, badgeBg)
            canvas.drawRoundRect(badgeRect, 20f, 20f, badgeBorder)
            canvas.drawText(keyBadgeText, left + pad, top + 49f, badgeText)
        }
    }
}
