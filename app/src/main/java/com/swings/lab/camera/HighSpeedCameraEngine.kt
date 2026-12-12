package com.swings.lab.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.util.concurrent.Executor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class TelemetrySnapshot(
    val actualFps: Double,
    val exposureNs: Long,
    val iso: Int,
    val isHighSpeedActive: Boolean,
    val isManualShutter: Boolean,
    val framesDelivered: Long
)

class HighSpeedCameraEngine(
    private val context: Context,
    private val onTelemetry: (TelemetrySnapshot) -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val TAG = "HighSpeedCameraEngine"
    }

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null

    private var diagnostic: BackCameraDiagnostic? = null
    private var currentMode: CaptureMode? = null
    private var previewSurface: Surface? = null
    private var encoderSurface: Surface? = null

    @Volatile
    private var shutterPreset: ShutterPreset = ShutterPreset.AUTO

    @Volatile
    private var isoPreset: IsoPreset = IsoPreset.AUTO_MATCH

    @Volatile
    private var lastAutoExposureNs: Long = 8_000_000L

    @Volatile
    private var lastAutoIso: Int = 400

    private var fpsWindowStartNs: Long = 0L
    private var fpsFrameCount: Int = 0
    private var totalFramesDelivered: Long = 0L
    private var consecutiveFailures: Int = 0
    private var measuredFps: Double = 0.0
    private var lastTelemetryDispatchMs: Long = 0L

    @Volatile
    private var isClosing: Boolean = false

    private val cameraOpenCloseLock = Semaphore(1)

    @SuppressLint("MissingPermission")
    fun start(
        diag: BackCameraDiagnostic,
        mode: CaptureMode,
        previewSurface: Surface,
        encoderSurface: Surface,
        shutter: ShutterPreset,
        iso: IsoPreset
    ) {
        stop()
        isClosing = false
        this.diagnostic = diag
        this.currentMode = mode
        this.previewSurface = previewSurface
        this.encoderSurface = encoderSurface
        this.shutterPreset = shutter
        this.isoPreset = iso
        this.fpsWindowStartNs = 0L
        this.fpsFrameCount = 0
        this.totalFramesDelivered = 0L
        this.consecutiveFailures = 0
        this.measuredFps = 0.0

        val thread = HandlerThread("Camera2Thread").apply { start() }
        cameraThread = thread
        val handler = Handler(thread.looper)
        cameraHandler = handler

        if (!cameraOpenCloseLock.tryAcquire(2000, TimeUnit.MILLISECONDS)) {
            onError("카메라 장치 대기 시간 초과")
            return
        }
        val lockPending = AtomicBoolean(true)
        fun releaseOpenLock() {
            if (lockPending.compareAndSet(true, false)) {
                cameraOpenCloseLock.release()
            }
        }

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        try {
            manager.openCamera(diag.cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    releaseOpenLock()
                    if (isClosing) {
                        camera.close()
                        cameraDevice = null
                        return
                    }
                    createSession(camera, mode, previewSurface, encoderSurface, handler)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                    releaseOpenLock()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    releaseOpenLock()
                    onError("CameraDevice error: $error")
                }
            }, handler)
        } catch (e: Exception) {
            releaseOpenLock()
            Log.e(TAG, "Failed to open camera", e)
            onError("카메라 열기 실패: ${e.message}")
        }
    }

    fun updateExposureSettings(shutter: ShutterPreset, iso: IsoPreset) {
        this.shutterPreset = shutter
        this.isoPreset = iso
        val handler = cameraHandler ?: return
        handler.post {
            applyRepeatingRequest()
        }
    }

    fun stop() {
        isClosing = true
        val locked = runCatching { cameraOpenCloseLock.tryAcquire(2000, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        try {
            try {
                captureSession?.stopRepeating()
            } catch (_: Exception) {
            }
            try {
                captureSession?.abortCaptures()
            } catch (_: Exception) {
            }
            try {
                captureSession?.close()
            } catch (_: Exception) {
            }
            captureSession = null

            try {
                cameraDevice?.close()
            } catch (_: Exception) {
            }
            cameraDevice = null
        } finally {
            if (locked) {
                cameraOpenCloseLock.release()
            }
        }

        cameraThread?.quitSafely()
        try {
            cameraThread?.join(500)
        } catch (_: InterruptedException) {
        }
        cameraThread = null
        cameraHandler = null
        previewSurface = null
        encoderSurface = null
    }

    private fun createSession(
        camera: CameraDevice,
        mode: CaptureMode,
        previewSurface: Surface,
        encoderSurface: Surface,
        handler: Handler
    ) {
        // Samsung ConstrainedHighSpeedCaptureSession strictly allows at most 2 surfaces.
        val outputs = listOf(
            OutputConfiguration(previewSurface),
            OutputConfiguration(encoderSurface)
        )
        val sessionType = if (mode.isHighSpeed) {
            SessionConfiguration.SESSION_HIGH_SPEED
        } else {
            SessionConfiguration.SESSION_REGULAR
        }
        val executor = Executor { command -> handler.post(command) }

        val sessionConfig = SessionConfiguration(
            sessionType,
            outputs,
            executor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (isClosing) {
                        session.close()
                        return
                    }
                    captureSession = session
                    applyRepeatingRequest()
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    onError("세션 설정 실패: ${mode.label}")
                }
            }
        )

        try {
            camera.createCaptureSession(sessionConfig)
        } catch (e: Exception) {
            Log.e(TAG, "createCaptureSession failed", e)
            onError("세션 생성 실패: ${e.message}")
        }
    }

    private fun applyRepeatingRequest() {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val mode = currentMode ?: return
        val preview = previewSurface ?: return
        val encoder = encoderSurface ?: return
        val handler = cameraHandler ?: return
        val diag = diagnostic ?: return

        try {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(preview)
                addTarget(encoder)
                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, mode.fpsRange)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)

                val requestedShutterNs = shutterPreset.exposureNs
                if (requestedShutterNs == null) {
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                } else {
                    val frameDurationNs = 1_000_000_000L / mode.targetFps.coerceAtLeast(1)
                    val hardwareMin = diag.exposureRangeNs?.lower ?: 10_000L
                    val hardwareMax = diag.exposureRangeNs?.upper ?: frameDurationNs
                    val clampedExposure = requestedShutterNs.coerceIn(
                        hardwareMin,
                        minOf(hardwareMax, frameDurationNs)
                    )

                    val chosenIso = computeIso(diag, clampedExposure)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    set(CaptureRequest.SENSOR_EXPOSURE_TIME, clampedExposure)
                    set(CaptureRequest.SENSOR_FRAME_DURATION, frameDurationNs)
                    set(CaptureRequest.SENSOR_SENSITIVITY, chosenIso)
                }
            }

            if (mode.isHighSpeed && session is CameraConstrainedHighSpeedCaptureSession) {
                val requestList = session.createHighSpeedRequestList(builder.build())
                session.setRepeatingBurst(requestList, captureCallback, handler)
            } else {
                session.setRepeatingRequest(builder.build(), captureCallback, handler)
            }
        } catch (e: Exception) {
            Log.e(TAG, "applyRepeatingRequest failed", e)
            onError("캡처 요청 실패: ${e.message}")
        }
    }

    private fun computeIso(diag: BackCameraDiagnostic, clampedExposureNs: Long): Int {
        val isoMin = diag.isoRange?.lower ?: 100
        val isoMax = diag.isoRange?.upper ?: 3200
        val presetIso = isoPreset.isoValue
        if (presetIso != null) {
            return presetIso.coerceIn(isoMin, isoMax)
        }
        // Auto-Match: preserve brightness from the most recent Auto-Exposure values
        val autoExp = lastAutoExposureNs.coerceAtLeast(100_000L)
        val autoIso = lastAutoIso.coerceAtLeast(isoMin)
        val scaled = (autoIso.toDouble() * (autoExp.toDouble() / clampedExposureNs.toDouble())).toInt()
        return scaled.coerceIn(isoMin, isoMax)
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            consecutiveFailures = 0
            totalFramesDelivered++
            val timestampNs = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            val expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: lastAutoExposureNs
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: lastAutoIso

            if (shutterPreset == ShutterPreset.AUTO) {
                lastAutoExposureNs = expNs
                lastAutoIso = iso
            }

            if (fpsWindowStartNs == 0L) {
                fpsWindowStartNs = timestampNs
                fpsFrameCount = 0
            } else {
                fpsFrameCount++
                val elapsedNs = timestampNs - fpsWindowStartNs
                if (elapsedNs >= 500_000_000L) {
                    measuredFps = fpsFrameCount * 1_000_000_000.0 / elapsedNs.toDouble()
                    fpsWindowStartNs = timestampNs
                    fpsFrameCount = 0
                }
            }

            val nowMs = System.currentTimeMillis()
            if (nowMs - lastTelemetryDispatchMs >= 250L) {
                lastTelemetryDispatchMs = nowMs
                val mode = currentMode
                onTelemetry(
                    TelemetrySnapshot(
                        actualFps = measuredFps,
                        exposureNs = expNs,
                        iso = iso,
                        isHighSpeedActive = mode?.isHighSpeed == true,
                        isManualShutter = shutterPreset != ShutterPreset.AUTO,
                        framesDelivered = totalFramesDelivered
                    )
                )
            }
        }

        override fun onCaptureFailed(
            session: CameraCaptureSession,
            request: CaptureRequest,
            failure: CaptureFailure
        ) {
            if (isClosing) return
            consecutiveFailures++
            if (consecutiveFailures == 10 || consecutiveFailures % 60 == 0) {
                onError("카메라 캡처 지연/실패 (${failure.reason})")
            }
        }
    }
}
