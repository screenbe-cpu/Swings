package com.swings.lab.detection

import android.graphics.Bitmap
import android.media.Image
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseDetector
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.accurate.AccuratePoseDetectorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class MlKitPoseEstimator {

    private val detector: PoseDetector = PoseDetection.getClient(
        AccuratePoseDetectorOptions.Builder()
            .setDetectorMode(AccuratePoseDetectorOptions.STREAM_MODE)
            .setPreferredHardwareConfigs(AccuratePoseDetectorOptions.CPU_GPU)
            .build()
    )

    suspend fun estimate(bitmap: Bitmap, timestampMs: Long): PoseFrame? {
        if (bitmap.width <= 0 || bitmap.height <= 0) return null
        val image = InputImage.fromBitmap(bitmap, 0)
        return processInputImage(image, timestampMs, bitmap.width.toFloat(), bitmap.height.toFloat())
    }

    suspend fun estimateFromMediaImage(
        mediaImage: Image,
        rotationDegrees: Int,
        timestampMs: Long
    ): PoseFrame? {
        if (mediaImage.width <= 0 || mediaImage.height <= 0) return null
        val image = InputImage.fromMediaImage(mediaImage, rotationDegrees)
        val uprightW = if (rotationDegrees % 180 != 0) mediaImage.height.toFloat() else mediaImage.width.toFloat()
        val uprightH = if (rotationDegrees % 180 != 0) mediaImage.width.toFloat() else mediaImage.height.toFloat()
        return processInputImage(image, timestampMs, uprightW, uprightH)
    }

    fun close() {
        runCatching { detector.close() }
    }

    private suspend fun processInputImage(
        image: InputImage,
        timestampMs: Long,
        uprightW: Float,
        uprightH: Float
    ): PoseFrame? {
        return suspendCancellableCoroutine { cont ->
            detector.process(image)
                .addOnSuccessListener { pose ->
                    if (cont.isActive) {
                        cont.resume(toPoseFrame(pose, timestampMs, uprightW, uprightH))
                    }
                }
                .addOnFailureListener {
                    if (cont.isActive) {
                        cont.resume(null)
                    }
                }
        }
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
