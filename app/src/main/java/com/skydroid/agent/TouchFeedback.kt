package com.skydroid.agent

import android.annotation.SuppressLint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator

/**
 * Adds instant, springy, zero-lag touch response (scale press + haptic tap) to any view.
 */
object TouchFeedback {
    private val spring = OvershootInterpolator(1.25f)

    @SuppressLint("ClickableViewAccessibility")
    fun attach(view: View, pressScale: Float = 0.95f) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    v.animate().cancel()
                    v.animate().scaleX(pressScale).scaleY(pressScale).setDuration(55L).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140L).setInterpolator(spring).start()
                }
            }
            false // never consume click/scroll events
        }
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                v.animate().cancel()
                v.scaleX = 1f
                v.scaleY = 1f
            }
        })
    }
}
