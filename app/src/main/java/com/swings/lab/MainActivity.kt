package com.swings.lab

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.swings.lab.camera.BackCameraDiagnostic
import com.swings.lab.camera.CameraProbe
import com.swings.lab.camera.CameraProbeFormatter
import com.swings.lab.camera.CameraReport
import com.swings.lab.camera.CaptureMode
import com.swings.lab.camera.HighSpeedCameraEngine
import com.swings.lab.camera.IsoPreset
import com.swings.lab.camera.ShutterPreset
import com.swings.lab.camera.TelemetrySnapshot
import com.swings.lab.databinding.ActivityMainBinding
import com.swings.lab.detection.ImpactAudioRecorder
import com.swings.lab.detection.MotionAnalyzer
import com.swings.lab.detection.SwingClassifier
import com.swings.lab.detection.SwingMotionState
import com.swings.lab.detection.SwingType
import com.swings.lab.ui.DiagnosticsBottomSheet
import com.swings.lab.video.RingBufferVideoRecorder
import com.swings.lab.video.SavedClipResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private var cameraReport: CameraReport? = null
    private var backCameras: List<BackCameraDiagnostic> = emptyList()
    private var selectedCameraIndex: Int = 0
    private var primaryCamera: BackCameraDiagnostic? = null
    private var availableModes: List<CaptureMode> = emptyList()
    private var selectedMode: CaptureMode? = null

    private var selectedShutter: ShutterPreset = ShutterPreset.AUTO
    private var selectedIso: IsoPreset = IsoPreset.AUTO_MATCH
    private var slowMoEnabled: Boolean = true
    private var autoDetectEnabled: Boolean = false
    private var armingUntilMs: Long = 0L

    private var motionThreshold: Float = 18f
    private var audioThreshold: Float = 35f

    private var shotCount: Int = 0
    private var practiceCount: Int = 0

    private lateinit var cameraEngine: HighSpeedCameraEngine
    private lateinit var recorder: RingBufferVideoRecorder
    private lateinit var audioRecorder: ImpactAudioRecorder
    private val motionAnalyzer = MotionAnalyzer()

    private var previewSurface: Surface? = null
    private var motionLoopJob: Job? = null
    private var prevGrayFrame: ByteArray? = null

    @Volatile
    private var isPipelineActive: Boolean = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val allGranted = grants.values.all { it }
        if (allGranted) {
            initializeProbeAndStart()
        } else {
            Toast.makeText(this, getString(R.string.permission_required), Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraEngine = HighSpeedCameraEngine(
            context = this,
            onTelemetry = { snapshot -> runOnUiThread { renderTelemetry(snapshot) } },
            onError = { msg -> runOnUiThread { showToast(msg) } }
        )

        recorder = RingBufferVideoRecorder(
            context = this,
            onClipSaved = { result -> runOnUiThread { handleClipSaved(result) } },
            onSaveError = { msg -> runOnUiThread { showToast(msg) } }
        )

        audioRecorder = ImpactAudioRecorder { score ->
            runOnUiThread { renderAudioMeter(score) }
        }

        setupUiListeners()
        updateShutterButtonsUi()
        updateIsoButtonUi()
        updateAutoToggleUi()
        updateCountsUi()

        binding.texturePreview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                if (hasRequiredPermissions()) {
                    startPipelineIfReady()
                }
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                selectedMode?.let { applyPreviewTransform(width, height, it) }
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                stopPipeline()
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
    }

    override fun onResume() {
        super.onResume()
        if (hasRequiredPermissions()) {
            initializeProbeAndStart()
        } else {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            )
        }
    }

    override fun onPause() {
        stopPipeline()
        super.onPause()
    }

    override fun onDestroy() {
        stopPipeline()
        recorder.release()
        super.onDestroy()
    }

    private fun hasRequiredPermissions(): Boolean {
        val cam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
        return cam == PackageManager.PERMISSION_GRANTED && mic == PackageManager.PERMISSION_GRANTED
    }

    private fun initializeProbeAndStart() {
        if (cameraReport == null) {
            val report = CameraProbe.probeBackCameras(this)
            cameraReport = report
            backCameras = report.backCameras
            val primaryIdx = report.primaryCamera?.let { prim ->
                backCameras.indexOfFirst { it.cameraId == prim.cameraId }
            } ?: 0
            selectedCameraIndex = primaryIdx.coerceAtLeast(0)
            applySelectedCamera(restart = false)
        }
        startPipelineIfReady()
    }

    private fun applySelectedCamera(restart: Boolean) {
        val diag = backCameras.getOrNull(selectedCameraIndex) ?: cameraReport?.primaryCamera
        primaryCamera = diag
        availableModes = diag?.selectableModes.orEmpty()
        selectedMode = availableModes.firstOrNull()
        binding.btnCaptureMode.text = selectedMode?.displayLabel(getString(R.string.tag_high_speed))
            ?: getString(R.string.mode_no_cam)

        if (backCameras.size > 1 && diag != null) {
            binding.btnCameraLens.visibility = View.VISIBLE
            binding.btnCameraLens.text = getString(R.string.lens_format, diag.cameraId)
        } else {
            binding.btnCameraLens.visibility = View.GONE
        }

        if (restart) {
            stopPipeline()
            startPipelineIfReady()
        }
    }

    private fun startPipelineIfReady() {
        if (isPipelineActive) return
        val surfaceTexture = binding.texturePreview.surfaceTexture ?: return
        val diag = primaryCamera ?: run {
            showToast(getString(R.string.toast_no_back_camera))
            return
        }
        val mode = selectedMode ?: return

        isPipelineActive = true
        surfaceTexture.setDefaultBufferSize(mode.width, mode.height)
        applyPreviewTransform(binding.texturePreview.width, binding.texturePreview.height, mode)

        val preview = Surface(surfaceTexture)
        previewSurface = preview

        try {
            val encoderSurface = recorder.start(mode, diag.sensorOrientation)
            cameraEngine.start(
                diag = diag,
                mode = mode,
                previewSurface = preview,
                encoderSurface = encoderSurface,
                shutter = selectedShutter,
                iso = selectedIso
            )
            audioRecorder.start()
            motionAnalyzer.reset()
            prevGrayFrame = null
            if (autoDetectEnabled) {
                armingUntilMs = System.currentTimeMillis() + 2000L
            }
            startMotionLoop()
        } catch (e: Exception) {
            isPipelineActive = false
            showToast(getString(R.string.toast_pipeline_failed, e.message ?: ""))
        }
    }

    private fun stopPipeline() {
        isPipelineActive = false
        motionLoopJob?.cancel()
        motionLoopJob = null
        audioRecorder.stop()
        cameraEngine.stop()
        recorder.stop()
        previewSurface?.release()
        previewSurface = null
        prevGrayFrame = null
    }

    private fun restartForMode(newMode: CaptureMode) {
        selectedMode = newMode
        binding.btnCaptureMode.text = newMode.displayLabel(getString(R.string.tag_high_speed))
        stopPipeline()
        startPipelineIfReady()
    }

    private fun startMotionLoop() {
        motionLoopJob?.cancel()
        motionLoopJob = lifecycleScope.launch {
            while (isActive && isPipelineActive) {
                if (!autoDetectEnabled) {
                    prevGrayFrame = null
                    binding.progressMotion.progress = 0
                    binding.tvMotionValue.text = "0 / ${motionThreshold.roundToInt()}"
                    binding.tvSwingStatus.text = getString(R.string.status_manual_mode)
                    binding.tvSwingStatus.setTextColor(
                        ContextCompat.getColor(this@MainActivity, R.color.text_secondary)
                    )
                    delay(125L)
                    continue
                }

                val nowMs = System.currentTimeMillis()
                if (nowMs < armingUntilMs) {
                    prevGrayFrame = null
                    val remSec = ceil((armingUntilMs - nowMs) / 1000.0).toInt().coerceAtLeast(1)
                    binding.tvSwingStatus.text = getString(R.string.status_arming, remSec)
                    binding.tvSwingStatus.setTextColor(
                        ContextCompat.getColor(this@MainActivity, R.color.accent_amber)
                    )
                    delay(125L)
                    continue
                }

                if (binding.texturePreview.isAvailable) {
                    val bmp = binding.texturePreview.getBitmap(48, 64)
                    if (bmp != null) {
                        val w = bmp.width
                        val h = bmp.height
                        val pixels = IntArray(w * h)
                        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
                        bmp.recycle()

                        val prev = prevGrayFrame
                        val result = withContext(Dispatchers.Default) {
                            val gray = MotionAnalyzer.extractCenterGrayscale(pixels, w, h)
                            val energy = if (prev != null && prev.size == gray.size) {
                                MotionAnalyzer.computeFrameDiffScore(prev, gray)
                            } else {
                                null
                            }
                            gray to energy
                        }
                        prevGrayFrame = result.first
                        val energy = result.second
                        if (energy != null) {
                            val update = motionAnalyzer.update(energy, System.currentTimeMillis())
                            renderMotionUi(energy, update.state)

                            if (autoDetectEnabled && update.completedSwing != null) {
                                val classified = SwingClassifier.classify(
                                    motion = update.completedSwing,
                                    recentImpacts = audioRecorder.recentImpactsSnapshot(),
                                    audioThreshold = audioThreshold
                                )
                                val prefix = when (classified.type) {
                                    SwingType.REAL_SHOT -> "SHOT"
                                    SwingType.PRACTICE_SWING -> "PRACTICE"
                                }
                                val label = if (classified.type == SwingType.REAL_SHOT) {
                                    getString(R.string.status_shot_detected)
                                } else {
                                    getString(R.string.status_practice_detected)
                                }
                                binding.tvSwingStatus.text = label
                                binding.tvSwingStatus.setTextColor(
                                    ContextCompat.getColor(
                                        this@MainActivity,
                                        if (classified.type == SwingType.REAL_SHOT) R.color.accent_green else R.color.accent_cyan
                                    )
                                )
                                recorder.requestSave(
                                    prefix = prefix,
                                    slowMoEnabled = slowMoEnabled,
                                    preSeconds = 3.0,
                                    postSeconds = 1.8
                                )
                            }
                        }
                    }
                }
                delay(125L)
            }
        }
    }

    private fun setupUiListeners() {
        binding.btnCameraLens.setOnClickListener {
            if (backCameras.size <= 1) return@setOnClickListener
            selectedCameraIndex = (selectedCameraIndex + 1) % backCameras.size
            applySelectedCamera(restart = true)
        }

        binding.btnCaptureMode.setOnClickListener {
            if (availableModes.isEmpty()) return@setOnClickListener
            val hsTag = getString(R.string.tag_high_speed)
            val labels = availableModes.map { it.displayLabel(hsTag) }.toTypedArray()
            val checked = availableModes.indexOf(selectedMode).coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.mode_picker_title))
                .setSingleChoiceItems(labels, checked) { dialog, which ->
                    dialog.dismiss()
                    val picked = availableModes[which]
                    if (picked != selectedMode) {
                        restartForMode(picked)
                    }
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
        }

        binding.btnDiagnostics.setOnClickListener {
            val report = cameraReport ?: CameraProbe.probeBackCameras(this).also { cameraReport = it }
            val text = CameraProbeFormatter.format(report)
            DiagnosticsBottomSheet.newInstance(text).show(supportFragmentManager, "diagnostics")
        }

        val shutterMap = mapOf(
            binding.btnShutterAuto to ShutterPreset.AUTO,
            binding.btnShutter500 to ShutterPreset.S_1_500,
            binding.btnShutter1000 to ShutterPreset.S_1_1000,
            binding.btnShutter2000 to ShutterPreset.S_1_2000,
            binding.btnShutter4000 to ShutterPreset.S_1_4000
        )
        shutterMap.forEach { (button, preset) ->
            button.setOnClickListener {
                selectedShutter = preset
                updateShutterButtonsUi()
                cameraEngine.updateExposureSettings(selectedShutter, selectedIso)
            }
        }

        binding.btnIsoMode.setOnClickListener {
            selectedIso = selectedIso.next()
            updateIsoButtonUi()
            cameraEngine.updateExposureSettings(selectedShutter, selectedIso)
        }

        binding.switchSlowMo.setOnCheckedChangeListener { _, isChecked ->
            slowMoEnabled = isChecked
        }

        binding.seekMotionThreshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val clamped = progress.coerceAtLeast(5)
                if (progress < 5) seekBar?.progress = clamped
                motionThreshold = clamped.toFloat()
                motionAnalyzer.swingThreshold = motionThreshold
                binding.tvMotionValue.text = "${binding.progressMotion.progress} / $clamped"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.seekAudioThreshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val clamped = progress.coerceAtLeast(10)
                if (progress < 10) seekBar?.progress = clamped
                audioThreshold = clamped.toFloat()
                binding.tvAudioValue.text = "${binding.progressAudio.progress} / $clamped"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.btnAutoToggle.setOnClickListener {
            autoDetectEnabled = !autoDetectEnabled
            if (autoDetectEnabled) {
                motionAnalyzer.reset()
                prevGrayFrame = null
                armingUntilMs = System.currentTimeMillis() + 2000L
            }
            updateAutoToggleUi()
        }

        binding.btnManualSave.setOnClickListener {
            val file = recorder.requestSave(
                prefix = "MANUAL",
                slowMoEnabled = slowMoEnabled,
                preSeconds = 3.0,
                postSeconds = 2.0
            )
            if (file != null) {
                showToast(getString(R.string.toast_manual_save_queued))
            }
        }
    }

    private fun renderTelemetry(snapshot: TelemetrySnapshot) {
        val fpsText = if (snapshot.actualFps > 0.5) {
            getString(R.string.fps_format, snapshot.actualFps.roundToInt())
        } else {
            getString(R.string.fps_unknown)
        }
        val shutterText = CameraProbeFormatter.formatShutter(snapshot.exposureNs)
        val hsText = getString(if (snapshot.isHighSpeedActive) R.string.tag_high_speed else R.string.tag_standard)
        val aeText = getString(if (snapshot.isManualShutter) R.string.tag_manual_ae else R.string.tag_auto_ae)
        binding.tvTelemetry.text = getString(
            R.string.telemetry_format,
            fpsText,
            hsText,
            recorder.activeCodecLabel,
            recorder.bufferDurationSec(),
            shutterText,
            snapshot.iso,
            aeText
        )
    }

    private fun renderMotionUi(energy: Float, state: SwingMotionState) {
        val intEnergy = energy.roundToInt().coerceIn(0, 100)
        binding.progressMotion.progress = intEnergy
        binding.tvMotionValue.text = "$intEnergy / ${motionThreshold.roundToInt()}"

        if (!autoDetectEnabled) {
            binding.tvSwingStatus.text = getString(R.string.status_manual_mode)
            binding.tvSwingStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            return
        }

        when (state) {
            SwingMotionState.IDLE -> {
                binding.tvSwingStatus.text = getString(R.string.status_idle)
                binding.tvSwingStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }
            SwingMotionState.READY -> {
                binding.tvSwingStatus.text = getString(R.string.status_ready)
                binding.tvSwingStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
            }
            SwingMotionState.SWING_IN_PROGRESS -> {
                binding.tvSwingStatus.text = getString(R.string.status_swing)
                binding.tvSwingStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_amber))
            }
            SwingMotionState.COOLDOWN -> {
                binding.tvSwingStatus.text = getString(R.string.status_cooldown)
                binding.tvSwingStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_cyan))
            }
        }
    }

    private fun renderAudioMeter(score: Float) {
        val intScore = score.roundToInt().coerceIn(0, 100)
        binding.progressAudio.progress = intScore
        binding.tvAudioValue.text = "$intScore / ${audioThreshold.roundToInt()}"
    }

    private fun handleClipSaved(result: SavedClipResult) {
        when (result.prefix) {
            "SHOT" -> shotCount++
            "PRACTICE" -> practiceCount++
        }
        updateCountsUi()
        val speedLabel = if (result.slowFactor > 1.1) {
            getString(R.string.speed_slow_format, result.durationSec)
        } else {
            getString(R.string.speed_normal_format, result.durationSec)
        }
        showToast(getString(R.string.toast_clip_saved, result.fileName, speedLabel))
    }

    private fun updateShutterButtonsUi() {
        val pairs: List<Pair<MaterialButton, ShutterPreset>> = listOf(
            binding.btnShutterAuto to ShutterPreset.AUTO,
            binding.btnShutter500 to ShutterPreset.S_1_500,
            binding.btnShutter1000 to ShutterPreset.S_1_1000,
            binding.btnShutter2000 to ShutterPreset.S_1_2000,
            binding.btnShutter4000 to ShutterPreset.S_1_4000
        )
        val activeColor = ContextCompat.getColor(this, R.color.accent_green)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_secondary)
        for ((btn, preset) in pairs) {
            val selected = preset == selectedShutter
            btn.setTextColor(if (selected) activeColor else inactiveColor)
            btn.setStrokeColorResource(if (selected) R.color.accent_green else R.color.hud_stroke)
        }
    }

    private fun updateIsoButtonUi() {
        val isoLabel = if (selectedIso == IsoPreset.AUTO_MATCH) {
            getString(R.string.iso_auto_match)
        } else {
            selectedIso.label
        }
        binding.btnIsoMode.text = getString(R.string.iso_button_format, isoLabel)
    }

    private fun updateAutoToggleUi() {
        if (autoDetectEnabled) {
            binding.btnAutoToggle.text = getString(R.string.btn_auto_on)
            binding.btnAutoToggle.backgroundTintList = ContextCompat.getColorStateList(this, R.color.accent_green)
            binding.btnAutoToggle.setTextColor(ContextCompat.getColor(this, R.color.bg_dark))
        } else {
            binding.btnAutoToggle.text = getString(R.string.btn_auto_off)
            binding.btnAutoToggle.backgroundTintList = ContextCompat.getColorStateList(this, R.color.hud_pill)
            binding.btnAutoToggle.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private fun updateCountsUi() {
        binding.tvClipCounts.text = getString(R.string.clip_counts_format, shotCount, practiceCount)
    }

    private fun applyPreviewTransform(viewWidth: Int, viewHeight: Int, mode: CaptureMode) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        // Back sensor is landscape (width > height); in portrait screen, displayed aspect is height / width
        val bufferAspect = mode.height.toFloat() / mode.width.toFloat()
        val viewAspect = viewWidth.toFloat() / viewHeight.toFloat()
        val scaleX: Float
        val scaleY: Float
        if (viewAspect > bufferAspect) {
            scaleX = 1f
            scaleY = viewAspect / bufferAspect
        } else {
            scaleX = bufferAspect / viewAspect
            scaleY = 1f
        }
        val matrix = Matrix()
        matrix.setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
        binding.texturePreview.setTransform(matrix)
    }

    private fun showToast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
