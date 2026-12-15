package com.swings.lab

import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.swings.lab.analysis.ClipAnalysisResult
import com.swings.lab.analysis.OfflineVideoPoseRunner
import com.swings.lab.databinding.ActivityClipReviewBinding
import com.swings.lab.detection.MlKitPoseEstimator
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

class ClipReviewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityClipReviewBinding
    private var clips: List<SavedClipItem> = emptyList()
    private var importedClip: SavedClipItem? = null
    private var selectedIndex: Int = -1
    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null
    private var analyzeJob: Job? = null
    private var isUserSeeking: Boolean = false

    private lateinit var poseEstimator: MlKitPoseEstimator
    private var currentAnalysis: ClipAnalysisResult? = null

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

        poseEstimator = MlKitPoseEstimator()
        setupOverlaySync()
        setupControls()
        loadClips()
    }

    override fun onPause() {
        super.onPause()
        progressJob?.cancel()
        if (binding.videoPlayer.isPlaying) {
            binding.videoPlayer.pause()
            updatePlayPauseLabel()
        }
    }

    override fun onDestroy() {
        progressJob?.cancel()
        analyzeJob?.cancel()
        poseEstimator.close()
        mediaPlayer = null
        binding.videoPlayer.stopPlayback()
        super.onDestroy()
    }

    private fun setupOverlaySync() {
        binding.videoPlayer.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val w = right - left
            val h = bottom - top
            if (w > 0 && h > 0) {
                val lp = binding.analysisOverlay.layoutParams
                if (lp.width != w || lp.height != h) {
                    lp.width = w
                    lp.height = h
                    binding.analysisOverlay.layoutParams = lp
                }
            }
        }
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
            if (binding.videoPlayer.isPlaying) {
                binding.videoPlayer.pause()
            } else {
                binding.videoPlayer.start()
            }
            updatePlayPauseLabel()
        }

        binding.btnStepBack.setOnClickListener { stepByMs(-100) }
        binding.btnStepForward.setOnClickListener { stepByMs(100) }

        binding.btnPlaybackSpeed.setOnClickListener {
            speedIndex = (speedIndex + 1) % speedPresets.size
            val speed = speedPresets[speedIndex]
            binding.btnPlaybackSpeed.text = "${speed}x"
            mediaPlayer?.let { mp ->
                runCatching {
                    val wasPlaying = binding.videoPlayer.isPlaying
                    mp.playbackParams = mp.playbackParams.setSpeed(speed)
                    if (!wasPlaying) binding.videoPlayer.pause()
                }
            }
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

        binding.seekVideo.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    seekPrecise(progress)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = false
            }
        })

        binding.videoPlayer.setOnPreparedListener { mp ->
            mediaPlayer = mp
            mp.isLooping = true
            val speed = speedPresets[speedIndex]
            runCatching {
                mp.playbackParams = mp.playbackParams.setSpeed(speed)
            }
            val duration = mp.duration.coerceAtLeast(1)
            binding.seekVideo.max = duration
            binding.videoPlayer.start()
            updatePlayPauseLabel()
            startProgressLoop()
        }
    }

    private fun runAiAnalysis(clip: SavedClipItem) {
        analyzeJob?.cancel()
        binding.btnAnalyzeClip.isEnabled = false
        binding.tvAnalysisSummary.visibility = View.VISIBLE
        binding.tvAnalysisSummary.text = getString(R.string.analysis_progress_format, 0)

        analyzeJob = lifecycleScope.launch {
            try {
                val result = OfflineVideoPoseRunner.analyzeVideo(
                    context = this@ClipReviewActivity,
                    uri = clip.uri,
                    displayName = clip.displayName,
                    poseEstimator = poseEstimator,
                    onProgress = { pct ->
                        binding.tvAnalysisSummary.text = getString(R.string.analysis_progress_format, pct)
                    }
                )
                currentAnalysis = result
                binding.analysisOverlay.setAnalysis(result)
                binding.analysisOverlay.setCurrentPositionMs(binding.videoPlayer.currentPosition.toLong())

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
                    binding.tvAnalysisSummary.text = getString(R.string.analysis_no_swing_found, result.frames.size)
                    binding.btnTrimOrSplit.text = getString(R.string.btn_trim_clip)
                }
            } catch (e: Exception) {
                Toast.makeText(
                    this@ClipReviewActivity,
                    getString(R.string.analysis_failed_toast, e.message ?: ""),
                    Toast.LENGTH_SHORT
                ).show()
                binding.tvAnalysisSummary.visibility = View.GONE
            } finally {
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
                    val dur = binding.videoPlayer.duration.toLong().coerceAtLeast(1000L)
                    val cur = binding.videoPlayer.currentPosition.toLong()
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
            selectedIndex = -1
            currentAnalysis = null
            binding.analysisOverlay.setAnalysis(null)
            binding.tvAnalysisSummary.visibility = View.GONE
            binding.videoPlayer.stopPlayback()
            binding.videoPlayer.visibility = View.GONE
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

        binding.videoPlayer.visibility = View.VISIBLE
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
                setPadding(18, 6, 18, 6)
                minHeight = 0
                minimumHeight = 0
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = 10
                layoutParams = lp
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
        currentAnalysis = null
        analyzeJob?.cancel()
        binding.analysisOverlay.setAnalysis(null)
        binding.tvAnalysisSummary.visibility = View.GONE
        binding.btnTrimOrSplit.text = getString(R.string.btn_trim_clip)
        highlightSelectedChip()

        mediaPlayer = null
        binding.videoPlayer.setVideoURI(clip.uri)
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
            btn.setStrokeColorResource(if (isSelected) R.color.accent_green else R.color.hud_stroke)
        }
    }

    private fun stepByMs(deltaMs: Int) {
        if (clips.isEmpty()) return
        if (binding.videoPlayer.isPlaying) {
            binding.videoPlayer.pause()
            updatePlayPauseLabel()
        }
        val dur = binding.videoPlayer.duration.coerceAtLeast(1)
        val target = (binding.videoPlayer.currentPosition + deltaMs).coerceIn(0, dur)
        seekPrecise(target)
    }

    private fun seekPrecise(targetMs: Int) {
        val mp = mediaPlayer
        if (mp != null) {
            runCatching {
                mp.seekTo(targetMs.toLong(), MediaPlayer.SEEK_CLOSEST)
            }.onFailure {
                binding.videoPlayer.seekTo(targetMs)
            }
        } else {
            binding.videoPlayer.seekTo(targetMs)
        }
        binding.seekVideo.progress = targetMs
        binding.analysisOverlay.setCurrentPositionMs(targetMs.toLong())
        updateTimeLabel(targetMs, binding.videoPlayer.duration.coerceAtLeast(1))
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = lifecycleScope.launch {
            while (isActive) {
                if (!isUserSeeking && binding.videoPlayer.visibility == View.VISIBLE) {
                    val pos = binding.videoPlayer.currentPosition.coerceAtLeast(0)
                    val dur = binding.videoPlayer.duration.coerceAtLeast(1)
                    binding.seekVideo.progress = pos
                    binding.analysisOverlay.setCurrentPositionMs(pos.toLong())
                    updateTimeLabel(pos, dur)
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

    private fun updateTimeLabel(posMs: Int, durMs: Int) {
        binding.tvVideoTime.text = String.format("%.1fs / %.1fs", posMs / 1000.0, durMs / 1000.0)
    }

    private fun updatePlayPauseLabel() {
        binding.btnPlayPause.text = getString(
            if (binding.videoPlayer.isPlaying) R.string.btn_pause else R.string.btn_play
        )
    }
}
