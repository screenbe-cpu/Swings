package com.swings.lab.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.swings.lab.R
import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint
import com.swings.lab.detection.PoseSwingState

class PoseOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var poseFrame: PoseFrame? = null
    private var swingState: PoseSwingState = PoseSwingState.NO_PERSON

    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
    }

    private val jointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val wristPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.accent_amber)
    }

    fun updatePose(frame: PoseFrame?, state: PoseSwingState) {
        this.poseFrame = frame
        this.swingState = state
        invalidate()
    }

    fun clear() {
        this.poseFrame = null
        this.swingState = PoseSwingState.NO_PERSON
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val f = poseFrame ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val stateColor = when (swingState) {
            PoseSwingState.ADDRESS_READY -> ContextCompat.getColor(context, R.color.accent_green)
            PoseSwingState.BACKSWING -> ContextCompat.getColor(context, R.color.accent_amber)
            PoseSwingState.DOWNSWING -> ContextCompat.getColor(context, R.color.accent_red)
            PoseSwingState.COOLDOWN -> ContextCompat.getColor(context, R.color.accent_cyan)
            else -> ContextCompat.getColor(context, R.color.text_secondary)
        }
        bonePaint.color = stateColor
        jointPaint.color = stateColor

        fun drawBone(a: PosePoint?, b: PosePoint?) {
            if (a == null || b == null || a.confidence < 0.3f || b.confidence < 0.3f) return
            canvas.drawLine(a.x * w, a.y * h, b.x * w, b.y * h, bonePaint)
        }

        // Torso
        drawBone(f.leftShoulder, f.rightShoulder)
        drawBone(f.leftHip, f.rightHip)
        drawBone(f.leftShoulder, f.leftHip)
        drawBone(f.rightShoulder, f.rightHip)

        // Arms
        drawBone(f.leftShoulder, f.leftElbow)
        drawBone(f.leftElbow, f.leftWrist)
        drawBone(f.rightShoulder, f.rightElbow)
        drawBone(f.rightElbow, f.rightWrist)

        // Legs
        drawBone(f.leftHip, f.leftKnee)
        drawBone(f.leftKnee, f.leftAnkle)
        drawBone(f.rightHip, f.rightKnee)
        drawBone(f.rightKnee, f.rightAnkle)

        // Highlight wrists (grip center)
        listOf(f.leftWrist, f.rightWrist).forEach { pt ->
            if (pt != null && pt.confidence >= 0.3f) {
                canvas.drawCircle(pt.x * w, pt.y * h, 12f, wristPaint)
            }
        }
    }
}
