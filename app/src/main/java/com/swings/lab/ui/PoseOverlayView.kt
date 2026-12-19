package com.swings.lab.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.swings.lab.R
import com.swings.lab.analysis.LivePoseStabilizer
import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint
import com.swings.lab.detection.PoseSwingState

class PoseOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val stabilizer = LivePoseStabilizer()
    private var poseFrame: PoseFrame? = null
    private var swingState: PoseSwingState = PoseSwingState.NO_PERSON

    private val boneShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6.5f
        strokeCap = Paint.Cap.ROUND
        color = 0x66000000
    }

    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.4f
        strokeCap = Paint.Cap.ROUND
    }

    private val jointShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x77000000
    }

    private val jointFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFF4F7FB.toInt()
    }

    private val jointRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f
    }

    private val wristRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
        color = ContextCompat.getColor(context, R.color.accent_amber)
    }

    private val wristCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.accent_amber)
    }

    fun updatePose(frame: PoseFrame?, state: PoseSwingState) {
        this.poseFrame = stabilizer.stabilize(frame)
        this.swingState = state
        invalidate()
    }

    fun clear() {
        stabilizer.reset()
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
        jointRingPaint.color = stateColor

        fun drawBone(a: PosePoint?, b: PosePoint?) {
            if (a == null || b == null || a.confidence < 0.3f || b.confidence < 0.3f) return
            val ax = a.x * w
            val ay = a.y * h
            val bx = b.x * w
            val by = b.y * h
            canvas.drawLine(ax, ay, bx, by, boneShadowPaint)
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

        // Precision biomechanical joint pins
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
                canvas.drawCircle(px, py, 5.2f, jointShadowPaint)
                canvas.drawCircle(px, py, 3.5f, jointFillPaint)
                canvas.drawCircle(px, py, 4.6f, jointRingPaint)
            }
        }

        // Refined dual-ring target highlight on wrists (grip center)
        listOf(f.leftWrist, f.rightWrist).forEach { pt ->
            if (pt != null && pt.confidence >= 0.3f) {
                val px = pt.x * w
                val py = pt.y * h
                canvas.drawCircle(px, py, 8.5f, wristRingPaint)
                canvas.drawCircle(px, py, 4.2f, wristCorePaint)
            }
        }
    }
}
