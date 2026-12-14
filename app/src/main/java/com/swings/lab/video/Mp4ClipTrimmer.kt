package com.swings.lab.video

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

data class TrimmedClipResult(
    val uri: Uri,
    val fileName: String,
    val durationMs: Long
)

object Mp4ClipTrimmer {

    suspend fun trimToGallery(
        context: Context,
        sourceUri: Uri,
        startMs: Long,
        endMs: Long,
        outputFileName: String
    ): TrimmedClipResult = withContext(Dispatchers.IO) {
        require(endMs > startMs) { "endMs must be greater than startMs" }

        val rotation = readVideoRotation(context, sourceUri)
        val extractor = MediaExtractor()
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, outputFileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/SwingsTest")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = resolver.insert(collection, values)
            ?: throw IllegalStateException("MediaStore insert returned null")

        var writtenDurationUs = 0L
        try {
            extractor.setDataSource(context, sourceUri, null)

            val trackMap = mutableMapOf<Int, Int>()
            val lastPtsByTrack = mutableMapOf<Int, Long>()
            var videoSourceTrack = -1
            var maxBufferSize = 1024 * 1024

            resolver.openFileDescriptor(itemUri, "rw")?.use { pfd ->
                var muxer: MediaMuxer? = null
                var muxerStarted = false
                try {
                    val localMuxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply {
                        setOrientationHint(rotation)
                    }
                    muxer = localMuxer

                    for (i in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(i)
                        val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                            extractor.selectTrack(i)
                            val dstTrack = localMuxer.addTrack(format)
                            trackMap[i] = dstTrack
                            lastPtsByTrack[dstTrack] = -1L
                            if (mime.startsWith("video/") && videoSourceTrack < 0) {
                                videoSourceTrack = i
                            }
                            if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                                maxBufferSize = maxOf(maxBufferSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                            }
                        }
                    }

                    if (trackMap.isEmpty()) {
                        throw IllegalStateException("No video/audio tracks found")
                    }

                    localMuxer.start()
                    muxerStarted = true

                    val startUs = startMs * 1000L
                    val endUs = endMs * 1000L
                    extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    val basePtsUs = extractor.sampleTime.coerceAtLeast(0L)

                    val buffer = ByteBuffer.allocate(maxBufferSize)
                    val info = MediaCodec.BufferInfo()

                    while (true) {
                        buffer.clear()
                        val sampleSize = extractor.readSampleData(buffer, 0)
                        if (sampleSize < 0) break

                        val samplePtsUs = extractor.sampleTime
                        val srcTrack = extractor.sampleTrackIndex
                        if (samplePtsUs > endUs && (srcTrack == videoSourceTrack || videoSourceTrack < 0)) {
                            break
                        }

                        val dstTrack = trackMap[srcTrack]
                        if (dstTrack != null && samplePtsUs >= basePtsUs && samplePtsUs <= endUs) {
                            val relPts = (samplePtsUs - basePtsUs).coerceAtLeast(0L)
                            val prevPts = lastPtsByTrack[dstTrack] ?: -1L
                            val monoPts = if (relPts <= prevPts) prevPts + 1L else relPts

                            val sampleFlags = extractor.sampleFlags
                            val codecFlags = if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                                MediaCodec.BUFFER_FLAG_KEY_FRAME
                            } else {
                                0
                            }
                            info.set(0, sampleSize, monoPts, codecFlags)
                            buffer.position(0)
                            buffer.limit(sampleSize)
                            localMuxer.writeSampleData(dstTrack, buffer, info)
                            lastPtsByTrack[dstTrack] = monoPts
                            if (srcTrack == videoSourceTrack || videoSourceTrack < 0) {
                                writtenDurationUs = maxOf(writtenDurationUs, monoPts)
                            }
                        }
                        extractor.advance()
                    }
                } finally {
                    if (muxerStarted) {
                        muxer?.stop()
                    }
                    runCatching { muxer?.release() }
                }
            } ?: throw IllegalStateException("Failed to open output descriptor")

            if (writtenDurationUs <= 0L) {
                throw IllegalStateException("선택 구간에 영상 프레임이 없습니다")
            }

            val doneValues = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            resolver.update(itemUri, doneValues, null, null)

            TrimmedClipResult(
                uri = itemUri,
                fileName = outputFileName,
                durationMs = writtenDurationUs / 1000L
            )
        } catch (t: Throwable) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw t
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun readVideoRotation(context: Context, uri: Uri): Int {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        } catch (_: Exception) {
            0
        } finally {
            runCatching { retriever.release() }
        }
    }
}
