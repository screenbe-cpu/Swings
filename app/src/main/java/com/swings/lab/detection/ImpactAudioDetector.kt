package com.swings.lab.detection

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlin.math.abs
import kotlin.math.sqrt

data class AudioImpactEvent(
    val timestampMs: Long,
    val score: Float
)

data class AudioProcessResult(
    val score: Float,
    val event: AudioImpactEvent?
)

class ImpactAudioProcessor(
    private val minRecordScore: Float = 12f,
    private val debounceMs: Long = 220L
) {
    private var noiseFloor: Double = 80.0
    private var lastEventMs: Long = -10_000L

    fun processChunk(samples: ShortArray, count: Int, timestampMs: Long): AudioProcessResult {
        if (count < 2) return AudioProcessResult(0f, null)

        var diffPeak = 0
        var diffSqSum = 0.0
        var prev = samples[0].toInt()
        for (i in 1 until count) {
            val cur = samples[i].toInt()
            val diff = abs(cur - prev)
            if (diff > diffPeak) diffPeak = diff
            diffSqSum += diff.toDouble() * diff.toDouble()
            prev = cur
        }

        val rmsDiff = sqrt(diffSqSum / (count - 1).toDouble())
        val currentFloor = noiseFloor.coerceAtLeast(180.0)
        val crestRatio = diffPeak.toDouble() / currentFloor
        val levelFactor = (diffPeak.toDouble() / 20_000.0).coerceIn(0.0, 1.0)
        val score = ((crestRatio - 2.0) * 6.0 * (0.15 + 0.85 * levelFactor))
            .toFloat()
            .coerceIn(0f, 100f)

        // Update noise floor after scoring so transient spikes don't suppress themselves
        val clampedRms = rmsDiff.coerceAtMost(currentFloor * 3.0)
        noiseFloor = noiseFloor * 0.92 + clampedRms * 0.08

        var event: AudioImpactEvent? = null
        if (score >= minRecordScore && (timestampMs - lastEventMs) >= debounceMs) {
            lastEventMs = timestampMs
            event = AudioImpactEvent(timestampMs = timestampMs, score = score)
        }

        return AudioProcessResult(score = score, event = event)
    }
}

class ImpactAudioRecorder(
    private val onLiveScore: (Float) -> Unit
) {
    companion object {
        private const val TAG = "ImpactAudioRecorder"
        private const val SAMPLE_RATE = 44100
        private const val HISTORY_RETENTION_MS = 6000L
    }

    private val processor = ImpactAudioProcessor()
    private val historyLock = Any()
    private val impactHistory = ArrayDeque<AudioImpactEvent>()

    private var audioRecord: AudioRecord? = null
    private var workerThread: Thread? = null

    @Volatile
    private var isRunning: Boolean = false

    @SuppressLint("MissingPermission")
    fun start() {
        stop()
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(2048)

        val chunkSize = 1024 // ~23ms per chunk at 44.1kHz
        val record = createBestAudioRecord(minBuf * 2) ?: run {
            Log.e(TAG, "Unable to initialize AudioRecord")
            return
        }

        audioRecord = record
        isRunning = true
        record.startRecording()

        workerThread = Thread({
            val buf = ShortArray(chunkSize)
            var lastUiDispatchMs = 0L
            var peakDisplayScore = 0f

            while (isRunning) {
                val read = record.read(buf, 0, buf.size)
                if (read > 1) {
                    val nowMs = System.currentTimeMillis()
                    val result = processor.processChunk(buf, read, nowMs)
                    if (result.event != null) {
                        synchronized(historyLock) {
                            impactHistory.addLast(result.event)
                            while (impactHistory.isNotEmpty() &&
                                (nowMs - impactHistory.first().timestampMs) > HISTORY_RETENTION_MS
                            ) {
                                impactHistory.removeFirst()
                            }
                        }
                    }

                    if (result.score > peakDisplayScore) {
                        peakDisplayScore = result.score
                    }
                    if (nowMs - lastUiDispatchMs >= 70L) {
                        lastUiDispatchMs = nowMs
                        onLiveScore(peakDisplayScore)
                        peakDisplayScore *= 0.55f
                    }
                }
            }
        }, "ImpactAudioThread").apply { start() }
    }

    fun recentImpactsSnapshot(): List<AudioImpactEvent> = synchronized(historyLock) {
        impactHistory.toList()
    }

    fun stop() {
        isRunning = false
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            workerThread?.join(400)
        } catch (_: InterruptedException) {
        }
        workerThread = null

        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null

        synchronized(historyLock) {
            impactHistory.clear()
        }
    }

    @SuppressLint("MissingPermission")
    private fun createBestAudioRecord(bufferSize: Int): AudioRecord? {
        val sources = listOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            try {
                val candidate = AudioRecord(
                    source,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    return candidate
                }
                candidate.release()
            } catch (e: Exception) {
                Log.w(TAG, "AudioSource $source unavailable", e)
            }
        }
        return null
    }
}
