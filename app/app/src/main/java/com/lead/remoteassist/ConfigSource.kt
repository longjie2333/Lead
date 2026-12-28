package com.lead.remoteassist

import java.io.InputStream
import java.io.InputStreamReader
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

private const val MAX_CONFIG_CHARS = 16384
internal const val CONFIG_PREFIX = "lead://config/"

internal fun readConfig(input: InputStream): String {
    InputStreamReader(input, Charsets.UTF_8.newDecoder()).use { reader ->
        val buffer = CharArray(MAX_CONFIG_CHARS + 1)
        var count = 0
        while (count < buffer.size) {
            val read = reader.read(buffer, count, buffer.size - count)
            if (read < 0) break
            count += read
        }
        require(count <= MAX_CONFIG_CHARS)
        return String(buffer, 0, count).removePrefix("\uFEFF")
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
    var uri = source
    repeat(6) {
        val connection = uri.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            when (connection.responseCode) {
                200 -> return readConfig(connection.inputStream)
                301, 302, 303, 307, 308 -> {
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
