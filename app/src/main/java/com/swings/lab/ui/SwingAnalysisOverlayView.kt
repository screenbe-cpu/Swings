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
import com.swings.lab.analysis.PoseInterpolator
import com.swings.lab.analysis.TrailPhase
import com.swings.lab.detection.PoseFrame
import com.swings.lab.detection.PosePoint

class SwingAnalysisOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var analysis: ClipAnalysisResult? = null
    private var currentPosMs: Long = 0L

    private val boneGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f
        strokeCap = Paint.Cap.ROUND
        color = 0x33FFFFFF
    }

    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.2f
        strokeCap = Paint.Cap.ROUND
        color = 0xCCFFFFFF.toInt()
    }

    private val jointDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.text_primary)
    }

    private val backswingGlowPaint = makeGlowPaint(ContextCompat.getColor(context, R.color.accent_cyan))
    private val downswingGlowPaint = makeGlowPaint(ContextCompat.getColor(context, R.color.accent_red))
    private val followGlowPaint = makeGlowPaint(ContextCompat.getColor(context, R.color.accent_green))

    private val backswingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6.5f
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.accent_cyan)
    }

    private val downswingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 7.5f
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
        strokeWidth = 2.8f
        color = 0x99FFB020.toInt()
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }

    private val wristRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = ContextCompat.getColor(context, R.color.accent_amber)
    }

    private val wristDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.accent_amber)
    }

    private fun makeGlowPaint(baseColor: Int): Paint {
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 15f
            strokeCap = Paint.Cap.ROUND
            color = (baseColor and 0x00FFFFFF) or 0x38000000
        }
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

        // 2. Draw launch-monitor glow + sharp wrist trajectory trail up to currentPosMs
        val trailWindowStart = activeSwing?.videoStartMs ?: 0L
        val visibleTrail = res.trail.filter {
            it.videoTimeMs in trailWindowStart..currentPosMs && it.phase != TrailPhase.ADDRESS
        }
        for (i in 1 until visibleTrail.size) {
            val prev = visibleTrail[i - 1]
            val cur = visibleTrail[i]
            val glowPaint = when (cur.phase) {
                TrailPhase.BACKSWING -> backswingGlowPaint
                TrailPhase.DOWNSWING -> downswingGlowPaint
                TrailPhase.FOLLOW_THROUGH -> followGlowPaint
                TrailPhase.ADDRESS -> continue
            }
            val corePaint = when (cur.phase) {
                TrailPhase.BACKSWING -> backswingPaint
                TrailPhase.DOWNSWING -> downswingPaint
                TrailPhase.FOLLOW_THROUGH -> followPaint
                TrailPhase.ADDRESS -> continue
            }
            val x1 = prev.x * w
            val y1 = prev.y * h
            val x2 = cur.x * w
            val y2 = cur.y * h
            canvas.drawLine(x1, y1, x2, y2, glowPaint)
            canvas.drawLine(x1, y1, x2, y2, corePaint)
        }

        // 3. Draw smoothly interpolated skeleton at currentPosMs
        val interpolated = PoseInterpolator.interpolateAt(res.frames, currentPosMs)
        if (interpolated != null) {
            drawSkeleton(canvas, interpolated, w, h)
        }
    }

    private fun drawSkeleton(canvas: Canvas, f: PoseFrame, w: Float, h: Float) {
        fun bone(a: PosePoint?, b: PosePoint?) {
            if (a == null || b == null || a.confidence < 0.3f || b.confidence < 0.3f) return
            val ax = a.x * w
            val ay = a.y * h
            val bx = b.x * w
            val by = b.y * h
            canvas.drawLine(ax, ay, bx, by, boneGlowPaint)
            canvas.drawLine(ax, ay, bx, by, bonePaint)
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

        listOf(
            f.leftShoulder, f.rightShoulder,
            f.leftElbow, f.rightElbow,
            f.leftHip, f.rightHip,
            f.leftKnee, f.rightKnee,
            f.leftAnkle, f.rightAnkle
        ).forEach { pt ->
            if (pt != null && pt.confidence >= 0.35f) {
                canvas.drawCircle(pt.x * w, pt.y * h, 4.2f, jointDotPaint)
            }
        }

        listOf(f.leftWrist, f.rightWrist).forEach { pt ->
            if (pt != null && pt.confidence >= 0.3f) {
                val px = pt.x * w
                val py = pt.y * h
                canvas.drawCircle(px, py, 11.5f, wristRingPaint)
                canvas.drawCircle(px, py, 5f, wristDotPaint)
            }
        }
    }
}
