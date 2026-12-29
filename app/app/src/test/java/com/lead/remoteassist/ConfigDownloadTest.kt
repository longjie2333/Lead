package com.lead.remoteassist

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.security.cert.Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import javax.net.ssl.HttpsURLConnection
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ConfigDownloadTest {
    private data class Reply(val status: Int = 200, val location: String? = null,
        val bytes: ByteArray = "{}".toByteArray(), val encoding: String? = null, val slow: Boolean = false)

    companion object {
        private val replies = ConcurrentHashMap<String, Reply>()
        private val requests = AtomicInteger()
        init {
            URL.setURLStreamHandlerFactory { protocol ->
                if (protocol != "https") null else object : URLStreamHandler() {
                    override fun openConnection(url: URL): URLConnection {
                        requests.incrementAndGet()
                        val reply = requireNotNull(replies[url.toString()])
                        return object : HttpsURLConnection(url) {
                            override fun connect() = Unit
                            override fun disconnect() = Unit
                            override fun usingProxy() = false
                            override fun getCipherSuite() = "test"
                            override fun getLocalCertificates(): Array<Certificate>? = null
                            override fun getServerCertificates(): Array<Certificate> = emptyArray()
                            override fun getResponseCode() = reply.status
                            override fun getHeaderField(name: String?) = when (name) {
                                "Location" -> reply.location
                                "content-encoding" -> reply.encoding
                                else -> null
                            }
                            override fun getInputStream(): InputStream = if (!reply.slow) ByteArrayInputStream(reply.bytes)
                            else object : InputStream() {
                                override fun read(): Int { Thread.sleep(100); return 32 }
                                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                                    bytes[offset] = read().toByte()
                                    return 1
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Before fun reset() { replies.clear(); requests.set(0) }

    @Test fun permitsThreeHttpsRedirectsAcrossHosts() {
        for (index in 0..2) replies["https://source$index.example.com/config"] =
            Reply(302, "https://source" + (index + 1) + ".example.com/config")
        replies["https://source3.example.com/config"] = Reply()
        assertEquals("{}", downloadConfig(requireNotNull(configUri("https://source0.example.com/config"))))
        assertEquals(4, requests.get())
    }

    @Test fun fourthRedirectIsRejected() {
        replies["https://config.example.com/loop"] = Reply(302, "/loop")
        assertThrows(IllegalArgumentException::class.java) {
            downloadConfig(requireNotNull(configUri("https://config.example.com/loop")))
        }
        assertEquals(4, requests.get())
    }

    @Test fun rejectsHttpsDowngrade() {
        replies["https://config.example.com/config"] = Reply(302, "http://other.example.com/config")
        assertThrows(IllegalArgumentException::class.java) {
            downloadConfig(requireNotNull(configUri("https://config.example.com/config")))
        }
        assertEquals(1, requests.get())
    }

    @Test fun enforcesDecompressedByteLimit() {
        val compressed = ByteArrayOutputStream()
        GZIPOutputStream(compressed).use { it.write(ByteArray(65537) { 32 }) }
        replies["https://config.example.com/config"] = Reply(bytes = compressed.toByteArray(), encoding = "gzip")
        assertThrows(IllegalArgumentException::class.java) {
            downloadConfig(requireNotNull(configUri("https://config.example.com/config")))
        }
    }

    @Test(timeout = 35000) fun slowContinuousBodyCannotExtendTotalBudget() {
        replies["https://config.example.com/config"] = Reply(slow = true)
        val started = System.nanoTime()
        assertThrows(SocketTimeoutException::class.java) {
            downloadConfig(requireNotNull(configUri("https://config.example.com/config")))
        }
        val elapsed = (System.nanoTime() - started) / 1_000_000
        assertTrue("elapsed=$elapsed", elapsed in 29000..33000)
    }
}
