package com.swings.lab

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.view.Surface
import android.view.TextureView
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private var cameraReport: CameraReport? = null
    private var primaryCamera: BackCameraDiagnostic? = null
    private var availableModes: List<CaptureMode> = emptyList()
    private var selectedMode: CaptureMode? = null

    private var selectedShutter: ShutterPreset = ShutterPreset.AUTO
    private var selectedIso: IsoPreset = IsoPreset.AUTO_MATCH
    private var slowMoEnabled: Boolean = true
    private var autoDetectEnabled: Boolean = true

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
            primaryCamera = report.primaryCamera
            availableModes = report.primaryCamera?.selectableModes.orEmpty()
            selectedMode = availableModes.firstOrNull()
            binding.btnCaptureMode.text = selectedMode?.label ?: "No Cam"
        }
        startPipelineIfReady()
    }

    private fun startPipelineIfReady() {
        if (isPipelineActive) return
        val surfaceTexture = binding.texturePreview.surfaceTexture ?: return
        val diag = primaryCamera ?: run {
            showToast("후면 카메라를 찾을 수 없습니다.")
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
            startMotionLoop()
        } catch (e: Exception) {
            isPipelineActive = false
            showToast("파이프라인 시작 실패: ${e.message}")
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
        binding.btnCaptureMode.text = newMode.label
        stopPipeline()
        startPipelineIfReady()
    }

    private fun startMotionLoop() {
        motionLoopJob?.cancel()
        motionLoopJob = lifecycleScope.launch {
            while (isActive && isPipelineActive) {
                if (binding.texturePreview.isAvailable) {
                    val bmp = binding.texturePreview.getBitmap(96, 128)
                    if (bmp != null) {
                        val w = bmp.width
                        val h = bmp.height
                        val pixels = IntArray(w * h)
                        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
                        bmp.recycle()

                        val gray = MotionAnalyzer.extractCenterGrayscale(pixels, w, h)
                        val prev = prevGrayFrame
                        prevGrayFrame = gray

                        if (prev != null && prev.size == gray.size) {
                            val energy = MotionAnalyzer.computeFrameDiffScore(prev, gray)
                            val nowMs = System.currentTimeMillis()
                            val update = motionAnalyzer.update(energy, nowMs)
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
                                    "본스윙 감지! 저장 중..."
                                } else {
                                    "빈스윙 감지! 저장 중..."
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
                delay(80L)
            }
        }
    }

    private fun setupUiListeners() {
        binding.btnCaptureMode.setOnClickListener {
            if (availableModes.isEmpty()) return@setOnClickListener
            val labels = availableModes.map { it.label }.toTypedArray()
            val checked = availableModes.indexOf(selectedMode).coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle("촬영 모드 선택")
                .setSingleChoiceItems(labels, checked) { dialog, which ->
                    dialog.dismiss()
                    val picked = availableModes[which]
                    if (picked != selectedMode) {
                        restartForMode(picked)
                    }
                }
                .setNegativeButton("취소", null)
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
            binding.btnIsoMode.text = "ISO: ${selectedIso.label}"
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
                showToast("수동 저장 예약: 2초 후 갤러리에 저장됩니다")
            }
        }
    }

    private fun renderTelemetry(snapshot: TelemetrySnapshot) {
        val fpsText = if (snapshot.actualFps > 0.5) "${snapshot.actualFps.roundToInt()}fps" else "--fps"
        val shutterText = CameraProbeFormatter.formatShutter(snapshot.exposureNs)
        val hsText = if (snapshot.isHighSpeedActive) "HS" else "STD"
        val aeText = if (snapshot.isManualShutter) "M" else "AE"
        binding.tvTelemetry.text = "$fpsText ($hsText) | $shutterText | ISO ${snapshot.iso} [$aeText]"
    }

    private fun renderMotionUi(energy: Float, state: SwingMotionState) {
        val intEnergy = energy.roundToInt().coerceIn(0, 100)
        binding.progressMotion.progress = intEnergy
        binding.tvMotionValue.text = "$intEnergy / ${motionThreshold.roundToInt()}"

        if (!autoDetectEnabled) {
            binding.tvSwingStatus.text = "수동 모드 (자동감지 OFF)"
            binding.tvSwingStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            return
        }

        when (state) {
            SwingMotionState.IDLE -> {
                binding.tvSwingStatus.text = "IDLE · 어드레스 대기"
                binding.tvSwingStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }
            SwingMotionState.READY -> {
                binding.tvSwingStatus.text = "READY · 스윙 대기중"
                binding.tvSwingStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
            }
            SwingMotionState.SWING_IN_PROGRESS -> {
                binding.tvSwingStatus.text = "SWING · 스윙 감지!"
                binding.tvSwingStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_amber))
            }
            SwingMotionState.COOLDOWN -> {
                binding.tvSwingStatus.text = "COOLDOWN · 저장 처리중"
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
        val speedLabel = if (result.slowFactor > 1.1) "슬로모션 ${String.format("%.1f", result.durationSec)}s" else "1x ${String.format("%.1f", result.durationSec)}s"
        showToast("저장 완료: ${result.fileName} ($speedLabel)")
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
        binding.tvClipCounts.text = "본 $shotCount | 빈 $practiceCount"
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
