/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 *
 * Desktop integration of the MIT-licensed Morphe Download Helper resolvers.
 * See docs/DOWNLOAD_HELPER_INTEGRATION.md.
 */
package app.morphe.engine

import app.morphe.engine.apk.ApkInspectionResult
import app.morphe.engine.apk.ApkInspector
import app.morphe.engine.downloadhelper.HelperFacade
import app.morphe.engine.model.SupportedApp
import app.morphe.engine.util.Logger
import app.morphe.engine.util.DownloadUrlResolver
import app.morphe.engine.util.PatchSourceHeaders
import app.morphe.engine.MorpheConstants.MORPHE_API_URL
import app.morphe.engine.MorpheConstants.MORPHE_USER_AGENT
import app.morphe.patcher.patch.SupportedAbi
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.coroutines.coroutineContext

/**
 * Downloads a recommended APK or split archive, using the original Morphe Download Helper
 * providers (adapted for JVM), then checks the exact package/version/build before selection.
 * No HTML page, wrong version, partial APK or split's lone base.apk is accepted as a result.
 */
object RecommendedApkDownloader {
    private const val MAX_APK_BYTES = 1_000_000_000L
    private const val MAX_METADATA_BYTES = 3_000_000
    private const val MAX_BASE_BYTES = 180_000_000L
    private const val OFFICIAL_INDEX =
        "https://raw.githubusercontent.com/GeneralZyonix/morphe-download-helper/main/docs/data/official-apps.json"
    private val unsafe = Regex("[^A-Za-z0-9._-]")
    private val json = Json { ignoreUnknownKeys = true }

    private data class Validated(val format: String, val inspection: ApkInspectionResult)
    private data class Source(val name: String, val run: () -> File)

