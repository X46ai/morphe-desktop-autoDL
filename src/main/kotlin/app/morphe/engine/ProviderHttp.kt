package app.morphe.engine

import java.io.IOException
import java.net.HttpURLConnection
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** One retry per download. Long or invalid Retry-After values skip this provider. */
internal class MirrorRetry {
    private var used = false

    fun delayMillis(http: HttpURLConnection, now: Long = System.currentTimeMillis()): Long? {
        if (used || http.responseCode != 403 || http.getHeaderField("cf-mitigated") != null ||
            http.getHeaderField("WWW-Authenticate") != null || http.getHeaderField("X-RateLimit-Remaining") == "0") return null
        val header = http.getHeaderField("Retry-After")?.trim()
        val wait = when {
            header == null -> 1500L
            header.all { it.isDigit() } -> (header.toLongOrNull()?.takeIf { it <= 5 } ?: return null) * 1000L
            else -> runCatching {
                ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now
            }.getOrNull() ?: return null
        }
        if (wait > 5000) return null
        used = true
        return wait.coerceAtLeast(1000)
    }
}

internal const val PREFIX_BYTES = 256 * 1024

/** Use a 200 response directly when Range is ignored. Never pass a partial file to the installer. */
internal fun UptodownGuard.probe(
    open: (Boolean) -> HttpURLConnection,
    log: (String) -> Unit,
    knownCode: Long = -1,
): HttpURLConnection {
    val http = open(true)
    var reuse = false
    try {
        log("HTTP ${http.responseCode} Range response: ${http.url}")
        if (http.url.protocol != "https") throw IOException("Insecure HTTP redirect")
        when (val status = http.responseCode) {
            206 -> {
                val range = http.getHeaderField("Content-Range").orEmpty()
                val last = Regex("bytes 0-([0-9]+)/[0-9]+", RegexOption.IGNORE_CASE)
                    .matchEntire(range)?.groupValues?.get(1)?.toIntOrNull()
                if (last == null || last !in 0 until PREFIX_BYTES) throw IOException("Invalid Uptodown Content-Range")
                val bytes = http.inputStream.use { it.readNBytes(last + 1) }
                if (bytes.size != last + 1) throw IOException("Incomplete Uptodown range")
                log("HTTP 206: checked ${bytes.size} bytes before full transfer")
                log("Confirmed Uptodown build ${checkPrefix(bytes, knownCode)}")
            }
            416 -> {
                noRange()
                log("HTTP 416: range unsupported, requesting the file normally")
            }
            else -> {
                if (status == 200) {
                    noRange()
                    log("HTTP 200: server ignored Range, reusing response")
                } else if (status in listOf(401, 403, 429)) stop()
                reuse = true
                return http
            }
        }
    } finally {
        if (!reuse) http.disconnect()
    }
    return open(false)
}
