package com.skydroid.agent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

/**
 * Non-touchable M3 Expressive virtual mouse pointer with smooth tap press-dip & click ripple.
 * WindowManager flags ALWAYS include FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE so this cursor
 * NEVER eats or blocks a single tap on the screen underneath.
 */
class SkyDroidCursorView @JvmOverloads constructor(
    context: Context,
    attrs: android.util.AttributeSet? = null
) : View(context, attrs) {

    private var rippleProgress = 1f
    private var rippleAnim: ValueAnimator? = null

    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(120, 0, 0, 0)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#4E8DF5")
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 3f
        strokeJoin = Paint.Join.ROUND
    }
    private val arrow = Path()

    fun triggerClickRipple(gameMode: Boolean) {
        fillPaint.color = Color.parseColor(if (gameMode) "#8E82FF" else "#4E8DF5")
        rippleAnim?.cancel()
        rippleProgress = 0f
        // Crisp press-dip bounce so every tap visually pops like a live cursor click!
        animate().cancel()
        pivotX = width * 0.28f
        pivotY = height * 0.28f
        scaleX = 0.80f
        scaleY = 0.80f
        animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(150L)
            .setInterpolator(OvershootInterpolator(2.0f))
            .start()

        rippleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                rippleProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val tipX = width * 0.28f
        val tipY = height * 0.28f

        if (rippleProgress < 1f) {
            val alpha = ((1f - rippleProgress) * 235).toInt().coerceIn(0, 255)
            val rad = 8f + rippleProgress * (minOf(width, height) * 0.36f)
            ripplePaint.color = Color.argb(
                alpha,
                Color.red(fillPaint.color),
                Color.green(fillPaint.color),
                Color.blue(fillPaint.color)
            )
            canvas.drawCircle(tipX, tipY, rad, ripplePaint)
        }

        // Shadow slightly offset
        val s = minOf(width, height) * 0.48f
        arrow.reset()
        arrow.moveTo(tipX + 2f, tipY + 3f)
        arrow.lineTo(tipX + 2f + s * 0.72f, tipY + 3f + s * 0.45f)
        arrow.lineTo(tipX + 2f + s * 0.40f, tipY + 3f + s * 0.52f)
        arrow.lineTo(tipX + 2f + s * 0.28f, tipY + 3f + s * 0.85f)
        arrow.close()
        canvas.drawPath(arrow, shadowPaint)

        // Crisp cobalt pointer arrow
        arrow.reset()
        arrow.moveTo(tipX, tipY)
        arrow.lineTo(tipX + s * 0.72f, tipY + s * 0.45f)
        arrow.lineTo(tipX + s * 0.40f, tipY + s * 0.52f)
        arrow.lineTo(tipX + s * 0.28f, tipY + s * 0.85f)
        arrow.close()
        canvas.drawPath(arrow, fillPaint)
        canvas.drawPath(arrow, strokePaint)
    }

    override fun onDetachedFromWindow() {
        rippleAnim?.cancel()
        animate().cancel()
        super.onDetachedFromWindow()
    }
}
