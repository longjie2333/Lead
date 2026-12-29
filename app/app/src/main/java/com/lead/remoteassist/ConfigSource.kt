package com.lead.remoteassist

import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection

private const val MAX_CONFIG_CHARS = 16384
private const val MAX_CONFIG_BYTES = 64 * 1024
internal const val CONFIG_PREFIX = "lead://config/"

internal fun readConfig(input: InputStream, checkpoint: () -> Unit = {}): String {
    input.use { stream ->
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            checkpoint()
            val read = stream.read(buffer)
            checkpoint()
            if (read < 0) break
            require(bytes.size() + read <= MAX_CONFIG_BYTES)
            bytes.write(buffer, 0, read)
        }
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        require(text.length <= MAX_CONFIG_CHARS)
        return text.removePrefix("\uFEFF")
    }
}

internal fun decodeConfigLink(link: String): String {
    val encoded = link.removePrefix(CONFIG_PREFIX)
    // A UTF-16 code unit takes at most three UTF-8 bytes, then Base64 expands by 4/3.
    require(encoded.length <= MAX_CONFIG_CHARS * 4)
    return readConfig(Base64.getUrlDecoder().decode(encoded).inputStream())
}

internal fun configUri(link: String): URI? {
    val uri = runCatching { URI(link) }.getOrNull() ?: return null
    return uri.takeIf {
        it.scheme.equals("https", ignoreCase = true) && !it.host.isNullOrEmpty() &&
            it.userInfo == null && it.fragment == null && (it.port == -1 || it.port in 1..65535)
    }
}

internal fun sameConfig(first: String, second: String): Boolean {
    val sha256 = MessageDigest.getInstance("SHA-256")
    return sha256.digest(first.toByteArray()).contentEquals(sha256.digest(second.toByteArray()))
}

internal fun downloadConfig(source: URI): String {
    // Future.get bounds caller latency even while a platform DNS lookup is blocked.
    // The worker has no persistence access and rechecks its deadline after I/O.
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
    val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "LeadConfigDownload").apply { isDaemon = true } }
    val result = executor.submit<String> { downloadConfigUntil(source, deadline) }
    try {
        return result.get(maxOf(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
    } catch (_: TimeoutException) {
        throw SocketTimeoutException("Config download exceeded 30 seconds")
    } catch (failure: ExecutionException) {
        throw (failure.cause as? Exception ?: failure)
    } finally {
        result.cancel(true)
        executor.shutdownNow()
    }
}

private fun downloadConfigUntil(source: URI, deadline: Long): String {
    fun remaining(): Int {
        val nanos = deadline - System.nanoTime()
        if (nanos <= 0 || Thread.currentThread().isInterrupted) throw SocketTimeoutException("Config download deadline")
        return minOf(8000, maxOf(1, TimeUnit.NANOSECONDS.toMillis(nanos).toInt()))
    }
    var uri = source
    repeat(4) { redirects ->
        remaining()
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = remaining()
            connection.readTimeout = remaining()
            connection.setRequestProperty("Accept-Encoding", "gzip")
            when (connection.responseCode) {
                200 -> {
                    remaining()
                    val stream = when (connection.contentEncoding?.lowercase()) {
                        null, "identity" -> connection.inputStream
                        "gzip" -> GZIPInputStream(connection.inputStream)
                        else -> error("Unsupported config encoding")
                    }
                    return readConfig(stream) { connection.readTimeout = remaining() }
                }
                301, 302, 303, 307, 308 -> {
                    require(redirects < 3) { "Too many redirects" }
                    val location = requireNotNull(connection.getHeaderField("Location"))
                    uri = requireNotNull(configUri(uri.resolve(location).toString()))
                }
                else -> error("Config download failed")
            }
        } finally {
            connection.disconnect()
        }
    }
    error("Too many redirects")
}
