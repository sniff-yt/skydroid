package com.skydroid.agent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class BuddyMood {
    IDLE,
    THINKING,
    ACTING,
    GAME,
    HAPPY,
    SLEEPY,
    ERROR
}

/**
 * Cute Material 3 Expressive circular AI Buddy with live animated expressions.
 * Uses SkyDroid's signature matte obsidian + cobalt/indigo palette — zero rainbow slop!
 */
class SkyDroidBuddyView @JvmOverloads constructor(
    context: Context,
    attrs: android.util.AttributeSet? = null
) : View(context, attrs) {

    var mood: BuddyMood = BuddyMood.IDLE
        set(value) {
            if (field != value) {
                field = value
                pulse = 1f
                invalidate()
            }
        }

    private var phase = 0f
    private var pulse = 0f
    private var blink = 0f

    private val animator = ValueAnimator.ofFloat(0f, (2.0 * PI).toFloat()).apply {
        duration = 2800L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            if (pulse > 0f) pulse = (pulse - 0.05f).coerceAtLeast(0f)
            // Natural periodic blink (~every 2.8s)
            blink = if (phase > 5.75f && phase < 6.1f) {
                sin(((phase - 5.75f) / 0.35f) * PI).toFloat()
            } else 0f
            invalidate()
        }
    }

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(120, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(95, 255, 255, 255)
    }
    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val eyeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val blushPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(135, 255, 145, 175)
    }
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(85, 255, 255, 255)
    }
    private val visorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(75, 10, 12, 20)
    }
    private val scallopPath = Path()
    private val arcRect = RectF()
    private val mouthPath = Path()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == View.VISIBLE && !animator.isRunning) animator.start()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == View.VISIBLE && isAttachedToWindow) {
            if (animator.isPaused) animator.resume()
            else if (!animator.isRunning) animator.start()
        } else if (animator.isRunning) {
            animator.pause()
        }
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    private fun bodyColor(): Int = when (mood) {
        BuddyMood.IDLE -> Color.parseColor("#2E72EE")
        BuddyMood.THINKING -> Color.parseColor("#225DCC")
        BuddyMood.ACTING -> Color.parseColor("#34C77B")
        BuddyMood.GAME -> Color.parseColor("#8E82FF")
        BuddyMood.HAPPY -> Color.parseColor("#34C77B")
        BuddyMood.SLEEPY -> Color.parseColor("#2C3340")
        BuddyMood.ERROR -> Color.parseColor("#FF6B6B")
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val minDim = minOf(width, height).toFloat()
        val bob = sin(phase * 2f) * (minDim * 0.022f)
        val baseR = minDim * (0.37f + pulse * 0.045f)

        // Ground shadow
        canvas.drawCircle(cx, cy + minDim * 0.06f, baseR * 0.96f, shadowPaint)

        // Soft M3 Expressive scalloped/squishy circular silhouette (8 gentle lobes)
        scallopPath.reset()
        val lobes = 8
        val steps = 48
        val amp = when (mood) {
            BuddyMood.GAME, BuddyMood.ACTING -> baseR * 0.06f
            BuddyMood.HAPPY -> baseR * 0.055f
            BuddyMood.THINKING -> baseR * 0.045f
            else -> baseR * 0.03f
        }
        val spin = if (mood == BuddyMood.THINKING) phase else phase * 0.2f
        for (i in 0..steps) {
            val a = (i.toDouble() / steps) * 2.0 * PI
            val r = baseR + (cos(a * lobes + spin) * amp).toFloat()
            val px = cx + (cos(a) * r).toFloat()
            val py = cy + bob + (sin(a) * r).toFloat()
            if (i == 0) scallopPath.moveTo(px, py) else scallopPath.lineTo(px, py)
        }
        scallopPath.close()

        // Outer thinking/acting orbiting M3 arc
        if (mood == BuddyMood.THINKING || mood == BuddyMood.GAME || mood == BuddyMood.ACTING) {
            auraPaint.strokeWidth = minDim * 0.055f
            auraPaint.color = Color.argb(180, 255, 255, 255)
            val ar = baseR + minDim * 0.08f
            arcRect.set(cx - ar, cy + bob - ar, cx + ar, cy + bob + ar)
            val startDeg = Math.toDegrees(phase.toDouble() * 2.2).toFloat() % 360f
            val sweep = if (mood == BuddyMood.THINKING) 105f else 65f
            canvas.drawArc(arcRect, startDeg, sweep, false, auraPaint)
        }

        bodyPaint.color = bodyColor()
        canvas.drawPath(scallopPath, bodyPaint)
        rimPaint.strokeWidth = minDim * 0.025f
        canvas.drawPath(scallopPath, rimPaint)

        // Subtle glossy top highlight
        canvas.drawOval(
            cx - baseR * 0.42f, cy + bob - baseR * 0.72f,
            cx + baseR * 0.22f, cy + bob - baseR * 0.44f,
            shinePaint
        )

        // Eyes & Mouth coordinates
        val eyeOffX = baseR * 0.32f
        val eyeY = cy + bob - baseR * 0.04f
        val eyeR = baseR * 0.145f
        eyeStrokePaint.strokeWidth = minDim * 0.05f

        when (mood) {
            BuddyMood.IDLE -> {
                val eyeScaleY = (1f - blink * 0.85f).coerceAtLeast(0.15f)
                canvas.drawOval(cx - eyeOffX - eyeR, eyeY - eyeR * eyeScaleY, cx - eyeOffX + eyeR, eyeY + eyeR * eyeScaleY, facePaint)
                canvas.drawOval(cx + eyeOffX - eyeR, eyeY - eyeR * eyeScaleY, cx + eyeOffX + eyeR, eyeY + eyeR * eyeScaleY, facePaint)
                // Little cute smile
                mouthPath.reset()
                mouthPath.moveTo(cx - baseR * 0.18f, cy + bob + baseR * 0.26f)
                mouthPath.quadTo(cx, cy + bob + baseR * 0.42f, cx + baseR * 0.18f, cy + bob + baseR * 0.26f)
                canvas.drawPath(mouthPath, eyeStrokePaint)
            }

            BuddyMood.THINKING -> {
                val lookX = sin(phase * 1.8f) * baseR * 0.1f
                val lookY = -baseR * 0.12f
                canvas.drawCircle(cx - eyeOffX + lookX, eyeY + lookY, eyeR * 0.92f, facePaint)
                canvas.drawCircle(cx + eyeOffX + lookX, eyeY + lookY, eyeR * 0.92f, facePaint)
                // Cute tiny "o" thinking mouth
                canvas.drawCircle(cx + lookX * 0.5f, cy + bob + baseR * 0.3f, baseR * 0.075f, facePaint)
            }

            BuddyMood.ACTING -> {
                // Determined sparkle eyes + cheerful grin
                canvas.drawOval(cx - eyeOffX - eyeR * 1.05f, eyeY - eyeR * 0.8f, cx - eyeOffX + eyeR * 1.05f, eyeY + eyeR * 0.8f, facePaint)
                canvas.drawOval(cx + eyeOffX - eyeR * 1.05f, eyeY - eyeR * 0.8f, cx + eyeOffX + eyeR * 1.05f, eyeY + eyeR * 0.8f, facePaint)
                mouthPath.reset()
                mouthPath.moveTo(cx - baseR * 0.22f, cy + bob + baseR * 0.25f)
                mouthPath.quadTo(cx, cy + bob + baseR * 0.46f, cx + baseR * 0.22f, cy + bob + baseR * 0.25f)
                canvas.drawPath(mouthPath, eyeStrokePaint)
            }

            BuddyMood.GAME -> {
                // Gamer visor band + glowing focused eyes
                arcRect.set(cx - baseR * 0.66f, eyeY - baseR * 0.22f, cx + baseR * 0.66f, eyeY + baseR * 0.22f)
                canvas.drawRoundRect(arcRect, baseR * 0.2f, baseR * 0.2f, visorPaint)
                arcRect.set(cx - eyeOffX - eyeR * 1.1f, eyeY - eyeR * 0.65f, cx - eyeOffX + eyeR * 1.1f, eyeY + eyeR * 0.65f)
                canvas.drawRoundRect(arcRect, eyeR * 0.5f, eyeR * 0.5f, facePaint)
                arcRect.set(cx + eyeOffX - eyeR * 1.1f, eyeY - eyeR * 0.65f, cx + eyeOffX + eyeR * 1.1f, eyeY + eyeR * 0.65f)
                canvas.drawRoundRect(arcRect, eyeR * 0.5f, eyeR * 0.5f, facePaint)
                // Determined smirk
                mouthPath.reset()
                mouthPath.moveTo(cx - baseR * 0.16f, cy + bob + baseR * 0.36f)
                mouthPath.quadTo(cx + baseR * 0.04f, cy + bob + baseR * 0.44f, cx + baseR * 0.22f, cy + bob + baseR * 0.28f)
                canvas.drawPath(mouthPath, eyeStrokePaint)
            }

            BuddyMood.HAPPY -> {
                // Cute blush cheeks + ^_^ arched eyes
                canvas.drawOval(cx - baseR * 0.62f, eyeY + baseR * 0.16f, cx - baseR * 0.32f, eyeY + baseR * 0.34f, blushPaint)
                canvas.drawOval(cx + baseR * 0.32f, eyeY + baseR * 0.16f, cx + baseR * 0.62f, eyeY + baseR * 0.34f, blushPaint)
                mouthPath.reset()
                mouthPath.moveTo(cx - eyeOffX - eyeR, eyeY + eyeR * 0.3f)
                mouthPath.quadTo(cx - eyeOffX, eyeY - eyeR * 1.0f, cx - eyeOffX + eyeR, eyeY + eyeR * 0.3f)
                canvas.drawPath(mouthPath, eyeStrokePaint)
                mouthPath.reset()
                mouthPath.moveTo(cx + eyeOffX - eyeR, eyeY + eyeR * 0.3f)
                mouthPath.quadTo(cx + eyeOffX, eyeY - eyeR * 1.0f, cx + eyeOffX + eyeR, eyeY + eyeR * 0.3f)
                canvas.drawPath(mouthPath, eyeStrokePaint)
                mouthPath.reset()
                mouthPath.moveTo(cx - baseR * 0.22f, cy + bob + baseR * 0.26f)
                mouthPath.quadTo(cx, cy + bob + baseR * 0.48f, cx + baseR * 0.22f, cy + bob + baseR * 0.26f)
                canvas.drawPath(mouthPath, eyeStrokePaint)
            }

            BuddyMood.SLEEPY -> {
                canvas.drawLine(cx - eyeOffX - eyeR, eyeY, cx - eyeOffX + eyeR, eyeY, eyeStrokePaint)
                canvas.drawLine(cx + eyeOffX - eyeR, eyeY, cx + eyeOffX + eyeR, eyeY, eyeStrokePaint)
                canvas.drawLine(cx - baseR * 0.1f, cy + bob + baseR * 0.3f, cx + baseR * 0.1f, cy + bob + baseR * 0.3f, eyeStrokePaint)
            }

            BuddyMood.ERROR -> {
                // Worried > < eyes + wavy mouth
                mouthPath.reset()
                mouthPath.moveTo(cx - eyeOffX - eyeR * 0.8f, eyeY - eyeR * 0.7f)
                mouthPath.lineTo(cx - eyeOffX + eyeR * 0.7f, eyeY)
                mouthPath.lineTo(cx - eyeOffX - eyeR * 0.8f, eyeY + eyeR * 0.7f)
                canvas.drawPath(mouthPath, eyeStrokePaint)
                mouthPath.reset()
                mouthPath.moveTo(cx + eyeOffX + eyeR * 0.8f, eyeY - eyeR * 0.7f)
                mouthPath.lineTo(cx + eyeOffX - eyeR * 0.7f, eyeY)
                mouthPath.lineTo(cx + eyeOffX + eyeR * 0.8f, eyeY + eyeR * 0.7f)
                canvas.drawPath(mouthPath, eyeStrokePaint)
                mouthPath.reset()
                mouthPath.moveTo(cx - baseR * 0.2f, cy + bob + baseR * 0.36f)
                mouthPath.quadTo(cx, cy + bob + baseR * 0.20f, cx + baseR * 0.2f, cy + bob + baseR * 0.36f)
                canvas.drawPath(mouthPath, eyeStrokePaint)
            }
        }
    }
}
