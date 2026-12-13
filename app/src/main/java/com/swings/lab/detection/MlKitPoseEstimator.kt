package com.swings.lab.detection

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseDetector
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class MlKitPoseEstimator {

    private val detector: PoseDetector = PoseDetection.getClient(
        PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
            .build()
    )

    suspend fun estimate(bitmap: Bitmap, timestampMs: Long): PoseFrame? {
        if (bitmap.width <= 0 || bitmap.height <= 0) return null
        val image = InputImage.fromBitmap(bitmap, 0)
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()

        return suspendCancellableCoroutine { cont ->
            detector.process(image)
                .addOnSuccessListener { pose ->
                    if (cont.isActive) {
                        cont.resume(toPoseFrame(pose, timestampMs, w, h))
                    }
                }
                .addOnFailureListener {
                    if (cont.isActive) {
                        cont.resume(null)
                    }
                }
        }
    }

    fun close() {
        runCatching { detector.close() }
    }

    private fun toPoseFrame(pose: Pose, timestampMs: Long, w: Float, h: Float): PoseFrame? {
        if (pose.allPoseLandmarks.isEmpty()) return null

        fun lm(type: Int): PosePoint? {
            val p = pose.getPoseLandmark(type) ?: return null
            return PosePoint(
                x = (p.position.x / w).coerceIn(0f, 1f),
                y = (p.position.y / h).coerceIn(0f, 1f),
                confidence = p.inFrameLikelihood
            )
        }

        return PoseFrame(
            timestampMs = timestampMs,
            leftShoulder = lm(PoseLandmark.LEFT_SHOULDER),
            rightShoulder = lm(PoseLandmark.RIGHT_SHOULDER),
            leftHip = lm(PoseLandmark.LEFT_HIP),
            rightHip = lm(PoseLandmark.RIGHT_HIP),
            leftElbow = lm(PoseLandmark.LEFT_ELBOW),
            rightElbow = lm(PoseLandmark.RIGHT_ELBOW),
            leftWrist = lm(PoseLandmark.LEFT_WRIST),
            rightWrist = lm(PoseLandmark.RIGHT_WRIST),
            leftKnee = lm(PoseLandmark.LEFT_KNEE),
            rightKnee = lm(PoseLandmark.RIGHT_KNEE),
            leftAnkle = lm(PoseLandmark.LEFT_ANKLE),
            rightAnkle = lm(PoseLandmark.RIGHT_ANKLE)
        )
    }
}
