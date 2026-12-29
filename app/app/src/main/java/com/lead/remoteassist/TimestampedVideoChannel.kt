package com.lead.remoteassist

import org.webrtc.DataChannel
import java.nio.ByteBuffer

internal const val MAX_VIDEO_FRAME_BYTES = 2 * 1024 * 1024
internal const val VIDEO_FRAGMENT_BYTES = 16 * 1024

/** A reliable ordered channel carries one bounded frame at a time in small SCTP messages. */
internal class TimestampedVideoChannel(private val channel: DataChannel) {
    private var closed = false

    @Synchronized
    fun send(packet: ByteArray): Boolean {
        if (closed || channel.state() != DataChannel.State.OPEN || packet.size !in 19..MAX_VIDEO_FRAME_BYTES) return false
        // Reserve room for the entire frame before sending its first fragment.
        if (channel.bufferedAmount() + packet.size > MAX_VIDEO_FRAME_BYTES) return false
        for (fragment in videoFragments(packet)) {
            if (!channel.send(DataChannel.Buffer(fragment, true))) return false
        }
        return true
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        releaseSafely("video channel observer") { channel.unregisterObserver() }
        releaseSafely("close video channel") { channel.close() }
        releaseSafely("dispose video channel") { channel.dispose() }
    }
}

internal fun videoFragments(packet: ByteArray): Sequence<ByteBuffer> {
    require(packet.size in 19..MAX_VIDEO_FRAME_BYTES)
    val sequence = ByteBuffer.wrap(packet).getInt(2)
    return sequence {
        var offset = 0
        while (offset < packet.size) {
            val length = minOf(VIDEO_FRAGMENT_BYTES - 12, packet.size - offset)
            val fragment = ByteBuffer.allocate(12 + length)
                .putInt(sequence).putInt(packet.size).putInt(offset).put(packet, offset, length)
            fragment.flip()
            yield(fragment)
            offset += length
        }
    }
}