    suspend fun download(
        app: SupportedApp,
        version: String = app.recommendedVersion ?: throw IOException("No recommended version for ${app.displayName}"),
        originalUrl: String? = null,
        patchSourceHeaders: PatchSourceHeaders? = null,
        onProgress: (downloaded: Long, total: Long?) -> Unit = { _, _ -> },
        onStatus: (String) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        require(version.isNotBlank()) { "Selected APK version must not be blank" }
        val pkg = app.packageName
        require(pkg.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) { "Invalid package name" }
        val wantedCodes = app.requiredBuildCodes(version)
        val preferredArm64 = (app.versionAbiBuildCodes[version.removePrefix("v")]
            ?: app.versionAbiBuildCodes[version])?.get(SupportedAbi.ARM64_V8A)
        val codes = wantedCodes.sortedWith(compareBy<Int> { it != preferredArm64 }.thenBy { it })
            .map(Int::toLong).toLongArray()
        val destination = File(MorpheData.root, "downloaded-apks").apply {
            check(mkdirs() || isDirectory) { "Unable to create APK download directory" }
        }
        val prefix = "${pkg.replace(unsafe, "_")}-${version.removePrefix("v").replace(unsafe, "_")}-"
        val job = coroutineContext[Job]

        var activeSource = "Morphe original link"
        fun status(message: String) {
            Logger.info("autoDL [$activeSource] $message")
            onStatus("$activeSource: $message")
        }
        fun host(url: String) = URI(url).host.orEmpty().lowercase().removePrefix("www.")
        fun sameProvider(a: String, b: String): Boolean {
            val x = host(a)
            val y = host(b)
            return x.isNotBlank() && y.isNotBlank() &&
                (x == y || x.endsWith(".$y") || y.endsWith(".$x"))
        }
        status("Requested $pkg $version; build codes: $wantedCodes; original URL: $originalUrl")

        fun inspect(file: File): Validated {
            val kind = HelperFacade.detectArchive(file)
                ?: throw IOException("Source returned a webpage or unrecognized archive")
            val metadata = if (kind == "apk") ApkInspector.inspect(file)
                else ApkInspector.inspect(file) ?: inspectBaseOfSplit(file, destination)
            if (metadata == null) throw IOException("APK manifest could not be verified")
            if (metadata.packageName != pkg) throw IOException(
                "Wrong package: ${metadata.packageName}; expected $pkg")
            if (normalize(metadata.versionName) != normalize(version)) throw IOException(
                "Wrong version: ${metadata.versionName}; expected $version")
            if (wantedCodes.isNotEmpty() && metadata.versionCode !in wantedCodes) throw IOException(
                "Wrong build code: ${metadata.versionCode}; expected ${wantedCodes.sorted()}")
            return Validated(kind, metadata)
        }

        // Do not trust cache filenames: inspect the manifest on every use.
        destination.listFiles { file -> file.isFile && file.name.startsWith(prefix) &&
            file.extension.lowercase() in setOf("apk", "xapk", "apkm", "apks") }
            ?.sortedByDescending(File::lastModified)?.forEach { file ->
                if (runCatching { inspect(file) }.isSuccess) {
                    status("Verified cached APK: ${file.absolutePath}")
                    return@withContext file
                }
            }

        val blockedHosts = mutableSetOf<String>()
        fun providerKey(url: String): String = host(url).let { if (it == "apkmirror.com" || it.endsWith(".apkmirror.com")) "apkmirror.com" else it }
        fun connection(url: String, referer: String? = null): HttpURLConnection {
            if (providerKey(url) in blockedHosts) throw IOException("Provider rate limited (HTTP 429); skipping further requests")
            Logger.info("autoDL [$activeSource] GET $url; referer=$referer")
            val uri = URI(url)
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
                throw IOException("Only HTTPS download URLs are accepted")
            }
            return (uri.toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; MorpheDesktop-autoDL/2.0)")
                if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
                if (url.startsWith("$MORPHE_API_URL/")) {
                    setRequestProperty("User-Agent", MORPHE_USER_AGENT)
                    patchSourceHeaders?.let {
                        setRequestProperty(DownloadUrlResolver.PATCH_SOURCE_HEADER, it.sources)
                        setRequestProperty(DownloadUrlResolver.PATCH_SOURCE_VERSION_HEADER, it.versions)
                    }
                }
                setRequestProperty("Accept", "*/*")
            }
        }

        fun fetchText(url: String, referer: String? = null): String {
            val http = connection(url, referer)
            try {
                Logger.info("autoDL [$activeSource] HTTP ${http.responseCode} ${http.url}; type=${http.contentType}")
                if (http.responseCode == 429) { blockedHosts.add(providerKey(url)); blockedHosts.add(providerKey(http.url.toString())) }
                if (http.responseCode !in 200..299) {
                    throw IOException("HTTP ${http.responseCode}")
                }
                if (!http.url.protocol.equals("https", ignoreCase = true)) {
                    throw IOException("Insecure HTTP redirect")
                }
                if (http.contentLengthLong > MAX_METADATA_BYTES) {
                    throw IOException("Metadata response too large")
                }
                http.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        job?.ensureActive()
                        val size = input.read(buffer)
                        if (size < 0) break
                        if (output.size() + size > MAX_METADATA_BYTES) {
                            throw IOException("Metadata response too large")
                        }
                        output.write(buffer, 0, size)
                    }
                    return output.toString(Charsets.UTF_8)
                }
            } finally {
                http.disconnect()
            }
        }

        fun downloadCandidate(url: String, type: String, referer: String? = null): File {
            job?.ensureActive()
            val suffix = type.lowercase().takeIf { it in setOf("apk", "xapk", "apkm", "apks") }
                ?: "apk"
            val staging = File.createTempFile("morphe-helper-", ".$suffix", destination)
            val http = connection(url, referer)
            try {
                Logger.info("autoDL [$activeSource] HTTP ${http.responseCode} ${http.url}; type=${http.contentType}")
                if (http.responseCode == 429) { blockedHosts.add(providerKey(url)); blockedHosts.add(providerKey(http.url.toString())) }
                if (http.responseCode !in 200..299) {
                    throw IOException("HTTP ${http.responseCode}")
                }
                if (!http.url.protocol.equals("https", ignoreCase = true)) {
                    throw IOException("Insecure HTTP redirect")
                }
                val mime = http.contentType.orEmpty().lowercase()
                if (listOf("text/html", "application/json", "text/plain", "text/xml",
                        "application/xml").any(mime::contains)) {
                    throw IOException("Provider returned a webpage/API response, not an APK")
                }
                val total = http.contentLengthLong.takeIf { it > 0 }
                if (total != null && total > MAX_APK_BYTES) throw IOException("APK exceeds 1 GB")
                status("Downloading from ${http.url.host}: ${http.url}")
                var bytes = 0L
                var lastProgress = 0L
                onProgress(0, total)
                http.inputStream.use { input ->
                    staging.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            job?.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytes += count
                            if (bytes > MAX_APK_BYTES) throw IOException("APK exceeds 1 GB")
                            output.write(buffer, 0, count)
                            if (bytes - lastProgress >= 1024 * 1024) {
                                lastProgress = bytes
                                onProgress(bytes, total)
                            }
                        }
                    }
                }
                if (bytes == 0L || (total != null && bytes != total)) {
                    throw IOException("Incomplete APK download")
                }
                status("Validating downloaded archive ($bytes bytes) from ${http.url.host}")
                val validated = inspect(staging)
                Logger.info("autoDL verified package=${validated.inspection.packageName}, version=${validated.inspection.versionName}, build=${validated.inspection.versionCode}")
                val finalFile = File(destination,
                    "$prefix${validated.inspection.versionCode ?: "unknown"}.${validated.format}")
                try {
                    Files.move(staging.toPath(), finalFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(staging.toPath(), finalFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING)
                }
                onProgress(bytes, total ?: bytes)
                return finalFile
            } finally {
                http.disconnect()
                staging.delete()
            }
        }

        val fetcher = object : HelperFacade.Fetcher {
            override fun get(url: String, referer: String?): String =
                fetchText(url, referer)
            override fun download(url: String, referer: String?, name: String,
                                  ver: String, fileType: String): File =
                downloadCandidate(url, fileType, referer)
        }

        fun downloadOfficial(): File {
            // OfficialApps.java from the helper provides the registry schema and host allowlist.
            // Fetching the same registry at runtime means upstream data updates do not need a JAR.
            val root = json.parseToJsonElement(fetchText(OFFICIAL_INDEX)) as? JsonObject
                ?: throw IOException("Invalid official-apps index")
            val entries = root["apps"] as? JsonObject
                ?: throw IOException("Official-apps index contains no apps")
            val entry = entries[pkg] as? JsonObject
                ?: throw IOException("No official download for this package")
            val allowed = (root["allowedHosts"] as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonPrimitive)?.contentOrNull?.lowercase()
            }
            val candidates = mutableListOf<String>()
            val variants = entry["variants"] as? JsonArray
            if (variants != null) {
                val parsed = variants.mapNotNull { it as? JsonObject }
                candidates += parsed.filter {
                    it.string("abi") == "arm64-v8a" || it.string("abi") == "universal"
                }.mapNotNull { it.string("url") }
            }
            entry.string("url")?.let(candidates::add)
            if (candidates.isEmpty()) throw IOException("Official app has no direct APK URL")
            val latestOnly = entry["latestOnly"]?.jsonPrimitive?.booleanOrNull ?: true
            val knownName = entry.string("latestVersionName")
            val knownCode = entry.long("latestVersionCode")
            if (latestOnly && knownName != null && normalize(knownName) != normalize(version)
                && (knownCode == null || knownCode !in codes)) {
                throw IOException("Official source offers a different app version")
            }
            var last: Exception? = null
            for (url in candidates) {
                val host = URI(url).host?.lowercase()
                if (host == null || allowed.none { host == it || host.endsWith(".$it") }) {
                    last = IOException("Official download host not allowlisted")
                    continue
                }
                try { return downloadCandidate(url, "apk") }
                catch (e: Exception) { last = e }
            }
            throw IOException("Official source unavailable: ${last?.message}")
        }

        fun downloadAptoide(): File {
            // Equivalent to Download Helper's trusted-only v7 Aptoide resolver.
            val search = json.parseToJsonElement(fetchText(
                "https://ws75.aptoide.com/api/7/apps/search?query=$pkg&limit=10"))
                as? JsonObject ?: throw IOException("Aptoide search invalid")
            val list = ((search["datalist"] as? JsonObject)?.get("list") as? JsonArray).orEmpty()
            val entry = list.mapNotNull { it as? JsonObject }.firstOrNull {
                it.string("package") == pkg
            } ?: throw IOException("Aptoide package missing")
            fun matches(file: JsonObject?): Boolean {
                if (file == null) return false
                val name = file.string("vername")
                val code = file.long("vercode")
                return (codes.isEmpty() || (code != null && code in codes)) &&
                    (name.isNullOrBlank() || normalize(name) == normalize(version))
            }
            var file = entry["file"] as? JsonObject
            if (!matches(file)) {
                val variants = json.parseToJsonElement(fetchText(
                    "https://ws75.aptoide.com/api/7/listAppVersions?package_name=$pkg&limit=50"))
                    as? JsonObject
                file = (variants?.get("list") as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonObject)?.get("file") as? JsonObject }
                    .firstOrNull(::matches)
            }
            if (!matches(file)) throw IOException("Version not on Aptoide")
            val rank = (file?.get("malware") as? JsonObject)?.string("rank")
            if (!rank.equals("TRUSTED", ignoreCase = true)) {
                throw IOException("Aptoide file is not marked TRUSTED")
            }
            val url = file?.string("path") ?: file?.string("path_alt")
                ?: throw IOException("Aptoide download URL missing")
            return downloadCandidate(url, "apk", "https://aptoide.com")
        }


        /**
         * Resolve the exact link advertised by Morphe for this selected version before consulting
         * any helper provider. HTML landing pages are navigated only through download-related
         * links discovered on that page; the APK manifest remains the final authority.
         */
        fun downloadOriginal(): File {
            val url = originalUrl?.takeIf(String::isNotBlank) ?: app.downloadUrl(version)
                ?: throw IOException("Morphe provided no download URL for $pkg $version")
            val resolved = DownloadUrlResolver.resolveRedirects(url, patchSources = patchSourceHeaders)
            val pending = ArrayDeque<Pair<String, String?>>()
            status("Original URL: $url -> $resolved")
            if (providerKey(resolved) == "apkmirror.com") {
                status("Using Download Helper APKMirror resolver from original URL")
                val sdk = System.getProperty("morphe.autodl.androidSdk")?.toIntOrNull()?.coerceIn(19, 99) ?: 35
                return HelperFacade.apkMirrorFromUrl(pkg, app.displayName, version, codes,
                    arrayOf("arm64-v8a", "armeabi-v7a", "universal"), sdk, fetcher, resolved)
            }
            pending.add(resolved.substringBefore('#') to null)
            val visited = mutableSetOf<String>()
            val failures = mutableListOf<String>()

            fun landingLinks(pageUrl: String, html: String): List<String> {
                val anchors = Regex("""(?is)<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>""")
                    .findAll(html).mapNotNull { match ->
                        if (match.groupValues[1].startsWith("#")) return@mapNotNull null
                        val href = match.groupValues[1]
                            .replace("&amp;", "&").replace("&#38;", "&")
                            .replace("\\/", "/")
                        val label = match.groupValues[2].replace(Regex("<[^>]+>"), " ")
                        if (!Regex("(?i)download|\\.apk\\b|\\.xapk\\b|\\.apkm\\b|\\.apks\\b|/file/|/dl/|get-apk")
                                .containsMatchIn("$href $label")) return@mapNotNull null
                        val link = runCatching { URI(pageUrl).resolve(href).toString() }.getOrNull()
                        link
                    }.toList()
                val embedded = Regex("""(?is)["'](?:downloadUrl|download_url|fileUrl|file_url|apkUrl|apk_url)["']\s*:\s*["']([^"']+)["']""")
                    .findAll(html).mapNotNull {
                        runCatching { URI(pageUrl).resolve(it.groupValues[1].replace("\\/", "/").replace("&amp;", "&")).toString() }.getOrNull()
                    }.toList()
                return (anchors + embedded).map { it.substringBefore('#') }
                    .filter { runCatching { URI(it).scheme.equals("https", true) && sameProvider(resolved, it) }.getOrDefault(false) }
                    .distinct()
                    .sortedByDescending {
                        (if (it.contains(".apk", true) || it.contains(".xapk", true)) 10 else 0) +
                            (if (it.contains(version.removePrefix("v"), true)) 5 else 0) +
                            (if (it.contains(pkg, true)) 2 else 0)
                    }.take(4)
            }

            while (pending.isNotEmpty() && visited.size < 8) {
                job?.ensureActive()
                val (candidate, referer) = pending.removeFirst()
                if (!visited.add(candidate)) continue
                try {
                    status("Checking $candidate")
                    val type = Regex("""(?i)\.(xapk|apkm|apks)(?:[?#]|$)""").find(candidate)
                        ?.groupValues?.get(1) ?: "apk"
                    return downloadCandidate(candidate, type, referer)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    failures += "${candidate.take(120)}: ${error.message}"
                    Logger.warn("autoDL [$activeSource] $candidate: ${error.message}")
                    if (providerKey(candidate) in blockedHosts) throw error
                    if (error.message?.contains("webpage/API response") != true) continue
                    // Only HTML responses may contain onward download links.
                    try {
                        val html = fetchText(candidate, referer)
                        if (!html.contains("<html", true) && !html.contains("<a ", true)) continue
                        for (link in landingLinks(candidate, html)) {
                            if (link !in visited) pending.add(link to candidate)
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        Logger.warn("autoDL [$activeSource] Cannot read landing page $candidate")
                    }
                }
            }
            throw IOException("Morphe source did not provide a verified APK: " +
                failures.takeLast(4).joinToString(" | "))
        }

        val sources = listOf(
            Source("Morphe original link") { downloadOriginal() },
            Source("Official apps registry") { downloadOfficial() },
            Source("APKPure version API") {
                val candidate = HelperFacade.apkPure(pkg, version, codes)
                downloadCandidate(candidate.url, candidate.type, candidate.referer)
            },
            Source("F-Droid") { HelperFacade.fdroid(pkg, version, codes, fetcher) },
            Source("Aptoide trusted API") { downloadAptoide() },
            Source("APKMirror") {
                if ("apkmirror.com" in blockedHosts) throw IOException("APKMirror rate limited; skipped")
                val sdk = System.getProperty("morphe.autodl.androidSdk")?.toIntOrNull()
                    ?.coerceIn(19, 99) ?: 35
                HelperFacade.apkMirror(pkg, app.displayName, version, codes,
                    arrayOf("arm64-v8a", "armeabi-v7a", "universal"), sdk, fetcher)
            },
            Source("APKPure direct fallback") {
                val code = codes.firstOrNull()
                val codePart = if (code != null) "?versionCode=$code" else ""
                try {
                    downloadCandidate("https://d.apkpure.com/b/APK/$pkg$codePart", "apk")
                } catch (_: IOException) {
                    downloadCandidate("https://d.apkpure.com/b/XAPK/$pkg$codePart", "xapk")
                }
            },
        )

        val errors = mutableListOf<String>()
        for (source in sources) {
            job?.ensureActive()
            activeSource = source.name
            status("Looking for $version")
            try {
                val file = source.run()
                status("Verified and saved ${file.absolutePath}")
                return@withContext file
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                val reason = e.message?.take(180) ?: "unavailable"
                errors += "${source.name}: $reason"
                Logger.warn("autoDL ${source.name}: $reason; trying next provider if available")
            }
        }
        throw IOException("No verified build found for $pkg $version. " +
            errors.joinToString(" | "))
    }

    /** Uses Download Helper's archive detection rules, then validates the contained base APK. */
    private fun inspectBaseOfSplit(archive: File, tempDir: File): ApkInspectionResult? {
        return try {
            ZipFile(archive).use { zip ->
                val entries = zip.entries().asSequence().filter {
                    !it.isDirectory && it.name.lowercase().endsWith(".apk")
                }.sortedWith(compareBy<java.util.zip.ZipEntry> {
                    val name = it.name.substringAfterLast('/').lowercase()
                    when {
                        name == "base.apk" -> 0
                        name.startsWith("base-") -> 1
                        name.startsWith("split_config") -> 3
                        else -> 2
                    }
                }).take(24).toList()
                for (entry in entries) {
                    if (entry.size > MAX_BASE_BYTES) continue
                    val base = File.createTempFile("morphe-base-", ".apk", tempDir)
                    try {
                        var count = 0L
                        zip.getInputStream(entry).use { input ->
                            base.outputStream().use { output ->
                                val buffer = ByteArray(32 * 1024)
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    count += n
                                    if (count > MAX_BASE_BYTES) throw IOException("Split base APK too large")
                                    output.write(buffer, 0, n)
                                }
                            }
                        }
                        ApkInspector.inspect(base)?.let { return it }
                    } finally {
                        base.delete()
                    }
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun normalize(s: String?): String =
        s.orEmpty().trim().replace(" ", "").trimStart('v', 'V')

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.long(key: String): Long? =
        (get(key) as? JsonPrimitive)?.longOrNull
}
