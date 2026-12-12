package com.swings.lab.video

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.nio.ByteBuffer

object GalleryMediaStoreSaver {

    fun saveMp4(
        context: Context,
        outputFormat: MediaFormat,
        packets: List<EncodedPacket>,
        scaledPtsUs: LongArray,
        fileName: String,
        orientationDegrees: Int
    ): Uri {
        require(packets.isNotEmpty() && packets.size == scaledPtsUs.size) {
            "Clip packets and timestamps must be non-empty and equal in size"
        }

        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/SwingsTest")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = resolver.insert(collection, values)
            ?: throw IllegalStateException("MediaStore insert returned null")

        try {
            resolver.openFileDescriptor(itemUri, "rw")?.use { pfd ->
                var muxer: MediaMuxer? = null
                var muxerStarted = false
                try {
                    val localMuxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply {
                        setOrientationHint(orientationDegrees)
                    }
                    muxer = localMuxer
                    val trackIndex = localMuxer.addTrack(outputFormat)
                    localMuxer.start()
                    muxerStarted = true

                    val bufferInfo = MediaCodec.BufferInfo()
                    for (i in packets.indices) {
                        val pkt = packets[i]
                        val byteBuffer = ByteBuffer.wrap(pkt.data)
                        bufferInfo.set(
                            0,
                            pkt.data.size,
                            scaledPtsUs[i],
                            if (pkt.isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        )
                        localMuxer.writeSampleData(trackIndex, byteBuffer, bufferInfo)
                    }
                } finally {
                    // Must stop and release muxer BEFORE ParcelFileDescriptor closes so MP4 moov atom is flushed
                    if (muxerStarted) {
                        muxer?.stop()
                    }
                    runCatching { muxer?.release() }
                }
            } ?: throw IllegalStateException("Failed to open ParcelFileDescriptor for $itemUri")

            val doneValues = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            resolver.update(itemUri, doneValues, null, null)
            return itemUri
        } catch (t: Throwable) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw t
        }
    }
}
