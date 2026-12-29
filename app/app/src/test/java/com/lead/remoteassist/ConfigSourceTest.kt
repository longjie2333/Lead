package com.lead.remoteassist

import java.nio.charset.CharacterCodingException
import org.junit.Assert.*
import org.junit.Test

class ConfigSourceTest {
    @Test fun strictUtf8AndBom() {
        assertEquals("{}", readConfig("\uFEFF{}".byteInputStream()))
        assertThrows(CharacterCodingException::class.java) { readConfig(byteArrayOf(0xc3.toByte(), 0x28).inputStream()) }
    }

    @Test fun characterAndByteLimits() {
        assertEquals(16384, readConfig("中".repeat(16384).byteInputStream()).length)
        assertThrows(IllegalArgumentException::class.java) { readConfig("a".repeat(16385).byteInputStream()) }
        assertThrows(IllegalArgumentException::class.java) { readConfig(ByteArray(65537).inputStream()) }
    }

    @Test fun deadlineChecksSurroundReadsAndCloseTheStream() {
        var closed = false
        var checkpoints = 0
        val input = object : java.io.ByteArrayInputStream("{}".toByteArray()) {
            override fun close() { closed = true; super.close() }
        }
        assertThrows(IllegalStateException::class.java) {
            readConfig(input) { if (++checkpoints == 2) error("deadline") }
        }
        assertTrue(closed)
    }

    @Test fun sourceRequiresHttpsAndRejectsEmbeddedCredentials() {
        assertNotNull(configUri("https://config.example.com/lead.json"))
        assertNull(configUri("http://config.example.com/lead.json"))
        assertNull(configUri("https://user:password@config.example.com/lead.json"))
        assertNull(configUri("https://config.example.com/lead.json#fragment"))
    }
}
