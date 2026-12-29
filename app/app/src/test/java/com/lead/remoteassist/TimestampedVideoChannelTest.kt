package com.lead.remoteassist

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class TimestampedVideoChannelTest {
    @Test fun fragmentsPreserveFrameBytesAndIdentityAtBoundaries() {
        for (size in listOf(19, VIDEO_FRAGMENT_BYTES - 12, VIDEO_FRAGMENT_BYTES - 11, MAX_VIDEO_FRAME_BYTES)) {
            val packet = ByteArray(size) { (it % 251).toByte() }
            ByteBuffer.wrap(packet).putInt(2, -1)
            val restored = ByteArray(size)
            var offset = 0
            for (fragment in videoFragments(packet)) {
                assertTrue(fragment.remaining() <= VIDEO_FRAGMENT_BYTES)
                assertEquals(-1, fragment.int)
                assertEquals(size, fragment.int)
                assertEquals(offset, fragment.int)
                val length = fragment.remaining()
                fragment.get(restored, offset, length)
                offset += length
            }
            assertEquals(size, offset)
            assertArrayEquals(packet, restored)
        }
    }

    @Test fun incompleteFrameIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { videoFragments(ByteArray(18)) }
    }

    @Test fun oversizedFrameIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { videoFragments(ByteArray(MAX_VIDEO_FRAME_BYTES + 1)) }
    }
}
