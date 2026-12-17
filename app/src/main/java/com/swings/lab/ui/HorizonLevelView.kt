package com.swings.lab.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.swings.lab.R
import com.swings.lab.detection.TiltAngles

class HorizonLevelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var displayRollDeg: Float = 0f
    private var isLevel: Boolean = true

    private val density = resources.displayMetrics.density

    private val bgPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.hud_surface)
    }

    private val bgStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = ContextCompat.getColor(context, R.color.hud_stroke)
    }

    private val refLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val tiltGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val tiltBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        strokeCap = Paint.Cap.ROUND
    }

    private val centerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun updateTilt(tilt: TiltAngles) {
        val target = tilt.rollDeg.coerceIn(-35f, 35f)
        displayRollDeg = 0.35f * target + 0.65f * displayRollDeg
        isLevel = tilt.isLevel
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w * 0.5f
        val cy = h * 0.5f
        val inset = 0.5f * density

        canvas.drawRoundRect(inset, inset, w - inset, h - inset, h * 0.5f, h * 0.5f, bgPillPaint)
        canvas.drawRoundRect(inset, inset, w - inset, h - inset, h * 0.5f, h * 0.5f, bgStrokePaint)

        val green = ContextCompat.getColor(context, R.color.accent_green)
        val amber = ContextCompat.getColor(context, R.color.accent_amber)
        val activeColor = if (isLevel) green else amber

        refLinePaint.color = if (isLevel) (green and 0x00FFFFFF) or 0x88000000.toInt() else 0x55FFFFFF.toInt()
        val wingOuter = w * 0.41f
        val wingInner = w * 0.24f
        val tickHalf = 3.0f * density
        canvas.drawLine(cx - wingOuter, cy, cx - wingInner, cy, refLinePaint)
        canvas.drawLine(cx + wingInner, cy, cx + wingOuter, cy, refLinePaint)
        canvas.drawLine(cx - wingOuter, cy - tickHalf, cx - wingOuter, cy + tickHalf, refLinePaint)
        canvas.drawLine(cx + wingOuter, cy - tickHalf, cx + wingOuter, cy + tickHalf, refLinePaint)

        tiltGlowPaint.color = (activeColor and 0x00FFFFFF) or 0x38000000
        tiltBarPaint.color = activeColor
        centerDotPaint.color = activeColor
        val barHalf = w * 0.21f
        canvas.save()
        canvas.rotate(displayRollDeg, cx, cy)
        canvas.drawLine(cx - barHalf, cy, cx + barHalf, cy, tiltGlowPaint)
        canvas.drawLine(cx - barHalf, cy, cx + barHalf, cy, tiltBarPaint)
        canvas.restore()

        canvas.drawCircle(cx, cy, 2.2f * density, centerDotPaint)
    }
}
