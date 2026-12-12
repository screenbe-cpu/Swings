package com.swings.lab

import android.media.MediaPlayer
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.swings.lab.databinding.ActivityClipReviewBinding
import com.swings.lab.video.ClipRepository
import com.swings.lab.video.SavedClipItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ClipReviewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityClipReviewBinding
    private var clips: List<SavedClipItem> = emptyList()
    private var selectedIndex: Int = -1
    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null
    private var isUserSeeking: Boolean = false

    private val speedPresets = listOf(1.0f, 0.5f, 0.25f)
    private var speedIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityClipReviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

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
        mediaPlayer = null
        binding.videoPlayer.stopPlayback()
        super.onDestroy()
    }

    private fun setupControls() {
        binding.btnBack.setOnClickListener { finish() }

        binding.btnDeleteClip.setOnClickListener {
            val clip = clips.getOrNull(selectedIndex) ?: return@setOnClickListener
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

    private fun loadClips() {
        clips = ClipRepository.queryClips(this)
        binding.clipListContainer.removeAllViews()

        if (clips.isEmpty()) {
            selectedIndex = -1
            binding.videoPlayer.stopPlayback()
            binding.videoPlayer.visibility = View.GONE
            binding.tvEmptyClips.visibility = View.VISIBLE
            binding.tvClipTitle.text = getString(R.string.review_title_empty)
            binding.btnDeleteClip.isEnabled = false
            binding.seekVideo.progress = 0
            binding.tvVideoTime.text = "0.0s / 0.0s"
            return
        }

        binding.videoPlayer.visibility = View.VISIBLE
        binding.tvEmptyClips.visibility = View.GONE
        binding.btnDeleteClip.isEnabled = true

        clips.forEachIndexed { index, item ->
            val tagLabel = when (item.tag) {
                "SHOT" -> getString(R.string.tag_shot_short)
                "PRACTICE" -> getString(R.string.tag_practice_short)
                else -> getString(R.string.tag_manual_short)
            }
            val durSec = item.durationMs / 1000.0
            val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = String.format("#%d %s (%.1fs)", index + 1, tagLabel, durSec)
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

        selectClip(0)
    }

    private fun selectClip(index: Int) {
        val clip = clips.getOrNull(index) ?: return
        selectedIndex = index
        binding.tvClipTitle.text = clip.displayName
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
                    updateTimeLabel(pos, dur)
                }
                delay(80L)
            }
        }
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
