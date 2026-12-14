package com.swings.lab.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.swings.lab.R
import com.swings.lab.analysis.ClipAnalysisResult
import com.swings.lab.analysis.TrailPhase
import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint
import kotlin.math.abs

class SwingAnalysisOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var analysis: ClipAnalysisResult? = null
    private var currentPosMs: Long = 0L

    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
        color = 0xAAFFFFFF.toInt()
    }

    private val backswingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.accent_cyan)
    }

    private val downswingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8.5f
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.accent_red)
    }

    private val followPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.accent_green)
    }

    private val planePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = 0x99F59E0B.toInt()
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }

    private val wristDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.accent_amber)
    }

    fun setAnalysis(result: ClipAnalysisResult?) {
        this.analysis = result
        invalidate()
    }

    fun setCurrentPositionMs(posMs: Long) {
        if (this.currentPosMs == posMs && analysis == null) return
        this.currentPosMs = posMs
        if (analysis != null) {
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val res = analysis ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. Draw swing-plane reference line (address -> top of active swing)
        val activeSwing = res.swings.lastOrNull { currentPosMs >= it.videoStartMs } ?: res.swings.firstOrNull()
        if (activeSwing != null) {
            val addrPt = res.trail.firstOrNull { it.videoTimeMs >= activeSwing.videoStartMs }
            val topPt = res.trail.minByOrNull {
                if (it.videoTimeMs in activeSwing.videoStartMs..activeSwing.videoImpactMs) it.y else Float.MAX_VALUE
            }
            if (addrPt != null && topPt != null && topPt.y < 1f) {
                canvas.drawLine(addrPt.x * w, addrPt.y * h, topPt.x * w, topPt.y * h, planePaint)
            }
        }

        // 2. Draw wrist trajectory trail up to currentPosMs
        val trailWindowStart = activeSwing?.videoStartMs ?: 0L
        val visibleTrail = res.trail.filter {
            it.videoTimeMs in trailWindowStart..currentPosMs && it.phase != TrailPhase.ADDRESS
        }
        for (i in 1 until visibleTrail.size) {
            val prev = visibleTrail[i - 1]
            val cur = visibleTrail[i]
            val paint = when (cur.phase) {
                TrailPhase.BACKSWING -> backswingPaint
                TrailPhase.DOWNSWING -> downswingPaint
                TrailPhase.FOLLOW_THROUGH -> followPaint
                TrailPhase.ADDRESS -> continue
            }
            canvas.drawLine(prev.x * w, prev.y * h, cur.x * w, cur.y * h, paint)
        }

        // 3. Draw nearest skeleton frame within +-220ms
        val nearest = res.frames.minByOrNull { abs(it.videoTimeMs - currentPosMs) }
        if (nearest != null && abs(nearest.videoTimeMs - currentPosMs) <= 220L) {
            drawSkeleton(canvas, nearest.frame, w, h)
        }
    }

    private fun drawSkeleton(canvas: Canvas, f: PoseFrame, w: Float, h: Float) {
        fun bone(a: PosePoint?, b: PosePoint?) {
            if (a == null || b == null || a.confidence < 0.3f || b.confidence < 0.3f) return
            canvas.drawLine(a.x * w, a.y * h, b.x * w, b.y * h, bonePaint)
        }
        bone(f.leftShoulder, f.rightShoulder)
        bone(f.leftHip, f.rightHip)
        bone(f.leftShoulder, f.leftHip)
        bone(f.rightShoulder, f.rightHip)
        bone(f.leftShoulder, f.leftElbow)
        bone(f.leftElbow, f.leftWrist)
        bone(f.rightShoulder, f.rightElbow)
        bone(f.rightElbow, f.rightWrist)
        bone(f.leftHip, f.leftKnee)
        bone(f.leftKnee, f.leftAnkle)
        bone(f.rightHip, f.rightKnee)
        bone(f.rightKnee, f.rightAnkle)

        listOf(f.leftWrist, f.rightWrist).forEach { pt ->
            if (pt != null && pt.confidence >= 0.3f) {
                canvas.drawCircle(pt.x * w, pt.y * h, 9f, wristDotPaint)
            }
        }
    }
}
