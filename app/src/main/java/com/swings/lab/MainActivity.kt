package com.swings.lab

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.TextView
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
import com.swings.lab.detection.DeviceStabilityMonitor
import com.swings.lab.detection.ImpactAudioRecorder
import com.swings.lab.detection.MlKitPoseEstimator
import com.swings.lab.detection.PoseSwingAnalyzer
import com.swings.lab.detection.PoseSwingState
import com.swings.lab.detection.PoseUpdate
import com.swings.lab.detection.SwingClassifier
import com.swings.lab.detection.SwingMotionEvent
import com.swings.lab.detection.SwingType
import com.swings.lab.settings.AppSettings
import com.swings.lab.settings.AppSettingsStore
import com.swings.lab.ui.DiagnosticsBottomSheet
import com.swings.lab.ui.ScreenWakeMode
import com.swings.lab.ui.ScreenWakeTimer
import com.swings.lab.ui.UiMotion.animatePanelVisibility
import com.swings.lab.ui.UiMotion.bindSportTouchFeedback
import com.swings.lab.ui.UiMotion.pulseBadge
import com.swings.lab.update.AppUpdater
import com.swings.lab.update.RemoteVersionInfo
import com.swings.lab.update.UpdateVersionChecker
import com.swings.lab.video.RingBufferVideoRecorder
import com.swings.lab.video.SavedClipResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    companion object {
        private const val COPY_WIDTH = 240
        private const val COPY_HEIGHT = 320
    }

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

    private var speedThresholdScore: Int = 31
    private var audioThreshold: Float = 35f
    private var recentSpeedPeak: Float = 0f
    private var recentSpeedPeakUntilMs: Long = 0L

    private var shotCount: Int = 0
    private var practiceCount: Int = 0

    private var screenWakeMode: ScreenWakeMode = ScreenWakeMode.MIN_10
    private var savedSettings: AppSettings = AppSettings()
    private var lastActivityMs: Long = System.currentTimeMillis()
    private var isScreenWakeFlagActive: Boolean = false
    private var toneGenerator: ToneGenerator? = null

    private lateinit var cameraEngine: HighSpeedCameraEngine
    private lateinit var recorder: RingBufferVideoRecorder
    private lateinit var audioRecorder: ImpactAudioRecorder
    private lateinit var stabilityMonitor: DeviceStabilityMonitor
    private lateinit var poseEstimator: MlKitPoseEstimator
    private val poseAnalyzer = PoseSwingAnalyzer()

    private var isSurfaceCreated: Boolean = false
    private var surfaceWidth: Int = 0
    private var surfaceHeight: Int = 0

    private var pixelCopyThread: HandlerThread? = null
    private var pixelCopyHandler: Handler? = null

    private var analysisLoopJob: Job? = null
    private var hasRequestedPermissions: Boolean = false
    private var hasCheckedUpdateOnLaunch: Boolean = false
    private var isTuningExpanded: Boolean = false
    private var lastStatusColorRes: Int = R.color.text_secondary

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

        pixelCopyThread = HandlerThread("PixelCopyThread").apply { start() }
        pixelCopyHandler = Handler(pixelCopyThread!!.looper)
        toneGenerator = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 85) }.getOrNull()
        stabilityMonitor = DeviceStabilityMonitor(this)
        poseEstimator = MlKitPoseEstimator()

        cameraEngine = HighSpeedCameraEngine(
            context = this,
            onTelemetry = { snapshot -> runOnUiThread { renderTelemetry(snapshot) } },
            onError = { msg -> runOnUiThread { showToast(msg) } }
        )

        recorder = RingBufferVideoRecorder(
            context = this,
            onClipSaved = { result -> runOnUiThread { handleClipSaved(result) } },
            onSaveError = { msg ->
                runOnUiThread {
                    updateManualButtonUi()
                    showToast(msg)
                }
            }
        )

        audioRecorder = ImpactAudioRecorder { score ->
            runOnUiThread { renderAudioMeter(score) }
        }

        setupUiListeners()
        binding.surfacePreview.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val w = right - left
            val h = bottom - top
            if (w > 0 && h > 0) {
                val lp = binding.poseOverlay.layoutParams
                if (lp.width != w || lp.height != h) {
                    lp.width = w
                    lp.height = h
                    binding.poseOverlay.layoutParams = lp
                }
            }
        }
        restoreSavedSettings()
        binding.btnDiagnostics.text = "${getString(R.string.btn_diagnostics)} ${BuildConfig.VERSION_NAME}"
        updateShutterButtonsUi()
        updateIsoButtonUi()
        updateScreenWakeUi()
        updateAutoToggleUi()
        updateManualButtonUi()
        updateCountsUi()
        refreshScreenWakeFlag()

        binding.surfacePreview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                isSurfaceCreated = true
                if (hasRequiredPermissions()) {
                    selectedMode?.let { prepareSurfaceForMode(it) }
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                surfaceWidth = width
                surfaceHeight = height
                val mode = selectedMode ?: return
                if (hasRequiredPermissions() && width == mode.width && height == mode.height) {
                    startPipelineIfReady()
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                isSurfaceCreated = false
                surfaceWidth = 0
                surfaceHeight = 0
                stopPipeline()
            }
        })

        if (!hasCheckedUpdateOnLaunch) {
            hasCheckedUpdateOnLaunch = true
            AppUpdater.cleanupOldApks(this)
            checkForUpdates(manual = false)
        }
    }

    override fun onResume() {
        super.onResume()
        lastActivityMs = System.currentTimeMillis()
        refreshScreenWakeFlag()
        stabilityMonitor.start()
        if (hasRequiredPermissions()) {
            initializeProbeAndStart()
        } else if (!hasRequestedPermissions) {
            hasRequestedPermissions = true
            permissionLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            )
        }
    }

    override fun onPause() {
        stabilityMonitor.stop()
        stopPipeline()
        super.onPause()
    }

    override fun onDestroy() {
        stopPipeline()
        recorder.release()
        poseEstimator.close()
        runCatching { toneGenerator?.release() }
        toneGenerator = null
        pixelCopyThread?.quitSafely()
        pixelCopyThread = null
        pixelCopyHandler = null
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        lastActivityMs = System.currentTimeMillis()
        refreshScreenWakeFlag()
        return super.dispatchTouchEvent(ev)
    }

    fun checkForUpdates(manual: Boolean) {
        val prefs = getSharedPreferences("swings_updater", MODE_PRIVATE)
        val nowMs = System.currentTimeMillis()
        if (!manual) {
            val lastCheckMs = prefs.getLong("last_auto_check_ms", 0L)
            if (!UpdateVersionChecker.shouldRunAutoCheck(lastCheckMs, nowMs)) {
                return
            }
        } else {
            showToast(getString(R.string.update_checking))
        }
        lifecycleScope.launch {
            try {
                val remote = AppUpdater.checkLatest(BuildConfig.UPDATE_METADATA_URL)
                if (remote == null) {
                    if (manual) showToast(getString(R.string.update_failed, "metadata parse error"))
                    return@launch
                }
                prefs.edit().putLong("last_auto_check_ms", System.currentTimeMillis()).apply()
                val hasUpdate = UpdateVersionChecker.isUpdateAvailable(
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    currentCommit = BuildConfig.BUILD_COMMIT,
                    remote = remote
                )
                if (hasUpdate) {
                    val dismissedCode = prefs.getInt("dismissed_version_code", -1)
                    if (manual || UpdateVersionChecker.shouldPromptAutoUpdate(remote.versionCode, dismissedCode)) {
                        showUpdateAvailableDialog(remote)
                    }
                } else if (manual) {
                    showToast(getString(R.string.update_up_to_date, BuildConfig.VERSION_NAME))
                }
            } catch (e: Exception) {
                if (manual) {
                    showToast(getString(R.string.update_failed, e.message ?: "network"))
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(remote: RemoteVersionInfo) {
        if (isFinishing || isDestroyed) return
        val notes = remote.notes.ifBlank { "-" }
        val baseMessage = getString(
            R.string.update_dialog_message,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE,
            remote.versionName,
            remote.versionCode,
            remote.commit.ifBlank { "-" },
            notes
        )
        val extras = buildString {
            if (remote.apkSizeBytes > 0L) {
                append("\n")
                append(getString(R.string.update_size_line, AppUpdater.formatSizeMb(remote.apkSizeBytes)))
            }
            if (AppUpdater.isOnMeteredNetwork(this@MainActivity)) {
                append("\n")
                append(getString(R.string.update_cellular_warning))
            }
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.update_dialog_title, remote.versionName))
            .setMessage(baseMessage + extras)
            .setPositiveButton(getString(R.string.btn_update_now)) { _, _ ->
                startUpdateInstallFlow(remote)
            }
            .setNegativeButton(getString(R.string.btn_update_later)) { _, _ ->
                getSharedPreferences("swings_updater", MODE_PRIVATE)
                    .edit()
                    .putInt("dismissed_version_code", remote.versionCode)
                    .apply()
            }
            .show()
    }

    private fun startUpdateInstallFlow(remote: RemoteVersionInfo) {
        if (!AppUpdater.canInstallPackages(this)) {
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.update_install_permission_title))
                .setMessage(getString(R.string.update_install_permission_msg))
                .setPositiveButton(getString(R.string.btn_open_settings)) { _, _ ->
                    startActivity(AppUpdater.buildUnknownSourcesIntent(this))
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
            return
        }

        val statusView = TextView(this).apply {
            setPadding(56, 40, 56, 40)
            text = getString(R.string.update_downloading, 0)
        }
        val progressDialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.update_dialog_title, remote.versionName))
            .setView(statusView)
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            try {
                val apkFile = AppUpdater.downloadApk(this@MainActivity, remote.apkUrl) { pct ->
                    statusView.text = getString(R.string.update_downloading, pct)
                }
                progressDialog.dismiss()
                startActivity(AppUpdater.buildInstallApkIntent(this@MainActivity, apkFile))
            } catch (e: Exception) {
                progressDialog.dismiss()
                showToast(getString(R.string.update_failed, e.message ?: "download"))
            }
        }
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
            val savedCamIdx = savedSettings.cameraId?.let { id ->
                backCameras.indexOfFirst { it.cameraId == id }
            } ?: -1
            val primaryIdx = if (savedCamIdx >= 0) {
                savedCamIdx
            } else {
                report.primaryCamera?.let { prim ->
                    backCameras.indexOfFirst { it.cameraId == prim.cameraId }
                } ?: 0
            }
            selectedCameraIndex = primaryIdx.coerceAtLeast(0)
            applySelectedCamera(restart = false, preferSavedMode = true)
        }
        selectedMode?.let { prepareSurfaceForMode(it) }
    }

    private fun applySelectedCamera(restart: Boolean, preferSavedMode: Boolean = false) {
        val diag = backCameras.getOrNull(selectedCameraIndex) ?: cameraReport?.primaryCamera
        primaryCamera = diag
        availableModes = diag?.selectableModes.orEmpty()
        selectedMode = if (preferSavedMode && savedSettings.modeKey != null) {
            availableModes.firstOrNull { AppSettingsStore.modeStorageKey(it) == savedSettings.modeKey }
                ?: availableModes.firstOrNull()
        } else {
            availableModes.firstOrNull()
        }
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
            selectedMode?.let { prepareSurfaceForMode(it) }
        }
    }

    private fun prepareSurfaceForMode(mode: CaptureMode) {
        binding.surfacePreview.setAspectRatio(mode.height, mode.width)
        binding.surfacePreview.holder.setFixedSize(mode.width, mode.height)
        if (isSurfaceCreated && surfaceWidth == mode.width && surfaceHeight == mode.height) {
            startPipelineIfReady()
        }
    }

    private fun startPipelineIfReady() {
        if (isPipelineActive || !isSurfaceCreated) return
        val holder = binding.surfacePreview.holder
        val previewSurface = holder.surface
        if (previewSurface == null || !previewSurface.isValid) return

        val diag = primaryCamera ?: run {
            showToast(getString(R.string.toast_no_back_camera))
            return
        }
        val mode = selectedMode ?: return
        if (surfaceWidth != mode.width || surfaceHeight != mode.height) return

        isPipelineActive = true
        try {
            val encoderSurface = recorder.start(mode, diag.sensorOrientation)
            cameraEngine.start(
                diag = diag,
                mode = mode,
                previewSurface = previewSurface,
                encoderSurface = encoderSurface,
                shutter = selectedShutter,
                iso = selectedIso
            )
            audioRecorder.start()
            poseAnalyzer.reset()
            if (autoDetectEnabled) {
                armingUntilMs = System.currentTimeMillis() + 1500L
            }
            startAnalysisLoop()
        } catch (e: Exception) {
            isPipelineActive = false
            showToast(getString(R.string.toast_pipeline_failed, e.message ?: ""))
        }
    }

    private fun stopPipeline() {
        isPipelineActive = false
        analysisLoopJob?.cancel()
        analysisLoopJob = null
        audioRecorder.stop()
        cameraEngine.stop()
        recorder.stop()
        binding.poseOverlay.clear()
        updateManualButtonUi()
    }

    private fun restartForMode(newMode: CaptureMode) {
        selectedMode = newMode
        binding.btnCaptureMode.text = newMode.displayLabel(getString(R.string.tag_high_speed))
        stopPipeline()
        prepareSurfaceForMode(newMode)
    }

    private fun startAnalysisLoop() {
        analysisLoopJob?.cancel()
        analysisLoopJob = lifecycleScope.launch {
            var tickCount = 0
            while (isActive && isPipelineActive) {
                tickCount++
                renderLevelIndicator()
                if (tickCount % 8 == 0) {
                    refreshScreenWakeFlag()
                }

                if (recorder.isManualRecording) {
                    updateManualButtonUi()
                    binding.poseOverlay.clear()
                    applyStatusVisual(
                        text = getString(
                            R.string.btn_manual_stop_format,
                            (recorder.manualRecordingDurationSec().toInt() / 60),
                            (recorder.manualRecordingDurationSec().toInt() % 60)
                        ),
                        colorRes = R.color.accent_red
                    )
                    delay(125L)
                    continue
                }

                if (!autoDetectEnabled) {
                    recentSpeedPeak = 0f
                    binding.poseOverlay.clear()
                    binding.progressMotion.progress = 0
                    binding.tvMotionValue.text = getString(
                        R.string.motion_value_peak_format,
                        0,
                        speedThresholdScore,
                        0
                    )
                    applyStatusVisual(
                        text = getString(R.string.status_manual_mode),
                        colorRes = R.color.text_secondary
                    )
                    delay(125L)
                    continue
                }

                val stability = stabilityMonitor.currentSnapshot
                if (!stability.isStable) {
                    poseAnalyzer.reset()
                    binding.poseOverlay.clear()
                    applyStatusVisual(
                        text = getString(R.string.status_phone_moving),
                        colorRes = R.color.accent_amber
                    )
                    delay(125L)
                    continue
                }

                val nowMs = System.currentTimeMillis()
                if (nowMs < armingUntilMs) {
                    val remSec = ceil((armingUntilMs - nowMs) / 1000.0).toInt().coerceAtLeast(1)
                    applyStatusVisual(
                        text = getString(R.string.status_arming, remSec),
                        colorRes = R.color.accent_amber
                    )
                    delay(125L)
                    continue
                }

                val bmp = captureSmallPreviewBitmap()
                if (bmp != null) {
                    val poseFrame = try {
                        poseEstimator.estimate(bmp, System.currentTimeMillis())
                    } finally {
                        bmp.recycle()
                    }
                    val update = poseAnalyzer.update(poseFrame)
                    binding.poseOverlay.updatePose(poseFrame, update.state)
                    renderPoseUi(update)

                    val swing = update.completedSwing
                    if (autoDetectEnabled && swing != null) {
                        lastActivityMs = System.currentTimeMillis()
                        refreshScreenWakeFlag()

                        val motionEquivalent = SwingMotionEvent(
                            startMs = swing.startMs,
                            peakMs = swing.peakMs,
                            endMs = swing.endMs,
                            peakEnergy = swing.peakHandSpeed * 12f
                        )
                        val classified = SwingClassifier.classify(
                            motion = motionEquivalent,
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
                        applyStatusVisual(
                            text = label,
                            colorRes = if (classified.type == SwingType.REAL_SHOT) R.color.accent_green else R.color.accent_cyan,
                            pulse = true
                        )
                        runCatching {
                            val tone = if (classified.type == SwingType.REAL_SHOT) {
                                ToneGenerator.TONE_PROP_BEEP2
                            } else {
                                ToneGenerator.TONE_PROP_BEEP
                            }
                            toneGenerator?.startTone(tone, 180)
                        }
                        val smartPreSec = ((System.currentTimeMillis() - swing.startMs) / 1000.0 + 1.5)
                            .coerceIn(2.2, 8.0)
                        recorder.requestSave(
                            prefix = prefix,
                            slowMoEnabled = slowMoEnabled,
                            preSeconds = smartPreSec,
                            postSeconds = 1.4
                        )
                    }
                }
                delay(75L)
            }
        }
    }

    private suspend fun captureSmallPreviewBitmap(): Bitmap? {
        val handler = pixelCopyHandler ?: return null
        if (!isSurfaceCreated || !binding.surfacePreview.holder.surface.isValid) return null

        val bmp = Bitmap.createBitmap(COPY_WIDTH, COPY_HEIGHT, Bitmap.Config.ARGB_8888)
        val copied = withTimeoutOrNull(250L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                try {
                    PixelCopy.request(
                        binding.surfacePreview,
                        bmp,
                        { copyResult ->
                            if (cont.isActive) {
                                cont.resume(copyResult == PixelCopy.SUCCESS)
                            }
                        },
                        handler
                    )
                } catch (_: IllegalArgumentException) {
                    if (cont.isActive) cont.resume(false)
                }
            }
        } ?: false

        return if (copied) bmp else null
    }

    private fun setupUiListeners() {
        binding.btnCameraLens.setOnClickListener {
            if (backCameras.size <= 1) return@setOnClickListener
            selectedCameraIndex = (selectedCameraIndex + 1) % backCameras.size
            applySelectedCamera(restart = true)
            persistCurrentSettings()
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
                        persistCurrentSettings()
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
                persistCurrentSettings()
            }
        }

        binding.btnIsoMode.setOnClickListener {
            selectedIso = selectedIso.next()
            updateIsoButtonUi()
            cameraEngine.updateExposureSettings(selectedShutter, selectedIso)
            persistCurrentSettings()
        }

        binding.btnScreenWake.setOnClickListener {
            screenWakeMode = screenWakeMode.next()
            lastActivityMs = System.currentTimeMillis()
            updateScreenWakeUi()
            refreshScreenWakeFlag()
            persistCurrentSettings()
            showToast(getString(R.string.wake_toast_format, binding.btnScreenWake.text))
        }

        binding.switchSlowMo.setOnCheckedChangeListener { _, isChecked ->
            slowMoEnabled = isChecked
            persistCurrentSettings()
        }

        binding.seekMotionThreshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val clamped = progress.coerceAtLeast(8)
                if (progress < 8) seekBar?.progress = clamped
                val speed = clamped / 5.0f
                poseAnalyzer.swingTriggerSpeed = speed
                speedThresholdScore = (speed * 12f).roundToInt()
                binding.tvMotionValue.text = getString(
                    R.string.motion_value_peak_format,
                    binding.progressMotion.progress,
                    speedThresholdScore,
                    recentSpeedPeak.roundToInt().coerceIn(0, 100)
                )
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                persistCurrentSettings()
            }
        })

        binding.seekAudioThreshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val clamped = progress.coerceAtLeast(10)
                if (progress < 10) seekBar?.progress = clamped
                audioThreshold = clamped.toFloat()
                binding.tvAudioValue.text = "${binding.progressAudio.progress} / $clamped"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                persistCurrentSettings()
            }
        })

        binding.btnAutoToggle.setOnClickListener {
            if (recorder.isManualRecording) {
                recorder.stopManualRecording()
                updateManualButtonUi()
            }
            autoDetectEnabled = !autoDetectEnabled
            if (autoDetectEnabled) {
                poseAnalyzer.reset()
                armingUntilMs = System.currentTimeMillis() + 1500L
            }
            updateAutoToggleUi()
        }

        binding.btnManualSave.setOnClickListener {
            if (!recorder.isManualRecording) {
                if (autoDetectEnabled) {
                    autoDetectEnabled = false
                    updateAutoToggleUi()
                }
                if (recorder.startManualRecording(slowMoEnabled)) {
                    updateManualButtonUi()
                    showToast(getString(R.string.toast_manual_rec_started))
                }
            } else {
                recorder.stopManualRecording()
                updateManualButtonUi()
                showToast(getString(R.string.toast_manual_rec_stopping))
            }
        }

        binding.btnOpenClips.setOnClickListener {
            startActivity(Intent(this, ClipReviewActivity::class.java))
        }

        binding.btnTuningToggle.setOnClickListener {
            isTuningExpanded = !isTuningExpanded
            binding.tuningPanel.animatePanelVisibility(isTuningExpanded)
            binding.btnTuningToggle.backgroundTintList = ContextCompat.getColorStateList(
                this,
                if (isTuningExpanded) R.color.hud_chip_active else R.color.hud_chip
            )
            binding.btnTuningToggle.setStrokeColorResource(
                if (isTuningExpanded) R.color.accent_cyan else R.color.hud_stroke
            )
            binding.btnTuningToggle.iconTint = ContextCompat.getColorStateList(
                this,
                if (isTuningExpanded) R.color.accent_cyan else R.color.text_primary
            )
        }

        listOf(
            binding.btnAutoToggle,
            binding.btnManualSave,
            binding.btnOpenClips,
            binding.btnTuningToggle,
            binding.btnCaptureMode,
            binding.btnCameraLens,
            binding.btnDiagnostics
        ).forEach { it.bindSportTouchFeedback() }
    }

    private fun applyStatusVisual(text: String, colorRes: Int, pulse: Boolean = false) {
        val color = ContextCompat.getColor(this, colorRes)
        binding.tvSwingStatus.text = text
        binding.tvSwingStatus.setTextColor(color)
        binding.viewStatusDot.backgroundTintList = ContextCompat.getColorStateList(this, colorRes)
        if (pulse || (colorRes == R.color.accent_green && lastStatusColorRes != R.color.accent_green)) {
            binding.statusPillContainer.pulseBadge()
        }
        lastStatusColorRes = colorRes
    }

    private fun renderTelemetry(snapshot: TelemetrySnapshot) {
        val fpsText = if (snapshot.actualFps > 0.5) {
            getString(R.string.fps_format, snapshot.actualFps.roundToInt())
        } else {
            getString(R.string.fps_unknown)
        }
        val shutterText = CameraProbeFormatter.formatShutter(snapshot.exposureNs)
        binding.tvTelemetry.text = getString(
            R.string.telemetry_compact_format,
            fpsText,
            recorder.activeCodecLabel,
            shutterText,
            snapshot.iso
        )
    }

    private fun renderPoseUi(update: PoseUpdate) {
        val nowMs = System.currentTimeMillis()
        if (update.handSpeedScore >= recentSpeedPeak || nowMs >= recentSpeedPeakUntilMs) {
            recentSpeedPeak = update.handSpeedScore
            recentSpeedPeakUntilMs = nowMs + 4000L
        }
        val intScore = update.handSpeedScore.roundToInt().coerceIn(0, 100)
        val intPeak = recentSpeedPeak.roundToInt().coerceIn(0, 100)
        binding.progressMotion.progress = intScore
        binding.tvMotionValue.text = getString(
            R.string.motion_value_peak_format,
            intScore,
            speedThresholdScore,
            intPeak
        )

        if (!autoDetectEnabled) {
            applyStatusVisual(getString(R.string.status_manual_mode), R.color.text_secondary)
            return
        }

        when (update.state) {
            PoseSwingState.NO_PERSON -> applyStatusVisual(getString(R.string.status_no_person), R.color.text_secondary)
            PoseSwingState.TRACKING -> applyStatusVisual(getString(R.string.status_tracking_person), R.color.accent_cyan)
            PoseSwingState.ADDRESS_READY -> applyStatusVisual(getString(R.string.status_address_ready), R.color.accent_green)
            PoseSwingState.BACKSWING -> applyStatusVisual(getString(R.string.status_backswing), R.color.accent_amber)
            PoseSwingState.DOWNSWING -> applyStatusVisual(getString(R.string.status_downswing), R.color.accent_red)
            PoseSwingState.COOLDOWN -> applyStatusVisual(getString(R.string.status_cooldown), R.color.accent_cyan)
        }
    }

    private fun renderAudioMeter(score: Float) {
        val intScore = score.roundToInt().coerceIn(0, 100)
        binding.progressAudio.progress = intScore
        binding.tvAudioValue.text = "$intScore/${audioThreshold.roundToInt()}"
    }

    private fun handleClipSaved(result: SavedClipResult) {
        when (result.prefix) {
            "SHOT" -> shotCount++
            "PRACTICE" -> practiceCount++
        }
        lastActivityMs = System.currentTimeMillis()
        updateManualButtonUi()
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
            btn.backgroundTintList = ContextCompat.getColorStateList(
                this,
                if (selected) R.color.hud_chip_active else R.color.hud_chip
            )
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
        binding.poseOverlay.visibility = if (autoDetectEnabled) View.VISIBLE else View.GONE
        if (!autoDetectEnabled) {
            binding.poseOverlay.clear()
        }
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

    private fun updateManualButtonUi() {
        if (recorder.isManualRecording) {
            val totalSec = recorder.manualRecordingDurationSec().toInt()
            val mins = totalSec / 60
            val secs = totalSec % 60
            binding.btnManualSave.text = getString(R.string.btn_manual_stop_format, mins, secs)
            binding.btnManualSave.backgroundTintList = ContextCompat.getColorStateList(this, R.color.accent_amber)
            binding.btnManualSave.setTextColor(ContextCompat.getColor(this, R.color.bg_dark))
        } else {
            binding.btnManualSave.text = getString(R.string.btn_manual_start)
            binding.btnManualSave.backgroundTintList = ContextCompat.getColorStateList(this, R.color.accent_red)
            binding.btnManualSave.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        }
    }

    private fun updateScreenWakeUi() {
        val textRes = when (screenWakeMode) {
            ScreenWakeMode.MIN_10 -> R.string.wake_mode_10m
            ScreenWakeMode.MIN_30 -> R.string.wake_mode_30m
            ScreenWakeMode.ALWAYS -> R.string.wake_mode_always
            ScreenWakeMode.SYSTEM -> R.string.wake_mode_system
        }
        binding.btnScreenWake.text = getString(textRes)
    }

    private fun refreshScreenWakeFlag() {
        val shouldKeep = ScreenWakeTimer.shouldKeepScreenOn(
            mode = screenWakeMode,
            lastActivityMs = lastActivityMs,
            nowMs = System.currentTimeMillis()
        )
        if (shouldKeep && !isScreenWakeFlagActive) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            isScreenWakeFlagActive = true
        } else if (!shouldKeep && isScreenWakeFlagActive) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            isScreenWakeFlagActive = false
        }
    }

    private fun updateCountsUi() {
        binding.btnOpenClips.text = getString(R.string.btn_open_clips_format, shotCount, practiceCount)
    }

    private fun restoreSavedSettings() {
        val loaded = AppSettingsStore.load(this)
        savedSettings = loaded
        selectedShutter = ShutterPreset.entries.firstOrNull { it.name == loaded.shutterName }
            ?: ShutterPreset.AUTO
        selectedIso = IsoPreset.entries.firstOrNull { it.name == loaded.isoName }
            ?: IsoPreset.AUTO_MATCH
        slowMoEnabled = loaded.slowMoEnabled
        binding.switchSlowMo.isChecked = slowMoEnabled

        screenWakeMode = ScreenWakeMode.entries.firstOrNull { it.name == loaded.wakeModeName }
            ?: ScreenWakeMode.MIN_10

        val speedProg = loaded.speedSliderProgress
        binding.seekMotionThreshold.progress = speedProg
        val speed = speedProg / 5.0f
        poseAnalyzer.swingTriggerSpeed = speed
        speedThresholdScore = (speed * 12f).roundToInt()

        audioThreshold = loaded.audioThreshold.toFloat()
        binding.seekAudioThreshold.progress = loaded.audioThreshold
    }

    private fun persistCurrentSettings() {
        val updated = AppSettings(
            cameraId = primaryCamera?.cameraId ?: savedSettings.cameraId,
            modeKey = selectedMode?.let { AppSettingsStore.modeStorageKey(it) } ?: savedSettings.modeKey,
            shutterName = selectedShutter.name,
            isoName = selectedIso.name,
            slowMoEnabled = slowMoEnabled,
            wakeModeName = screenWakeMode.name,
            speedSliderProgress = binding.seekMotionThreshold.progress.coerceIn(8, 60),
            audioThreshold = audioThreshold.roundToInt().coerceIn(10, 95)
        )
        savedSettings = updated
        AppSettingsStore.save(this, updated)
    }

    private fun renderLevelIndicator() {
        binding.horizonLevelView.updateTilt(stabilityMonitor.currentTilt)
    }

    private fun showToast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
