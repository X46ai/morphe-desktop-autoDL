package app.morphe.engine

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import java.io.IOException
import java.net.URI
import java.util.zip.ZipInputStream

internal class DownloadFailure(message: String, val mirrorPage: String?) : IOException(message)

internal fun mirrorBrowserPage(url: String): String? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    if (uri.scheme != "https" || uri.host !in setOf("www.apkmirror.com", "apkmirror.com") ||
        uri.userInfo != null || uri.port != -1) return null
    val path = Regex("^/apk/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+-release/")
        .find(uri.rawPath)?.value ?: return null
    return "https://www.apkmirror.com$path"
}

/** Per request. Signed URLs may change even for identical Uptodown files. */
internal class UptodownGuard(private val wanted: Set<Int>) {
    private val hashes = mutableSetOf<String>()
    private var probes = 0
    private var unknown = 0

    fun start(hash: String?) {
        if (!hash.isNullOrBlank() && !hashes.add(hash.lowercase())) throw IOException("Duplicate Uptodown file")
        if (++probes > 2) throw IOException("Uptodown probe limit reached")
    }

    // A lower-ranked candidate was deferred before reading any payload bytes.
    fun defer(hash: String?) {
        probes--
        if (!hash.isNullOrBlank()) hashes.remove(hash.lowercase())
    }

    fun checkPrefix(prefix: ByteArray, probeOnly: Boolean = false) {
        if (wanted.isEmpty()) return
        val code = manifestCode(prefix)
        if (code != null && code !in wanted) throw IOException("Uptodown build $code rejected early, expected $wanted")
        if (!probeOnly && code == null && ++unknown > 2) throw IOException("Uptodown full download limit reached for unknown builds")
    }

    // Only reject early. A successful probe never replaces full archive and SHA verification.
    private fun manifestCode(prefix: ByteArray): Int? = try {
        ZipInputStream(prefix.inputStream()).use { zip ->
            var remaining = 4_000_000
            repeat(64) {
                val entry = zip.nextEntry ?: return null
                if (entry.size > remaining) return null
                val bytes = zip.readNBytes(remaining + 1)
                remaining -= bytes.size
                if (remaining < 0) return null
                if (entry.name == "AndroidManifest.xml") {
                    return AndroidManifestBlock.load(bytes.inputStream()).versionCode?.takeIf { it > 0 }
                }
            }
            null
        }
    } catch (_: Exception) { null }
}

internal object PurePages {
    private val link = Regex("""(?i)\bhref\s*=\s*["']([^"'<>]{1,2048})["']""")
    fun versionPage(page: String, html: String, pkg: String, version: String): String? {
        val base = URI(page)
        if (base.scheme != "https" || base.host != "apkpure.com" || !base.path.endsWith("/$pkg/versions")) return null
        val target = base.path.removeSuffix("versions") + "download/" + version.removePrefix("v")
        return link.findAll(html).mapNotNull { runCatching { base.resolve(it.groupValues[1]) }.getOrNull() }
            .firstOrNull { it.scheme == "https" && it.rawAuthority == "apkpure.com" && it.path == target }?.toString()
    }

    fun downloads(html: String, pkg: String, allowed: Set<Int>): List<Pair<String, Long>> {
        val pattern = Regex("""https://d\.apkpure\.com/b/(?:XAPK|APK)/${Regex.escape(pkg)}\?versionCode=(\d+)""")
        return link.findAll(html).mapNotNull {
            val url = it.groupValues[1]
            val code = pattern.matchEntire(url)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
            if (code <= 0 || (allowed.isNotEmpty() && code !in allowed)) null else url to code.toLong()
        }.distinct().take(12).toList()
    }
}
