/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 *
 * Desktop integration of the MIT-licensed Morphe Download Helper resolvers.
 * See docs/DOWNLOAD_HELPER_INTEGRATION.md.
 */
package app.morphe.engine

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.morphe.engine.apk.DownloadAbi
import app.morphe.engine.config.EngineConfigRepository
import app.morphe.engine.config.ApkProvider
import app.morphe.engine.config.ApkChannel
import app.morphe.engine.config.AutoMorpheOptions
import app.morphe.engine.config.architectures
import app.morphe.engine.config.providers
import app.morphe.engine.config.tryTargets
import app.morphe.engine.config.updateTargets
import app.morphe.engine.apk.ApkRegistry
import app.morphe.engine.apk.ApkInspector
import app.morphe.engine.apk.DownloadArchiveInspector
import app.morphe.engine.apk.DownloadArchiveInspector.normalizeVersion
import app.morphe.engine.ApkCandidateSelection.Candidate
import app.morphe.engine.ApkCandidateSelection.Verified
import app.morphe.engine.downloadhelper.HelperFacade
import app.morphe.engine.downloadhelper.HelperLog
import app.morphe.engine.downloadhelper.GitHubRateLimitException
import app.morphe.engine.downloadhelper.ReleaseVersion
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
import kotlinx.coroutines.CancellationException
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
    private const val OFFICIAL_INDEX =
        "https://raw.githubusercontent.com/GeneralZyonix/morphe-download-helper/main/docs/data/official-apps.json"
    private val unsafe = Regex("[^A-Za-z0-9._-]")
    private val json = Json { ignoreUnknownKeys = true }

    private class LandingPage(val url: String, val html: String) : IOException("HTML landing page")
    private data class Validated(val format: String, val inspection: DownloadArchiveInspector.Result)
    private data class Source(val name: String, val run: () -> File?)

    private val downloadLock = Mutex()

    internal suspend fun update(
        app: SupportedApp,
        channel: ApkChannel,
        headers: PatchSourceHeaders?,
        onProgress: (Long, Long?) -> Unit,
        onSource: (String, DownloadSourceState) -> Unit,
        onVersion: (String?, Boolean) -> Unit,
        onBuildCheck: (Int, Int) -> Unit = { _, _ -> },
    ): File = tryTargets(app.updateTargets(channel)) { target ->
        onVersion(target.version, target.prerelease)
        download(app, target.version, target.url, allowPrereleaseFallback = false,
            prereleaseOnly = target.version == null && target.prerelease,
            patchSourceHeaders = headers, onProgress = onProgress, onSource = onSource, onBuildCheck = onBuildCheck)
    }

    suspend fun download(
        app: SupportedApp,
        version: String? = app.recommendedVersion,
        originalUrl: String? = null,
        allowPrereleaseFallback: Boolean = true,
        prereleaseOnly: Boolean = false,
        patchSourceHeaders: PatchSourceHeaders? = null,
        onProgress: (downloaded: Long, total: Long?) -> Unit = { _, _ -> },
        onStatus: (String) -> Unit = {},
        onBuildCheck: (Int, Int) -> Unit = { _, _ -> },
        onSource: (String, DownloadSourceState) -> Unit = { _, _ -> },
    ): File = downloadLock.withLock { withContext(Dispatchers.IO) {
        val options = EngineConfigRepository.shared.loadConfig().autoMorphe
        val order = options.architectures()
        val providers = options.providers()
        if (order.isEmpty()) throw IOException("No enabled APK architectures")
        require(version == null || version.isNotBlank()) { "Selected APK version must not be blank" }
        val pkg = app.packageName
        require(pkg.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) { "Invalid package name" }
        val requestedVersion = version?.takeUnless { it.equals("any", ignoreCase = true) }
        val providerVersion = requestedVersion.orEmpty()
        val versionLabel = requestedVersion ?: if (prereleaseOnly) "latest prerelease" else "latest stable"
        val wantedCodes = requestedVersion?.let(app::requiredBuildCodes).orEmpty()
        val abiCodes = requestedVersion?.let {
            app.versionAbiBuildCodes[it.removePrefix("v")] ?: app.versionAbiBuildCodes[it]
        }.orEmpty()
        val preferredCode = order.firstNotNullOfOrNull { abi ->
            when (abi) {
                DownloadAbi.ARM64 -> abiCodes[SupportedAbi.ARM64_V8A]
                DownloadAbi.ARM32 -> abiCodes[SupportedAbi.ARMEABI_V7A]
                DownloadAbi.X86 -> abiCodes[SupportedAbi.X86]
                DownloadAbi.X86_64 -> abiCodes[SupportedAbi.X86_64]
                else -> null
            }
        }
            ?.takeIf { wantedCodes.isEmpty() || it in wantedCodes }?.toLong()
        val codes = wantedCodes.sorted().map(Int::toLong).toLongArray()
        val destination = MorpheData.originalApksDir.apply {
            check(mkdirs() || isDirectory) { "Unable to create APK download directory" }
        }
        fun cachePrefix(actualVersion: String) =
            "${pkg.replace(unsafe, "_")}-${actualVersion.removePrefix("v").replace(unsafe, "_")}-"
        val job = coroutineContext[Job]

        var activeSource = "Morphe original link"
        fun status(message: String) {
            val safe = HelperLog.redact(message)
            Logger.info("AutoMorphe [$activeSource] $message")
            onStatus("$activeSource: $safe")
        }
        fun host(url: String) = URI(url).host.orEmpty().lowercase().removePrefix("www.")
        fun isApkCube(url: String): Boolean = host(url).let {
            it == "apkcube.com" || it.endsWith(".apkcube.com") || it == "apkcf.com" || it.endsWith(".apkcf.com")
        }
        fun sameProvider(a: String, b: String): Boolean {
            val x = host(a)
            val y = host(b)
            return x.isNotBlank() && y.isNotBlank() &&
                (x == y || x.endsWith(".$y") || y.endsWith(".$x"))
        }
        status("Architecture order: $order for $pkg $versionLabel; allowed build codes: $wantedCodes")
        preferredCode?.let { status("Preferred build code: $it") }
        val deferredSources = mutableSetOf<String>()
        val sourceStates = mutableMapOf<String, DownloadSourceState>()
        fun sourceState(source: String, state: DownloadSourceState) {
            if (sourceStates.put(source, state) != state) onSource(source, state)
        }
        fun finishSource() {
            if (activeSource in sourceStates) {
                val state = if (activeSource in deferredSources) DownloadSourceState.FALLBACK
                    else DownloadSourceState.UNAVAILABLE
                sourceState(activeSource, state)
            }
        }
        val selection = ApkCandidateSelection({ job?.ensureActive() }, ::status, order) { candidate ->
            val source = candidate.source ?: activeSource
            deferredSources.add(source)
            sourceState(source, DownloadSourceState.FALLBACK)
        }

        fun inspect(file: File, expectedVersion: String? = requestedVersion): Validated {
            val kind = HelperFacade.detectArchive(file)
                ?: throw IOException("Source returned a webpage or unrecognized archive")
            val metadata = DownloadArchiveInspector.inspect(file, kind) { job?.ensureActive() }
            metadata.requireTarget(pkg, expectedVersion, wantedCodes)
            if (metadata.abi !in order) throw IOException("Disabled architecture: ${metadata.abi.label}")
            return Validated(kind, metadata)
        }

        suspend fun selected(file: File): File {
            // Architecture fallbacks must survive until the final candidate is known.
            val history = PatchedAppStore.shared.get(pkg)
            if (options.pruneOriginals) ApkRegistry.shared.retainOriginals(destination, pkg, history, selectedDownload = file)
            DownloadProvenance.read(file)?.let { sourceState(it, DownloadSourceState.SELECTED) }
            status("Selected architecture: ${selection.architectureOf(file).label} (${file.name})")
            return file
        }

        activeSource = "Cache"
        val registry = ApkRegistry.shared
        val previous = PatchedAppStore.shared.get(pkg)
        previous?.inputApkPath?.let(::File)?.takeIf {
            it.isFile && it.path != previous.outputApkPath && registry.cached(it) == null
        }?.let { registry.inspect(it) }
        fun cachedVersion(target: String): File? {
            if (!options.reuseDownloads) return null
            val cached = verifiedCache(registry, app, target, previous?.outputApkPath, ::status, order) { job?.ensureActive() }
                ?: return null
            selection.cache(cached)
            status("Verified cached architecture: ${cached.abi.label}")
            return cached.file
        }
        requestedVersion?.let { cachedVersion(it) }?.let { return@withContext selected(it) }

        val uptodownGuard = UptodownGuard(wantedCodes)
        var mirrorPage: String? = null
        var pureLanding: Pair<String, String>? = null
        val blockedHosts = mutableSetOf<String>()
        fun providerKey(url: String): String = host(url).let { if (it == "apkmirror.com" || it.endsWith(".apkmirror.com")) "apkmirror.com" else it }
        fun checkProvider(url: String) {
            if (url == OFFICIAL_INDEX && ApkProvider.OFFICIAL in providers) return
            val provider = ApkProvider.forHost(host(url)) ?: return
            if (provider.name in options.disabledProviders) throw IOException("Provider disabled: ${provider.title}")
        }
        fun handleStatus(http: HttpURLConnection, url: String) {
            val code = http.responseCode
            val final = http.url.toString()
            if (code == 403 && providerKey(final) == "apkmirror.com") {
                mirrorPage = mirrorBrowserPage(final) ?: mirrorBrowserPage(url) ?: mirrorPage
                blockedHosts.add("apkmirror.com")
                throw IOException("APKMirror denied access (HTTP 403). Open the release in your browser.")
            }
            if (code == 429) {
                blockedHosts.add(providerKey(url))
                blockedHosts.add(providerKey(final))
            }
            if (code !in 200..299) throw IOException("HTTP $code")
        }
        val mirrorRetry = MirrorRetry()
        fun openHttp(url: String, referer: String? = null): HttpURLConnection {
            if (isApkCube(url)) throw IOException("APKCube skipped by policy")
            checkProvider(url)
            if (providerKey(url) in blockedHosts) throw IOException("Provider unavailable for this request")
            Logger.info("AutoMorphe [$activeSource] GET $url; referer=$referer")
            val uri = URI(url)
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
                throw IOException("Only HTTPS download URLs are accepted")
            }
            return (uri.toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = options.readTimeoutMillis
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; AutoMorphe/${UpdateChecker.currentVersion()})")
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

        fun connection(url: String, referer: String?, range: Boolean = false): HttpURLConnection {
            job?.ensureActive()
            val http = openHttp(url, referer)
            if (range) {
                http.setRequestProperty("Range", "bytes=0-${PREFIX_BYTES - 1}")
                http.setRequestProperty("Accept-Encoding", "identity")
            }
            if (providerKey(url) != "apkmirror.com") return http
            val wait = try {
                if (http.responseCode != 403 || providerKey(http.url.toString()) != "apkmirror.com") return http
                mirrorRetry.delayMillis(http) ?: return http
            } catch (error: Exception) {
                http.disconnect()
                throw error
            }
            http.disconnect()
            status("HTTP 403 on ${host(url)}: one retry after ${wait} ms")
            var remaining = wait
            while (remaining > 0) {
                job?.ensureActive()
                val step = minOf(remaining, 100L)
                Thread.sleep(step)
                remaining -= step
            }
            job?.ensureActive()
            return openHttp(url, referer)
        }

        fun readMetadata(http: HttpURLConnection): String {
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
        }

        val metadataCache = mutableMapOf<String, String>()
        fun fetchText(url: String, referer: String? = null): String {
            job?.ensureActive()
            metadataCache[url]?.let { return it }
            val http = connection(url, referer)
            try {
                Logger.info("AutoMorphe [$activeSource] HTTP ${http.responseCode} ${http.url}; type=${http.contentType}")
                handleStatus(http, url)
                if (!http.url.protocol.equals("https", ignoreCase = true)) {
                    throw IOException("Insecure HTTP redirect")
                }
                if (http.contentLengthLong > MAX_METADATA_BYTES) {
                    throw IOException("Metadata response too large")
                }
                return readMetadata(http).also {
                    if (metadataCache.size < 12) metadataCache[url] = it
                }
            } finally {
                http.disconnect()
            }
        }

        fun downloadCandidate(
            url: String,
            type: String,
            referer: String? = null,
            followLanding: Boolean = false,
            sha256: String? = null,
            knownCode: Long = -1,
            limit: DownloadAbi,
            useResponseHints: Boolean,
            expectedVersion: String? = requestedVersion,
        ): Verified {
            job?.ensureActive()
            val isUptodown = activeSource == "Uptodown"
            if (isUptodown) uptodownGuard.start(sha256)
            val suffix = type.lowercase().takeIf { it in setOf("apk", "xapk", "apkm", "apks") }
                ?: "apk"
            val http = if (isUptodown && wantedCodes.isNotEmpty()) {
                uptodownGuard.probe({ range -> connection(url, referer, range) }, ::status, knownCode)
            } else connection(url, referer)
            val staging = File.createTempFile("morphe-helper-", ".$suffix", destination)
            try {
                Logger.info("AutoMorphe [$activeSource] HTTP ${http.responseCode} ${http.url}; type=${http.contentType}")
                handleStatus(http, url)
                if (!http.url.protocol.equals("https", ignoreCase = true)) {
                    throw IOException("Insecure HTTP redirect")
                }
                val mime = http.contentType.orEmpty().lowercase()
                if (listOf("text/html", "application/json", "text/plain", "text/xml",
                        "application/xml").any(mime::contains)) {
                    if (http.url.host == "apkpure.com" && http.url.path.endsWith("/$pkg/versions") &&
                        requestedVersion != null && host(url) == "d.apkpure.com") {
                        if (pureLanding == null) pureLanding = http.url.toString() to readMetadata(http)
                        throw IOException("APKPure redirected to its version list")
                    }
                    if (followLanding) throw LandingPage(http.url.toString(), readMetadata(http))
                    throw IOException("Provider returned a webpage/API response, not an APK")
                }
                val finalUrl = http.url.toString()
                if (isApkCube(finalUrl)) throw IOException("APKCube skipped by policy")
                if (useResponseHints) {
                    val filename = http.getHeaderField("Content-Disposition")?.substringAfter("filename", "")
                    val hint = DownloadAbi.hint(filename).takeUnless { it == DownloadAbi.UNKNOWN }
                        ?: urlAbi(finalUrl)
                    if (hint != DownloadAbi.UNKNOWN && hint !in order) {
                        throw IOException("Download metadata indicates unsupported architecture")
                    }
                    if (hint != DownloadAbi.UNKNOWN && hint != order.first() && limit == DownloadAbi.UNKNOWN) {
                        status("Download metadata indicates ${hint.label}")
                        if (isUptodown) uptodownGuard.defer(sha256)
                        throw ApkCandidateSelection.Deferred(hint)
                    }
                }
                if (!selection.startPayload(finalUrl)) throw IOException("Download URL already attempted")
                val total = http.contentLengthLong.takeIf { it > 0 }
                if (total != null && total > MAX_APK_BYTES) throw IOException("APK exceeds 1 GB")
                sourceState(activeSource, DownloadSourceState.DOWNLOADING)
                status("Downloading from ${http.url.host} (${total ?: "unknown"} bytes)")
                var bytes = 0L
                var lastProgress = 0L
                onProgress(0, total)
                http.inputStream.buffered().use { input ->
                    if (isUptodown && wantedCodes.isNotEmpty()) {
                        val limitBytes = 1024 * 1024
                        input.mark(limitBytes + 1)
                        uptodownGuard.checkPrefix(input.readNBytes(limitBytes), knownCode)
                        job?.ensureActive()
                        input.reset()
                    }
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
                if (sha256 != null && !HelperFacade.verifySha256(staging, sha256)) throw IOException("Uptodown SHA-256 mismatch")
                val validated = inspect(staging, expectedVersion)
                val metadata = validated.inspection
                Logger.info("AutoMorphe verified package=${metadata.packageName}, version=${metadata.version}, build=${metadata.code}")
                val finalFile = File(destination,
                    "${cachePrefix(metadata.version.orEmpty())}${metadata.code ?: "unknown"}-${metadata.abi.name.lowercase()}.${validated.format}")
                try {
                    Files.move(staging.toPath(), finalFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(staging.toPath(), finalFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING)
                }
                val info = ApkInspector.inspect(finalFile)
                    ?: throw IOException("Could not read the verified APK manifest")
                check(info.packageName == pkg && DownloadArchiveInspector.normalizeVersion(info.versionName) ==
                    DownloadArchiveInspector.normalizeVersion(metadata.version)) { "APK metadata mismatch" }
                ApkRegistry.shared.register(info, downloadSource = activeSource)
                onProgress(bytes, total ?: bytes)
                return Verified(finalFile, metadata.abi)
            } finally {
                http.disconnect()
                staging.delete()
            }
        }

        fun <T> attemptSource(block: () -> T): Lazy<Result<T>> = lazy {
            try {
                Result.success(block())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
        }

        fun architecture(code: Long, metadata: String?, url: String): DownloadAbi {
            val buildAbis = abiCodes.filterValues { it.toLong() == code }.keys
            val providerAbi = DownloadAbi.hint(metadata)
            // Providers can publish several ABIs with the same version code.
            if (providerAbi != DownloadAbi.UNKNOWN) return providerAbi
            if (buildAbis.isNotEmpty()) {
                return DownloadAbi.fromLibraries(buildAbis.map {
                    when (it) {
                        SupportedAbi.ARM64_V8A -> "arm64-v8a"
                        SupportedAbi.ARMEABI_V7A -> "armeabi-v7a"
                        SupportedAbi.X86_64 -> "x86_64"
                        SupportedAbi.X86 -> "x86"
                    }
                }.toSet())
            }
            return urlAbi(url)
        }

        fun candidate(
            asset: HelperFacade.Candidate,
            expectedVersion: String? = requestedVersion,
            transfer: ((DownloadAbi, Boolean) -> Verified)? = null,
        ): Candidate {
            val abi = architecture(asset.buildCode, asset.architecture, asset.url)
            return Candidate(asset.url, abi, asset.buildCode == preferredCode, activeSource) { limit ->
                val useResponseHints = abi == DownloadAbi.UNKNOWN
                transfer?.invoke(limit, useResponseHints)
                    ?: downloadCandidate(asset.url, asset.type, asset.referer, sha256 = asset.sha256, knownCode = asset.buildCode,
                        limit = limit, useResponseHints = useResponseHints, expectedVersion = expectedVersion)
            }
        }

        fun asset(url: String, type: String = "apk", code: Long = -1, abi: String? = null,
                  referer: String? = null): HelperFacade.Candidate =
            HelperFacade.Candidate(url, type, referer, code, abi, null)

        val failures = mutableListOf<String>()
        fun <T> tryCandidate(key: String, block: () -> T): T? {
            job?.ensureActive()
            return try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                job?.ensureActive()
                if (sourceStates[activeSource] == DownloadSourceState.DOWNLOADING) {
                    sourceState(activeSource, DownloadSourceState.SEARCHING)
                }
                if (activeSource == "Uptodown" && (error.message?.contains("HTTP 429") == true ||
                        error.message?.contains("HTTP 401") == true)) uptodownGuard.stop()
                val reason = error.message?.let(HelperLog::redact)?.take(180) ?: "unavailable"
                status("Candidate rejected ($key): $reason")
                failures += "$activeSource: $reason"
                null
            }
        }

        fun choose(candidates: List<Candidate>): File? {
            for (candidate in selection.ranked(candidates)) {
                tryCandidate(candidate.key) { selection.consider(candidate) }?.let { return it }
            }
            return null
        }

        fun chooseAssets(assets: List<HelperFacade.Candidate>, expectedVersion: String? = requestedVersion): File? {
            val releases = if (requestedVersion == null) assets.groupBy { it.version }.values else listOf(assets)
            return releases.firstNotNullOfOrNull { release ->
                val identified = release.firstOrNull()?.version
                if (requestedVersion == null && !identified.isNullOrBlank() && ReleaseVersion.isStable(identified)) {
                    cachedVersion(identified)?.let { return it }
                }
                choose(release.mapNotNull { tryCandidate(it.url) { candidate(it, expectedVersion) } })
            }
        }

        val sdk = options.targetSdk.takeIf { it in 19..99 }
            ?: System.getProperty("morphe.autodl.androidSdk")?.toIntOrNull()?.coerceIn(19, 99)
            ?: if (requestedVersion == null) 99 else 35

        val fetcher = object : HelperFacade.Fetcher {
            override fun get(url: String, referer: String?): String = fetchText(url, referer)
            override fun download(url: String, referer: String?, name: String,
                                  ver: String, fileType: String): File =
                throw IOException("Unexpected file transfer during resolution")
        }

        fun mirrorCandidate(asset: HelperFacade.Candidate): Candidate = candidate(asset) { limit, useResponseHints ->
            // The upstream helper resolves the variant and key pages just before its transfer.
            var result: Verified? = null
            val transfer = object : HelperFacade.Fetcher by fetcher {
                override fun download(url: String, referer: String?, name: String,
                                      ver: String, fileType: String): File =
                    downloadCandidate(url, fileType, referer, limit = limit, useResponseHints = useResponseHints)
                        .also { result = it }.file
            }
            HelperFacade.apkMirrorDownload(asset, pkg, app.displayName, providerVersion, sdk, transfer)
            checkNotNull(result) { "APKMirror did not return a file" }
        }

        val pure by attemptSource { HelperFacade.apkPure(pkg, providerVersion, codes) }
        var uptodownScanned = false
        fun downloadUptodown(): File? {
            if (uptodownScanned) return null
            uptodownScanned = true
            val files = HelperFacade.uptodown(pkg, providerVersion, codes) { job?.ensureActive() }
            try {
                for ((index, file) in files.withIndex()) {
                    job?.ensureActive()
                    if (uptodownGuard.stopped) {
                        status("Uptodown scan stopped after $index candidates (server limit or no Range support)")
                        break
                    }
                    val label = "Checking build ${index + 1}/${files.size}"
                    status(label)
                    onBuildCheck(index + 1, files.size)
                    val asset = tryCandidate(label) { file.resolve() } ?: continue
                    chooseAssets(listOf(asset))?.let { return it }
                }
                return null
            } finally {
                onBuildCheck(0, 0)
            }
        }
        val fdroid by attemptSource { HelperFacade.fdroid(pkg, providerVersion, codes, fetcher) }
        fun fdroidStable(): List<HelperFacade.Candidate> = fdroid.getOrThrow().filter {
            requestedVersion != null || ReleaseVersion.isStable(it.version)
        }
        val githubResults = mutableMapOf<Pair<String?, String>, Lazy<Result<List<HelperFacade.Candidate>>>>()
        var githubLimit: IOException? = null
        fun github(repo: String? = null, release: String = providerVersion): List<HelperFacade.Candidate> =
            githubResults.getOrPut(repo to release) {
                attemptSource {
                    githubLimit?.let { throw it }
                    try {
                        HelperFacade.github(pkg, app.displayName, release, repo) { job?.ensureActive() }
                    } catch (limit: GitHubRateLimitException) {
                        githubLimit = limit
                        throw limit
                    }
                }
            }.value.getOrThrow()

        fun official(): List<HelperFacade.Candidate> {
            val root = json.parseToJsonElement(fetchText(OFFICIAL_INDEX)) as? JsonObject
                ?: throw IOException("Invalid official-apps index")
            val entry = (root["apps"] as? JsonObject)?.get(pkg) as? JsonObject
                ?: throw IOException("No official download for this package")
            val allowed = (root["allowedHosts"] as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonPrimitive)?.contentOrNull?.lowercase()
            }
            val latestOnly = entry["latestOnly"]?.jsonPrimitive?.booleanOrNull ?: true
            val knownName = entry.string("latestVersionName")
            val knownCode = entry.long("latestVersionCode")
            if (requestedVersion != null && latestOnly && knownName != null && normalizeVersion(knownName) != normalizeVersion(requestedVersion)
                && (knownCode == null || knownCode !in codes)) {
                throw IOException("Official source offers a different app version")
            }
            val variants = (entry["variants"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            return (variants + entry).mapNotNull { item ->
                val url = item.string("url") ?: return@mapNotNull null
                val host = URI(url).host?.lowercase()
                if (host == null || allowed.none { host == it || host.endsWith(".$it") }) {
                    status("Rejected official download host: $host")
                    return@mapNotNull null
                }
                asset(url, typeFromUrl(url), item.long("versionCode") ?: -1, item.string("abi"))
            }
        }

        fun aptoideMatches(file: JsonObject): Boolean {
            val code = file.long("vercode")
            val name = file.string("vername")
            return (codes.isEmpty() || code != null && code in codes) &&
                (if (requestedVersion == null) ReleaseVersion.isStable(name)
                    else name.isNullOrBlank() || normalizeVersion(name) == normalizeVersion(requestedVersion)) &&
                (file["malware"] as? JsonObject)?.string("rank").equals("TRUSTED", ignoreCase = true)
        }

        val aptoide by attemptSource {
            val searchUrl = "https://ws75.aptoide.com/api/7/apps/search?query=$pkg&limit=10"
            val search = tryCandidate(searchUrl) {
                json.parseToJsonElement(fetchText(searchUrl)) as? JsonObject
            }
            val searchList = ((search?.get("datalist") as? JsonObject)?.get("list") as? JsonArray).orEmpty()
            val versionsUrl = "https://ws75.aptoide.com/api/7/listAppVersions?package_name=$pkg&limit=50"
            val versions = tryCandidate(versionsUrl) {
                json.parseToJsonElement(fetchText(versionsUrl)) as? JsonObject
            }
            val versionList = (versions?.get("list") as? JsonArray)
                ?: ((versions?.get("datalist") as? JsonObject)?.get("list") as? JsonArray)
            (searchList.filterIsInstance<JsonObject>().filter { it.string("package") == pkg } +
                versionList.orEmpty().filterIsInstance<JsonObject>()).mapNotNull { item ->
                if (item.string("package")?.let { it != pkg } == true) return@mapNotNull null
                val file = item["file"] as? JsonObject ?: return@mapNotNull null
                if (!aptoideMatches(file)) return@mapNotNull null
                val code = file.long("vercode") ?: -1
                val hardware = file["hardware"] as? JsonObject
                val abi = listOfNotNull(file["abi"], file["architectures"], file["cpu"],
                    hardware?.get("cpus"), hardware?.get("abi")).joinToString(" ")
                val url = file.string("path") ?: file.string("path_alt")
                val id = item.long("id")
                val details = id?.let { "https://ws75.aptoide.com/api/7/getApp?app_id=$it" }
                val candidate = if (url != null) {
                    candidate(asset(url, typeFromUrl(url), code, abi, "https://aptoide.com"))
                } else if (details != null) {
                    candidate(asset(details, code = code, abi = abi)) { limit, useResponseHints ->
                        val root = json.parseToJsonElement(fetchText(details)) as? JsonObject
                        val nodes = root?.get("nodes") as? JsonObject
                        val meta = nodes?.get("meta") as? JsonObject
                        val upload = meta?.get("data") as? JsonObject
                        val uploadFile = upload?.get("file") as? JsonObject
                        if (upload?.string("package") != pkg || uploadFile == null ||
                            !aptoideMatches(uploadFile) || uploadFile.long("vercode") != code) {
                            throw IOException("Aptoide upload does not match the requested trusted build")
                        }
                        val direct = uploadFile.string("path") ?: uploadFile.string("path_alt")
                            ?: throw IOException("Aptoide download URL missing")
                        downloadCandidate(direct, typeFromUrl(direct), "https://aptoide.com",
                            limit = limit, useResponseHints = useResponseHints)
                    }
                } else null
                candidate?.let { Triple(file.string("vername"), code, it) }
            }.let { uploads ->
                if (requestedVersion == null) uploads.sortedByDescending { it.second }.groupBy { it.first }
                    .values.map { release -> release.map { it.third } }
                else listOf(uploads.map { it.third })
            }
        }

        fun downloadAptoide(): File? = aptoide.getOrThrow().firstNotNullOfOrNull(::choose)

        var mirrorReleaseInspected = false

        fun isGoogleSearch(url: String): Boolean =
            host(url).matches(Regex("""google\.[a-z]{2,3}(?:\.[a-z]{2})?""")) && URI(url).path == "/search"

        fun downloadOriginal(): File? {
            val original = originalUrl?.takeIf(String::isNotBlank) ?: app.downloadUrl(requestedVersion ?: "any")
                ?: throw IOException("Morphe provided no download URL for $pkg $versionLabel")
            // The generated Morphe link normally contains the ARM64 build code.
            // Replace only generated links, leaving custom source URLs intact.
            val url = if (preferredCode != null && original == app.downloadUrl(requestedVersion)) {
                SupportedApp.getDownloadUrl(pkg, requestedVersion, preferredCode.toInt(), app.formFactor) ?: original
            } else original
            if (isApkCube(url)) throw IOException("APKCube skipped by policy")
            checkProvider(url)
            val resolved = if (isGoogleSearch(url)) url
                else DownloadUrlResolver.resolveRedirects(url, patchSources = patchSourceHeaders)
            checkProvider(resolved)
            if (isApkCube(resolved)) throw IOException("APKCube skipped by policy")
            val pending = ArrayDeque<Triple<String, String?, String?>>()
            status("Original URL: $url -> $resolved")
            mirrorPage = mirrorBrowserPage(resolved)
            val provider = host(resolved)
            // A Google search is a discovery hint, not an APK provider.
            if (isGoogleSearch(resolved)) {
                status("Google search link received; checking APK providers directly for $pkg")
                return null
            }
            fun matchesHost(domain: String) = provider == domain || provider.endsWith(".$domain")
            activeSource = when {
                matchesHost("apkmirror.com") -> "APKMirror"
                listOf("apkpure.com", "apkpure.net", "winudf.com").any(::matchesHost) -> "APKPure"
                matchesHost("uptodown.com") -> "Uptodown"
                matchesHost("f-droid.org") -> "F-Droid"
                matchesHost("aptoide.com") -> "Aptoide"
                matchesHost("github.com") -> "GitHub Releases"
                else -> provider.ifBlank { activeSource }
            }
            sourceState(activeSource, DownloadSourceState.SEARCHING)
            var originalVariantCovered = false
            val helper: (() -> File?)? = when {
                matchesHost("apkmirror.com") -> ({
                    val variants = HelperFacade.apkMirror(pkg, app.displayName, providerVersion, codes, sdk, fetcher, resolved)
                    mirrorReleaseInspected = variants.isNotEmpty()
                    originalVariantCovered = variants.any { HelperFacade.matchesApkMirrorVariant(resolved, it) }
                    choose(variants.map(::mirrorCandidate))
                })
                matchesHost("apkpure.com") || matchesHost("apkpure.net") || matchesHost("winudf.com") ->
                    ({ chooseAssets(pure.getOrThrow()) })
                matchesHost("uptodown.com") -> ({ downloadUptodown() })
                matchesHost("github.com") -> ({
                    val path = URI(resolved).path.trim('/').split('/')
                    val repo = path.take(2).joinToString("/")
                    val tag = path.getOrNull(4)?.takeIf {
                        requestedVersion == null && path.getOrNull(2) == "releases" &&
                            path.getOrNull(3) in setOf("tag", "download") && ReleaseVersion.isStable(it)
                    }
                    val fromLink = tag?.let { chooseAssets(github(repo, it)) }
                    fromLink ?: chooseAssets(github(repo))
                })
                matchesHost("f-droid.org") -> ({ chooseAssets(fdroidStable()) })
                matchesHost("aptoide.com") -> ({ downloadAptoide() })
                else -> null
            }
            if (helper != null) {
                status("Using Download Helper resolver for $provider")
                tryCandidate(resolved, helper)?.let { return it }
                if (matchesHost("uptodown.com") && requestedVersion != null) return null
                if (originalVariantCovered || providerKey(resolved) in blockedHosts) return null
                if (matchesHost("apkmirror.com") && !mirrorReleaseInspected &&
                    (resolved.contains("-android-apk-download/") || resolved.contains("/download/?key="))) {
                    choose(listOf(mirrorCandidate(asset(resolved, "apkm"))))?.let { return it }
                }
            }
            status("Using targeted generic resolver for $provider")
            pending.add(Triple(resolved.substringBefore('#'), null, null))
            val visited = mutableSetOf<String>()
            val failures = mutableListOf<String>()

            fun landingLinks(pageUrl: String, html: String): List<Pair<String, String?>> {
                fun resolve(href: String): String? = runCatching {
                    URI(pageUrl).resolve(href.replace("&amp;", "&").replace("&#38;", "&").replace("\\/", "/"))
                        .toString().substringBefore('#')
                }.getOrNull()?.takeIf { it.startsWith("https://", true) }
                val links = mutableListOf<Triple<String, String?, Int>>()
                val attr = Regex("""(?is)\b([\w-]+)\s*=\s*["']([^"']*)["']""")
                val tags = Regex("""(?is)<(a|button)\b([^>]*)>(.*?)</\1\s*>""")
                for (match in tags.findAll(html)) {
                    val attrs = attr.findAll(match.groupValues[2]).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    val label = match.groupValues[3].replace(Regex("<[^>]+>"), " ").trim()
                    val href = attrs["href"] ?: attrs["data-href"] ?: attrs["data-url"] ?: attrs["data-download-url"] ?: continue
                    if (href.startsWith("#")) continue
                    val link = resolve(href) ?: continue
                    val path = URI(link).path.orEmpty()
                    if (Regex("(?i)/(apks-installer|apk-downloader|privacy|terms|login|search)(/|$)").containsMatchIn(path)) continue
                    val button = match.groupValues[1].equals("button", true) ||
                        attrs["class"].orEmpty().contains("button", true) ||
                        attrs["class"].orEmpty().contains("btn", true) || attrs["role"] == "button"
                    val download = label.contains("download", true)
                    val binary = Regex("""(?i)\.(apk|xapk|apkm|apks)$""").containsMatchIn(path)
                    val explicit = attrs.containsKey("download") || attrs.containsKey("data-download-url")
                    if (!binary && !explicit && !(button && download)) continue
                    if (!sameProvider(pageUrl, link) && !binary && !explicit && !(button && download)) continue
                    val abi = listOfNotNull(label, attrs["data-abi"], attrs["data-architecture"],
                        attrs["title"], attrs["download"]).joinToString(" ")
                    links += Triple(link, abi, if (button && download) 100 else if (explicit) 90 else 80)
                }
                val embedded = Regex("""(?is)["'](?:downloadUrl|download_url|fileUrl|file_url|apkUrl|apk_url)["']\s*:\s*["']([^"']+)["']""")
                for (match in embedded.findAll(html)) resolve(match.groupValues[1])?.let { links += Triple(it, null, 85) }
                return links.sortedWith(compareBy<Triple<String, String?, Int>> {
                    architecture(-1, it.second, it.first)
                }.thenByDescending { it.third }).distinctBy { it.first }.take(8).map { it.first to it.second }
            }

            fun transferLandingCandidate(
                url: String,
                referer: String?,
                limit: DownloadAbi,
                useResponseHints: Boolean,
                visitedPages: MutableSet<String> = mutableSetOf(),
            ): Verified {
                if (visitedPages.size >= 8 || !visitedPages.add(url)) {
                    throw IOException("Download action traversal limit reached")
                }
                try {
                    return downloadCandidate(url, typeFromUrl(url), referer, followLanding = true,
                        limit = limit, useResponseHints = useResponseHints)
                } catch (page: LandingPage) {
                    if (limit == DownloadAbi.UNKNOWN) throw page
                    var deferred: ApkCandidateSelection.Deferred? = null
                    for ((link, metadata) in landingLinks(page.url, page.html)) {
                        val abi = architecture(-1, metadata, link)
                        if (abi != DownloadAbi.UNKNOWN && abi !in order) continue
                        if (abi != DownloadAbi.UNKNOWN && order.indexOf(abi) > order.indexOf(limit)) {
                            deferred = ApkCandidateSelection.Deferred(abi)
                            continue
                        }
                        try {
                            return transferLandingCandidate(link, page.url, limit,
                                abi == DownloadAbi.UNKNOWN, visitedPages)
                        } catch (error: ApkCandidateSelection.Deferred) {
                            deferred = error
                        } catch (error: IOException) {
                            status("Download action rejected: ${error.message}")
                        }
                    }
                    throw deferred ?: IOException("No compatible download action on ${page.url}")
                }
            }

            while (pending.isNotEmpty() && visited.size < 8) {
                job?.ensureActive()
                val (url, referer, abi) = pending.removeFirst()
                if (!visited.add(url)) continue
                try {
                    status("Checking $url")
                    val type = typeFromUrl(url)
                    selection.consider(candidate(asset(url, type, abi = abi, referer = referer)) { limit, useResponseHints ->
                        transferLandingCandidate(url, referer, limit, useResponseHints)
                    })?.let { return it }
                } catch (page: LandingPage) {
                    visited.add(page.url.substringBefore('#'))
                    val links = landingLinks(page.url, page.html).filter { it.first !in visited }
                    status("Found ${links.size} explicit download actions on ${page.url}")
                    for ((link, hint) in links.asReversed()) pending.addFirst(Triple(link, page.url, hint))
                    if (links.isEmpty()) failures += "No explicit download action on ${page.url}"
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    status("Candidate rejected ($url): ${error.message}")
                    failures += "Morphe original link: ${error.message}"
                    if (providerKey(url) in blockedHosts) throw error
                }
            }
            return null
        }

        val sources = listOf(
            Source("Morphe original link") { downloadOriginal() },
            Source("APKPure") { chooseAssets(pure.getOrThrow()) },
            Source("APKMirror") {
                if ("apkmirror.com" in blockedHosts) return@Source null
                if (mirrorReleaseInspected) null else choose(
                    HelperFacade.apkMirror(pkg, app.displayName, providerVersion, codes, sdk, fetcher, null)
                        .map(::mirrorCandidate))
            },
            Source("Uptodown") { downloadUptodown() },
            Source("F-Droid") { chooseAssets(fdroidStable()) },
            Source("Aptoide") { downloadAptoide() },
            Source("APKPure") {
                val buildCodes = codes.toList().ifEmpty { listOf(-1L) }
                chooseAssets(buildCodes.flatMap { code ->
                    val query = if (code > 0) "?versionCode=$code" else ""
                    listOf("APK", "XAPK").map { type ->
                        asset("https://d.apkpure.com/b/$type/$pkg$query", type.lowercase(), code)
                    }
                }) ?: run {
                    val (page, html) = pureLanding ?: return@Source null
                    val versionPage = PurePages.versionPage(page, html, pkg, providerVersion) ?: return@Source null
                    val links = PurePages.downloads(fetchText(versionPage, page), pkg, wantedCodes)
                    if (links.isEmpty()) throw IOException("APKPure lists $versionLabel without a matching build $wantedCodes")
                    // A direct link that led to HTML may work from its actual version page.
                    // startPayload still prevents a second transfer of the same final URL.
                    choose(links.map { (link, code) ->
                        candidate(asset(link, if ("/XAPK/" in link) "xapk" else "apk", code, referer = versionPage))
                            .copy(key = "APKPure version page: $link")
                    })
                }
            },
            Source("Official apps registry") { chooseAssets(official()) },
            Source("GitHub Releases") { chooseAssets(github()) },
        )

        val planned = if (prereleaseOnly) emptyList() else providers.flatMap { provider ->
            sources.filter { it.name == provider.title }
        }
        for (source in planned) {
            job?.ensureActive()
            activeSource = source.name
            if (source.name != "Morphe original link" && !(source.name == "APKMirror" && mirrorReleaseInspected)) {
                sourceState(activeSource, DownloadSourceState.SEARCHING)
            }
            status("Searching for ${order.first().label} variant of $versionLabel")
            tryCandidate(source.name, source.run)?.let { return@withContext selected(it) }
            finishSource()
        }

        fun tryFallback(): File? = selection.fallback { candidate, transfer ->
            activeSource = candidate.source ?: "Fallback"
            val result = tryCandidate(candidate.key, transfer)
            if (result == null) {
                deferredSources.remove(activeSource)
                finishSource()
            }
            result
        }
        activeSource = "Fallback"
        tryFallback()
            ?.let { return@withContext selected(it) }

        if (requestedVersion == null && ApkProvider.FDROID in providers &&
            (prereleaseOnly || (allowPrereleaseFallback && options.prereleaseFallback))) {
            val suggested = fdroid.getOrNull().orEmpty().filter { !ReleaseVersion.isStable(it.version) }
            val suggestedVersion = suggested.firstOrNull()?.version
            if (suggestedVersion != null) {
                activeSource = "F-Droid"
                sourceState(activeSource, DownloadSourceState.SEARCHING)
                status("Trying F-Droid's suggested prerelease $suggestedVersion")
                cachedVersion(suggestedVersion)?.let { return@withContext selected(it) }
                chooseAssets(suggested.filter { it.version == suggestedVersion }, expectedVersion = suggestedVersion)?.let { return@withContext selected(it) }
                finishSource()
                tryFallback()
                    ?.let { return@withContext selected(it) }
            }
        }

        throw DownloadFailure("No verified build found for $pkg $versionLabel. " +
            failures.distinct().takeLast(16).joinToString(" | "),
            mirrorPage?.let { page ->
                val code = preferredCode ?: codes.singleOrNull()
                if (code == null) page else "$page#:~:text=$code"
            })
    } }

    internal fun verifiedCache(
        registry: ApkRegistry,
        app: SupportedApp,
        version: String,
        outputPath: String?,
        status: (String) -> Unit = {},
        order: List<DownloadAbi> = AutoMorpheOptions().architectures(),
        checkActive: () -> Unit = {},
    ): Verified? {
        var best: Verified? = null
        for (file in registry.downloads(app.packageName, version)) {
            checkActive()
            if (file.absolutePath == outputPath || !registry.integrityMatches(file)) continue
            try {
                val kind = HelperFacade.detectArchive(file) ?: continue
                val metadata = DownloadArchiveInspector.inspect(file, kind, checkActive)
                metadata.requireTarget(app.packageName, version, app.requiredBuildCodes(version))
                if (metadata.abi !in order) continue
                if (best == null || order.indexOf(metadata.abi) < order.indexOf(best.abi)) best = Verified(file, metadata.abi)
                if (metadata.abi == order.first()) break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status("Rejected cached file ${file.name}: ${error.message}")
            }
        }
        return best
    }

    private fun urlAbi(url: String): DownloadAbi = URI(url).let {
        DownloadAbi.hint(it.path.orEmpty() + "?" + it.query.orEmpty())
    }

    private fun typeFromUrl(url: String): String =
        URI(url).path.orEmpty().substringAfterLast('.', "apk").lowercase()
            .takeIf { it in setOf("apk", "apks", "apkm", "xapk") } ?: "apk"

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.long(key: String): Long? =
        (get(key) as? JsonPrimitive)?.longOrNull
}
