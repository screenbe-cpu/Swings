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

    private val boneGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 14f
        strokeCap = Paint.Cap.ROUND
    }

    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5.5f
        strokeCap = Paint.Cap.ROUND
    }

    private val jointFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.text_primary)
    }

    private val jointRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    private val wristRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        color = ContextCompat.getColor(context, R.color.accent_amber)
    }

    private val wristCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
        boneGlowPaint.color = (stateColor and 0x00FFFFFF) or 0x38000000
        bonePaint.color = stateColor
        jointRingPaint.color = stateColor

        fun drawBone(a: PosePoint?, b: PosePoint?) {
            if (a == null || b == null || a.confidence < 0.3f || b.confidence < 0.3f) return
            val ax = a.x * w
            val ay = a.y * h
            val bx = b.x * w
            val by = b.y * h
            canvas.drawLine(ax, ay, bx, by, boneGlowPaint)
            canvas.drawLine(ax, ay, bx, by, bonePaint)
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

        // Crisp athletic joint nodes
        listOf(
            f.leftShoulder, f.rightShoulder,
            f.leftElbow, f.rightElbow,
            f.leftHip, f.rightHip,
            f.leftKnee, f.rightKnee,
            f.leftAnkle, f.rightAnkle
        ).forEach { pt ->
            if (pt != null && pt.confidence >= 0.35f) {
                val px = pt.x * w
                val py = pt.y * h
                canvas.drawCircle(px, py, 4.5f, jointFillPaint)
                canvas.drawCircle(px, py, 6f, jointRingPaint)
            }
        }

        // Dual-ring target highlight on wrists (grip center)
        listOf(f.leftWrist, f.rightWrist).forEach { pt ->
            if (pt != null && pt.confidence >= 0.3f) {
                val px = pt.x * w
                val py = pt.y * h
                canvas.drawCircle(px, py, 13f, wristRingPaint)
                canvas.drawCircle(px, py, 5.5f, wristCorePaint)
            }
        }
    }
}
