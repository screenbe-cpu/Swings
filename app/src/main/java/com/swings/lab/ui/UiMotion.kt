package com.swings.lab.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator

object UiMotion {

    private val decelerate = DecelerateInterpolator()
    private val springOut = OvershootInterpolator(1.3f)

    @SuppressLint("ClickableViewAccessibility")
    fun View.bindSportTouchFeedback() {
        setOnTouchListener { v, event ->
            if (!ValueAnimator.areAnimatorsEnabled()) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(0.95f)
                        .scaleY(0.95f)
                        .setDuration(90L)
                        .setInterpolator(decelerate)
                        .start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(170L)
                        .setInterpolator(springOut)
                        .start()
                }
            }
            false
        }
    }

    fun View.animatePanelVisibility(show: Boolean) {
        val density = resources.displayMetrics.density
        animate().cancel()
        if (!ValueAnimator.areAnimatorsEnabled()) {
            alpha = if (show) 1f else 0f
            translationY = 0f
            visibility = if (show) View.VISIBLE else View.GONE
            return
        }
        if (show) {
            if (visibility != View.VISIBLE) {
                alpha = 0f
                translationY = 14f * density
                visibility = View.VISIBLE
            }
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180L)
                .setInterpolator(decelerate)
                .withEndAction(null)
                .start()
        } else {
            if (visibility != View.VISIBLE) return
            animate()
                .alpha(0f)
                .translationY(10f * density)
                .setDuration(140L)
                .setInterpolator(decelerate)
                .withEndAction {
                    visibility = View.GONE
                    translationY = 0f
                }
                .start()
        }
    }

    fun View.pulseBadge() {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        animate().cancel()
        animate()
            .scaleX(1.04f)
            .scaleY(1.04f)
            .setDuration(100L)
            .setInterpolator(decelerate)
            .withEndAction {
                animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(120L)
                    .setInterpolator(decelerate)
                    .start()
            }
            .start()
    }
}
