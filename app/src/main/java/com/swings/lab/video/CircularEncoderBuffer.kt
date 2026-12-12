package com.swings.lab.video

data class EncodedPacket(
    val data: ByteArray,
    val ptsUs: Long,
    val isKeyFrame: Boolean
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EncodedPacket) return false
        return ptsUs == other.ptsUs && isKeyFrame == other.isKeyFrame && data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var result = data.contentHashCode()
        result = 31 * result + ptsUs.hashCode()
        result = 31 * result + isKeyFrame.hashCode()
        return result
    }
}

class CircularEncoderBuffer(
    private val maxDurationUs: Long = 6_500_000L,
    private val maxBytes: Long = 24L * 1024L * 1024L
) {
    private val packets = ArrayDeque<EncodedPacket>()
    private var totalBytes: Long = 0L

    @Synchronized
    fun push(packet: EncodedPacket) {
        packets.addLast(packet)
        totalBytes += packet.data.size.toLong()
        evictOldPackets(packet.ptsUs)
    }

    @Synchronized
    fun clear() {
        packets.clear()
        totalBytes = 0L
    }

    @Synchronized
    fun latestPtsUs(): Long = packets.lastOrNull()?.ptsUs ?: 0L

    @Synchronized
    fun bufferDurationSec(): Double {
        if (packets.size < 2) return 0.0
        val spanUs = (packets.last().ptsUs - packets.first().ptsUs).coerceAtLeast(0L)
        return spanUs / 1_000_000.0
    }

    @Synchronized
    fun packetCount(): Int = packets.size

    @Synchronized
    fun totalBytes(): Long = totalBytes

    @Synchronized
    fun extractClip(startTargetUs: Long, endTargetUs: Long): List<EncodedPacket> {
        if (packets.isEmpty()) return emptyList()

        val list = packets.toList()
        var startKeyIndex = -1
        for (i in list.indices) {
            val pkt = list[i]
            if (pkt.isKeyFrame && pkt.ptsUs <= startTargetUs) {
                startKeyIndex = i
            }
        }
        if (startKeyIndex == -1) {
            // Fallback to earliest keyframe within the requested end window
            startKeyIndex = list.indexOfFirst { it.isKeyFrame && it.ptsUs <= endTargetUs }
        }
        if (startKeyIndex == -1) return emptyList()

        val clip = mutableListOf<EncodedPacket>()
        for (i in startKeyIndex until list.size) {
            val pkt = list[i]
            if (pkt.ptsUs > endTargetUs) break
            clip.add(pkt)
        }
        return clip
    }

    private fun evictOldPackets(newestPtsUs: Long) {
        while (packets.size > 1) {
            val oldest = packets.first()
            val overDuration = (newestPtsUs - oldest.ptsUs) > maxDurationUs
            val overMemory = totalBytes > maxBytes
            if (!overDuration && !overMemory) break
            packets.removeFirst()
            totalBytes -= oldest.data.size.toLong()
        }
    }

    companion object {
        fun computeScaledPtsUs(packets: List<EncodedPacket>, slowFactor: Double): LongArray {
            if (packets.isEmpty()) return LongArray(0)
            val factor = if (slowFactor <= 0.0) 1.0 else slowFactor
            val basePts = packets[0].ptsUs
            val result = LongArray(packets.size)
            result[0] = 0L
            for (i in 1 until packets.size) {
                val rawDelta = (packets[i].ptsUs - basePts).coerceAtLeast(0L)
                val scaled = (rawDelta * factor).toLong()
                result[i] = maxOf(scaled, result[i - 1] + 1L)
            }
            return result
        }
    }
}
