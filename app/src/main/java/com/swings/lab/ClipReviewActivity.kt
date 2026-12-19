package com.swings.lab

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.google.android.material.button.MaterialButton
import com.swings.lab.analysis.ClipAnalysisResult
import com.swings.lab.analysis.OfflineVideoPoseRunner
import com.swings.lab.analysis.TimelineMapper
import com.swings.lab.databinding.ActivityClipReviewBinding
import com.swings.lab.detection.MlKitPoseEstimator
import com.swings.lab.ui.ScrubSeekCoalescer
import com.swings.lab.ui.UiMotion.bindSportTouchFeedback
import com.swings.lab.video.ClipRepository
import com.swings.lab.video.Mp4ClipTrimmer
import com.swings.lab.video.SavedClipItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@OptIn(UnstableApi::class)
class ClipReviewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityClipReviewBinding
    private var clips: List<SavedClipItem> = emptyList()
    private var importedClip: SavedClipItem? = null
    private var selectedIndex: Int = -1
    private var exoPlayer: ExoPlayer? = null
    private var progressJob: Job? = null
    private var analyzeJob: Job? = null
    private var holdStepJob: Job? = null
    private var isUserSeeking: Boolean = false
    private val seekCoalescer = ScrubSeekCoalescer()
    private var currentScrubPositionMs: Long = 0L

    private var jogTouchStartX: Float = 0f
    private var jogTouchStartY: Float = 0f
    private var jogStartVideoMs: Long = 0L
    private var isFineJogging: Boolean = false

    private var videoWidth: Int = 0
    private var videoHeight: Int = 0
    private var videoPixelRatio: Float = 1f

    private var currentAnalysis: ClipAnalysisResult? = null
    private var isVsyncOverlayActive: Boolean = false

    private val vsyncOverlayCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isVsyncOverlayActive) return
            val player = exoPlayer
            if (player != null && player.isPlaying && !isUserSeeking && !isFineJogging && currentAnalysis != null) {
                val pos = player.currentPosition.coerceAtLeast(0L)
                currentScrubPositionMs = pos
                binding.analysisOverlay.setCurrentPositionMs(mapToAnalysisMs(pos))
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                isVsyncOverlayActive = false
            }
        }
    }

    private fun startVsyncOverlay() {
        val player = exoPlayer ?: return
        if (!player.isPlaying || currentAnalysis == null || isVsyncOverlayActive) return
        isVsyncOverlayActive = true
        Choreographer.getInstance().postFrameCallback(vsyncOverlayCallback)
    }

    private fun stopVsyncOverlay() {
        if (!isVsyncOverlayActive) return
        isVsyncOverlayActive = false
        Choreographer.getInstance().removeFrameCallback(vsyncOverlayCallback)
    }

    private val speedPresets = listOf(1.0f, 0.5f, 0.25f)
    private var speedIndex = 0

    private val importVideoLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        val name = resolveDisplayName(uri)
        importedClip = SavedClipItem(
            uri = uri,
            displayName = name,
            durationMs = 0L,
            dateAddedSec = System.currentTimeMillis() / 1000L,
            tag = "IMPORTED"
        )
        loadClips(selectImported = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityClipReviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupOverlaySync()
        setupPlayer()
        setupControls()
        loadClips()
    }

    override fun onPause() {
        super.onPause()
        stopVsyncOverlay()
        holdStepJob?.cancel()
        progressJob?.cancel()
        exoPlayer?.let { player ->
            if (player.isPlaying) {
                player.pause()
                updatePlayPauseLabel()
            }
        }
    }

    override fun onDestroy() {
        stopVsyncOverlay()
        holdStepJob?.cancel()
        progressJob?.cancel()
        analyzeJob?.cancel()
        binding.playerView.player = null
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }

    private fun setupOverlaySync() {
        binding.videoContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncOverlayBounds()
        }
    }

    private fun syncOverlayBounds() {
        val cw = binding.videoContainer.width
        val ch = binding.videoContainer.height
        if (cw <= 0 || ch <= 0 || videoWidth <= 0 || videoHeight <= 0) return

        val videoAspect = (videoWidth.toFloat() * videoPixelRatio) / videoHeight.toFloat()
        val containerAspect = cw.toFloat() / ch.toFloat()
        val targetW: Int
        val targetH: Int
        if (videoAspect > containerAspect) {
            targetW = cw
            targetH = (cw / videoAspect).toInt().coerceAtLeast(1)
        } else {
            targetH = ch
            targetW = (ch * videoAspect).toInt().coerceAtLeast(1)
        }

        val lp = binding.analysisOverlay.layoutParams
        if (lp.width != targetW || lp.height != targetH) {
            lp.width = targetW
            lp.height = targetH
            binding.analysisOverlay.layoutParams = lp
        }
    }

    private fun setupPlayer() {
        val player = ExoPlayer.Builder(this)
            .setSeekParameters(SeekParameters.EXACT)
            .build()
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    val dur = player.duration.takeIf { it > 0L } ?: 1L
                    binding.seekVideo.max = dur.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    if (!isUserSeeking && !isFineJogging) {
                        val pos = player.currentPosition.coerceAtLeast(0L)
                        currentScrubPositionMs = pos
                        updateTimeLabel(pos, dur)
                    }
                    seekCoalescer.onPlayerReady(SystemClock.elapsedRealtime())?.let { nextMs ->
                        player.seekTo(nextMs)
                    }
                    startProgressLoop()
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidth = videoSize.width
                    videoHeight = videoSize.height
                    videoPixelRatio = videoSize.pixelWidthHeightRatio.takeIf { it > 0f } ?: 1f
                    syncOverlayBounds()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayPauseLabel()
                if (isPlaying) {
                    startVsyncOverlay()
                } else {
                    stopVsyncOverlay()
                }
            }
        })
        binding.playerView.player = player
        exoPlayer = player
    }

    private fun setupControls() {
        binding.btnBack.setOnClickListener { finish() }

        binding.btnDeleteClip.setOnClickListener {
            val clip = clips.getOrNull(selectedIndex) ?: return@setOnClickListener
            if (clip.tag == "IMPORTED") {
                importedClip = null
                loadClips()
                return@setOnClickListener
            }
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.review_delete_title))
                .setMessage(getString(R.string.review_delete_message, clip.displayName))
                .setPositiveButton(getString(R.string.btn_delete)) { _, _ ->
                    if (ClipRepository.deleteClip(this, clip.uri)) {
                        Toast.makeText(this, getString(R.string.review_deleted_toast), Toast.LENGTH_SHORT).show()
                        loadClips()
                    } else {
                        Toast.makeText(this, getString(R.string.review_delete_failed), Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(getString(R.string.btn_cancel), null)
                .show()
        }

        binding.btnPlayPause.setOnClickListener {
            if (clips.isEmpty()) return@setOnClickListener
            val player = exoPlayer ?: return@setOnClickListener
            if (player.isPlaying) {
                player.pause()
            } else {
                player.play()
            }
            updatePlayPauseLabel()
        }

        setupHoldFrameStep(binding.btnStepBack, -34)
        setupHoldFrameStep(binding.btnStepForward, 34)

        binding.btnPlaybackSpeed.setOnClickListener {
            speedIndex = (speedIndex + 1) % speedPresets.size
            val speed = speedPresets[speedIndex]
            binding.btnPlaybackSpeed.text = "${speed}x"
            exoPlayer?.setPlaybackSpeed(speed)
        }

        binding.btnImportVideo.setOnClickListener {
            importVideoLauncher.launch("video/*")
        }

        binding.btnAnalyzeClip.setOnClickListener {
            val clip = clips.getOrNull(selectedIndex) ?: return@setOnClickListener
            runAiAnalysis(clip)
        }

        binding.btnTrimOrSplit.setOnClickListener {
            val clip = clips.getOrNull(selectedIndex) ?: return@setOnClickListener
            exportTrimOrSplit(clip)
        }

        binding.btnShareClip.setOnClickListener {
            val clip = clips.getOrNull(selectedIndex) ?: return@setOnClickListener
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, clip.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, getString(R.string.share_chooser_title)))
        }

        listOf(
            binding.btnBack,
            binding.btnDeleteClip,
            binding.btnPlayPause,
            binding.btnPlaybackSpeed,
            binding.btnImportVideo,
            binding.btnAnalyzeClip,
            binding.btnTrimOrSplit,
            binding.btnShareClip
        ).forEach { it.bindSportTouchFeedback() }

        setupVideoFineScrubGesture()

        binding.seekVideo.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    scrubToMs(progress.toLong(), forceFinal = false)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = true
                exoPlayer?.let { player ->
                    if (player.isPlaying) {
                        player.pause()
                        updatePlayPauseLabel()
                    }
                }
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val finalMs = (seekBar?.progress ?: 0).toLong()
                scrubToMs(finalMs, forceFinal = true)
                isUserSeeking = false
            }
        })
    }

    private fun scrubToMs(targetMs: Long, forceFinal: Boolean = false) {
        val player = exoPlayer ?: return
        val dur = player.duration.takeIf { it > 0L } ?: 1L
        val clamped = targetMs.coerceIn(0L, dur)
        currentScrubPositionMs = clamped
        binding.seekVideo.progress = clamped.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        binding.analysisOverlay.setCurrentPositionMs(mapToAnalysisMs(clamped))
        updateTimeLabel(clamped, dur)
        val now = SystemClock.elapsedRealtime()
        val toDispatch = if (forceFinal) {
            seekCoalescer.flushFinal(clamped, now)
        } else {
            seekCoalescer.requestSeek(clamped, now)
        }
        if (toDispatch != null) {
            player.seekTo(toDispatch)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupVideoFineScrubGesture() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        binding.videoContainer.setOnTouchListener { v, event ->
            if (clips.isEmpty()) return@setOnTouchListener false
            val player = exoPlayer ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    jogTouchStartX = event.x
                    jogTouchStartY = event.y
                    jogStartVideoMs = if (player.isPlaying) {
                        player.currentPosition.coerceAtLeast(0L)
                    } else {
                        currentScrubPositionMs
                    }
                    isFineJogging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - jogTouchStartX
                    val dy = event.y - jogTouchStartY
                    if (!isFineJogging && abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                        isFineJogging = true
                        if (player.isPlaying) {
                            player.pause()
                            updatePlayPauseLabel()
                        }
                    }
                    if (isFineJogging) {
                        val width = v.width.coerceAtLeast(1).toFloat()
                        val deltaMs = ((dx / width) * 3000f).toLong()
                        scrubToMs(jogStartVideoMs + deltaMs, forceFinal = false)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isFineJogging) {
                        val width = v.width.coerceAtLeast(1).toFloat()
                        val dx = event.x - jogTouchStartX
                        val deltaMs = ((dx / width) * 3000f).toLong()
                        scrubToMs(jogStartVideoMs + deltaMs, forceFinal = true)
                        isFineJogging = false
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        if (player.isPlaying) {
                            player.pause()
                        } else {
                            currentScrubPositionMs = player.currentPosition.coerceAtLeast(0L)
                            player.play()
                        }
                        updatePlayPauseLabel()
                    }
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupHoldFrameStep(button: MaterialButton, deltaMs: Int) {
        button.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(80L).start()
                    stepByMs(deltaMs)
                    holdStepJob?.cancel()
                    holdStepJob = lifecycleScope.launch {
                        delay(300L)
                        while (isActive) {
                            stepByMs(deltaMs)
                            delay(75L)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    holdStepJob?.cancel()
                    holdStepJob = null
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        v.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun mapToAnalysisMs(playerPosMs: Long): Long {
        val analysis = currentAnalysis ?: return playerPosMs.coerceAtLeast(0L)
        val playerDur = exoPlayer?.duration?.takeIf { it > 0L } ?: analysis.durationMs
        return TimelineMapper.mapPlayerToAnalysisMs(playerPosMs, playerDur, analysis.durationMs)
    }

    private fun runAiAnalysis(clip: SavedClipItem) {
        analyzeJob?.cancel()
        binding.btnAnalyzeClip.isEnabled = false
        binding.tvAnalysisSummary.visibility = View.VISIBLE
        binding.tvAnalysisSummary.text = getString(R.string.analysis_progress_format, 0)

        analyzeJob = lifecycleScope.launch {
            val runEstimator = MlKitPoseEstimator()
            try {
                val result = OfflineVideoPoseRunner.analyzeVideo(
                    context = this@ClipReviewActivity,
                    uri = clip.uri,
                    displayName = clip.displayName,
                    poseEstimator = runEstimator,
                    onProgress = { pct ->
                        binding.tvAnalysisSummary.text = getString(R.string.analysis_progress_format, pct)
                    }
                )
                currentAnalysis = result
                binding.analysisOverlay.setAnalysis(result)
                binding.analysisOverlay.setCurrentPositionMs(mapToAnalysisMs(exoPlayer?.currentPosition ?: 0L))
                if (exoPlayer?.isPlaying == true) {
                    startVsyncOverlay()
                }

                val firstSwing = result.swings.firstOrNull()
                if (firstSwing != null) {
                    binding.tvAnalysisSummary.text = getString(
                        R.string.analysis_summary_format,
                        firstSwing.tempoRatio,
                        firstSwing.backswingSec,
                        firstSwing.downswingSec,
                        result.swings.size
                    )
                    binding.btnTrimOrSplit.text = getString(R.string.btn_split_swings_format, result.swings.size)
                } else {
                    binding.tvAnalysisSummary.text = getString(
                        R.string.analysis_no_swing_found,
                        result.frames.size,
                        result.validHandFrames,
                        result.peakHandSpeed,
                        result.peakExcursion,
                        result.peakVerticalLift
                    )
                    binding.btnTrimOrSplit.text = getString(R.string.btn_trim_clip)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(
                    this@ClipReviewActivity,
                    getString(R.string.analysis_failed_toast, e.message ?: ""),
                    Toast.LENGTH_SHORT
                ).show()
                binding.tvAnalysisSummary.visibility = View.GONE
            } finally {
                runEstimator.close()
                binding.btnAnalyzeClip.isEnabled = true
            }
        }
    }

    private fun exportTrimOrSplit(clip: SavedClipItem) {
        binding.btnTrimOrSplit.isEnabled = false
        val swings = currentAnalysis?.swings.orEmpty()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

        lifecycleScope.launch {
            try {
                if (swings.isNotEmpty()) {
                    for ((idx, seg) in swings.withIndex()) {
                        val outName = "SPLIT_${stamp}_${idx + 1}.mp4"
                        Mp4ClipTrimmer.trimToGallery(
                            context = this@ClipReviewActivity,
                            sourceUri = clip.uri,
                            startMs = seg.trimStartMs,
                            endMs = seg.trimEndMs,
                            outputFileName = outName
                        )
                    }
                    Toast.makeText(
                        this@ClipReviewActivity,
                        getString(R.string.split_saved_toast, swings.size),
                        Toast.LENGTH_SHORT
                    ).show()
                    loadClips()
                } else {
                    val dur = exoPlayer?.duration?.takeIf { it > 0L } ?: clip.durationMs.coerceAtLeast(1000L)
                    val cur = (exoPlayer?.currentPosition ?: 0L).coerceAtLeast(0L)
                    val startMs = (cur - 2000L).coerceAtLeast(0L)
                    val endMs = (cur + 2000L).coerceAtMost(dur)
                    val outName = "TRIM_${stamp}.mp4"
                    val res = Mp4ClipTrimmer.trimToGallery(
                        context = this@ClipReviewActivity,
                        sourceUri = clip.uri,
                        startMs = startMs,
                        endMs = endMs,
                        outputFileName = outName
                    )
                    Toast.makeText(
                        this@ClipReviewActivity,
                        getString(R.string.trim_saved_toast, res.fileName),
                        Toast.LENGTH_SHORT
                    ).show()
                    loadClips()
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@ClipReviewActivity,
                    getString(R.string.trim_failed_toast, e.message ?: ""),
                    Toast.LENGTH_SHORT
                ).show()
            } finally {
                binding.btnTrimOrSplit.isEnabled = true
            }
        }
    }

    private fun loadClips(selectImported: Boolean = false) {
        val galleryClips = ClipRepository.queryClips(this)
        val combined = mutableListOf<SavedClipItem>()
        importedClip?.let { combined.add(it) }
        combined.addAll(galleryClips)
        clips = combined
        binding.clipListContainer.removeAllViews()

        if (clips.isEmpty()) {
            stopVsyncOverlay()
            selectedIndex = -1
            currentAnalysis = null
            binding.analysisOverlay.setAnalysis(null)
            binding.tvAnalysisSummary.visibility = View.GONE
            exoPlayer?.let {
                it.stop()
                it.clearMediaItems()
            }
            binding.playerView.visibility = View.GONE
            binding.tvEmptyClips.visibility = View.VISIBLE
            binding.tvClipTitle.text = getString(R.string.review_title_empty)
            binding.btnDeleteClip.isEnabled = false
            binding.btnAnalyzeClip.isEnabled = false
            binding.btnTrimOrSplit.isEnabled = false
            binding.btnShareClip.isEnabled = false
            binding.seekVideo.progress = 0
            binding.tvVideoTime.text = "0.0s / 0.0s"
            return
        }

        binding.playerView.visibility = View.VISIBLE
        binding.tvEmptyClips.visibility = View.GONE
        binding.btnDeleteClip.isEnabled = true
        binding.btnAnalyzeClip.isEnabled = true
        binding.btnTrimOrSplit.isEnabled = true
        binding.btnShareClip.isEnabled = true

        clips.forEachIndexed { index, item ->
            val tagLabel = when (item.tag) {
                "SHOT" -> getString(R.string.tag_shot_short)
                "PRACTICE" -> getString(R.string.tag_practice_short)
                "IMPORTED" -> getString(R.string.tag_imported_short)
                else -> getString(R.string.tag_manual_short)
            }
            val durSec = item.durationMs / 1000.0
            val chipLabel = if (item.tag == "IMPORTED") {
                tagLabel
            } else {
                String.format("#%d %s (%.1fs)", index + 1, tagLabel, durSec)
            }
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = chipLabel
                textSize = 11f
                cornerRadius = (20 * resources.displayMetrics.density).toInt()
                setPadding(24, 8, 24, 8)
                minHeight = 0
                minimumHeight = 0
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = 10
                layoutParams = lp
                bindSportTouchFeedback()
                setOnClickListener { selectClip(index) }
            }
            binding.clipListContainer.addView(btn)
        }

        selectClip(if (selectImported && importedClip != null) 0 else 0)
    }

    private fun selectClip(index: Int) {
        val clip = clips.getOrNull(index) ?: return
        selectedIndex = index
        binding.tvClipTitle.text = clip.displayName
        stopVsyncOverlay()
        currentAnalysis = null
        analyzeJob?.cancel()
        holdStepJob?.cancel()
        seekCoalescer.reset()
        currentScrubPositionMs = 0L
        binding.analysisOverlay.setAnalysis(null)
        binding.tvAnalysisSummary.visibility = View.GONE
        binding.btnTrimOrSplit.text = getString(R.string.btn_trim_clip)
        binding.seekVideo.progress = 0
        videoWidth = 0
        videoHeight = 0
        videoPixelRatio = 1f
        highlightSelectedChip()

        exoPlayer?.let { player ->
            player.setMediaItem(MediaItem.fromUri(clip.uri))
            player.setPlaybackSpeed(speedPresets[speedIndex])
            player.prepare()
            player.playWhenReady = true
        }
    }

    private fun highlightSelectedChip() {
        val count = binding.clipListContainer.childCount
        for (i in 0 until count) {
            val btn = binding.clipListContainer.getChildAt(i) as? MaterialButton ?: continue
            val item = clips.getOrNull(i) ?: continue
            val isSelected = i == selectedIndex
            val tagColor = when (item.tag) {
                "SHOT" -> ContextCompat.getColor(this, R.color.accent_green)
                "PRACTICE" -> ContextCompat.getColor(this, R.color.accent_cyan)
                "IMPORTED" -> ContextCompat.getColor(this, R.color.text_primary)
                else -> ContextCompat.getColor(this, R.color.accent_amber)
            }
            btn.setTextColor(if (isSelected) tagColor else ContextCompat.getColor(this, R.color.text_secondary))
            btn.setStrokeColorResource(if (isSelected) R.color.hud_stroke_active else R.color.hud_stroke)
            btn.backgroundTintList = ContextCompat.getColorStateList(
                this,
                if (isSelected) R.color.hud_chip_active else R.color.hud_chip
            )
        }
    }

    private fun stepByMs(deltaMs: Int) {
        val player = exoPlayer ?: return
        if (clips.isEmpty()) return
        val base = if (player.isPlaying) {
            player.pause()
            updatePlayPauseLabel()
            player.currentPosition.coerceAtLeast(0L)
        } else {
            currentScrubPositionMs
        }
        scrubToMs(base + deltaMs.toLong(), forceFinal = true)
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = lifecycleScope.launch {
            while (isActive) {
                val player = exoPlayer
                if (player != null && binding.playerView.visibility == View.VISIBLE) {
                    if (isUserSeeking || isFineJogging) {
                        seekCoalescer.pollWatchdog(
                            isPlayerReady = (player.playbackState == Player.STATE_READY),
                            nowElapsedMs = SystemClock.elapsedRealtime()
                        )?.let { nextMs ->
                            player.seekTo(nextMs)
                        }
                    } else if (player.isPlaying) {
                        val pos = player.currentPosition.coerceAtLeast(0L)
                        val dur = player.duration.takeIf { it > 0L } ?: 1L
                        currentScrubPositionMs = pos
                        binding.seekVideo.max = dur.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        binding.seekVideo.progress = pos.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        binding.analysisOverlay.setCurrentPositionMs(mapToAnalysisMs(pos))
                        updateTimeLabel(pos, dur)
                    } else {
                        seekCoalescer.pollWatchdog(
                            isPlayerReady = (player.playbackState == Player.STATE_READY),
                            nowElapsedMs = SystemClock.elapsedRealtime()
                        )?.let { nextMs ->
                            player.seekTo(nextMs)
                        }
                    }
                }
                delay(33L)
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment ?: "imported_video.mp4"
    }

    private fun updateTimeLabel(posMs: Long, durMs: Long) {
        binding.tvVideoTime.text = String.format("%.2fs / %.1fs", posMs / 1000.0, durMs / 1000.0)
    }

    private fun updatePlayPauseLabel() {
        binding.btnPlayPause.text = getString(
            if (exoPlayer?.isPlaying == true) R.string.btn_pause else R.string.btn_play
        )
    }
}
