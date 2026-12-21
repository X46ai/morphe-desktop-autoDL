/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine.patches

import app.morphe.engine.CacheManager

import app.morphe.engine.model.Release
import app.morphe.engine.util.Logger
import app.morphe.patcher.patch.PatchBundleSignature
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A refresh replaces a completed lookup. Concurrent callers share the same attempt. */
private class SessionLookup<T> {
    private val lock = Mutex()
    private class Entry<T>(val result: Result<T>)
    private val cached = java.util.concurrent.atomic.AtomicReference<Entry<T>?>()

    fun value(): T? = cached.get()?.result?.getOrNull()

    suspend fun get(refresh: Boolean, load: suspend () -> Result<T>): Result<T> {
        val before = cached.get()
        return lock.withLock {
            val current = cached.get()
            if (current != null && (!refresh || current !== before)) return@withLock current.result
            val result = load()
            (result.exceptionOrNull() as? kotlinx.coroutines.CancellationException)?.let { throw it }
            val usable = if (result.isFailure && current?.result?.isSuccess == true) current.result else result
            cached.set(Entry(usable))
            usable
        }
    }
}

internal fun Throwable?.isRateLimit() =
    (this as? app.morphe.engine.network.HttpService.HttpException)?.status?.value == 429

/** Session metadata is independent of the verified patch files stored on disk. */
class PatchRepository(
    val remoteSource: RemotePatchSource,
) {
    val repoPath: String get() = remoteSource.repoPath

    private val isDefaultRepo: Boolean
        get() = remoteSource.provider == PatchProvider.GITHUB &&
            repoPath.equals(RemotePatchSourceFactory.DEFAULT_REPO_PATH, ignoreCase = true)

    /** Key official Morphe Patches releases are signed with when [repoPath] is the default source. */
    val officialSigningKey: String?
        get() = if (isDefaultRepo) {
            RemotePatchSourceFactory.OFFICIAL_PATCHES_SIGNING_KEY
        } else null

    /** Trusted signing key pinned for this source, or the official key if default source, or null. */
    val signingKey: String? get() = readSigningKey() ?: officialSigningKey

    /** [signingKey] in the short fingerprint form, see [PatchBundleSignature.fingerprint]. */
    val signingKeyFingerprint: String? get() = signingKey?.let(PatchBundleSignature::fingerprint)

    companion object {
        private const val SIGNING_KEY_FILE = "signing.key"
        private const val REFUSED_RELEASE_FILE = "refused-release"
    }

    private val downloadMutex = Mutex()
    private val manifests = ConcurrentHashMap<Boolean, SessionLookup<Release>>()
    @Volatile private var releases = SessionLookup<List<Release>>()

    suspend fun fetchReleases(forceRefresh: Boolean = false): Result<List<Release>> =
        withContext(Dispatchers.IO) {
            releases.get(forceRefresh) {
                remoteSource.listReleases().onSuccess { if (forceRefresh) manifests.clear() }
            }
        }

    /** Stable releases only (non-prerelease). */
    suspend fun fetchStableReleases(forceRefresh: Boolean = false): Result<List<Release>> =
        fetchReleases(forceRefresh = forceRefresh).map { releases -> releases.filter { !it.isDevRelease() } }

    /** Dev / prerelease versions only. */
    suspend fun fetchDevReleases(forceRefresh: Boolean = false): Result<List<Release>> =
        fetchReleases(forceRefresh = forceRefresh).map { releases -> releases.filter { it.isDevRelease() } }

    suspend fun getLatestStableRelease(forceRefresh: Boolean = false): Result<Release?> =
        latestFromManifestOrApi(prerelease = false, forceRefresh = forceRefresh)

    suspend fun getLatestDevRelease(forceRefresh: Boolean = false): Result<Release?> =
        latestFromManifestOrApi(prerelease = true, forceRefresh = forceRefresh)

    private fun Release.withDefaultSigningKey(): Release =
        if (isDefaultRepo) copy(publicKey = publicKey ?: RemotePatchSourceFactory.OFFICIAL_PATCHES_SIGNING_KEY) else this

    /** Resolves latest release via manifest CDN, falling back to releases API. */
    private suspend fun latestFromManifestOrApi(
        prerelease: Boolean,
        forceRefresh: Boolean = false,
    ): Result<Release?> =
        withContext(Dispatchers.IO) {
            // A pinned source may already have supplied the entire release list.
            if (!forceRefresh && !manifests.containsKey(prerelease)) {
                releases.value()?.firstOrNull { it.isDevRelease() == prerelease }?.let {
                    return@withContext Result.success(it.withDefaultSigningKey())
                }
            }
            val lookup = manifests.computeIfAbsent(prerelease) { SessionLookup() }
            val manifestResult = lookup.get(forceRefresh) { remoteSource.fetchLatestFromManifest(prerelease) }
            manifestResult.getOrNull()?.let { manifest ->
                if (forceRefresh) releases = SessionLookup()
                return@withContext Result.success(manifest.withDefaultSigningKey())
            }
            if (remoteSource is JsonPatchSource || manifestResult.exceptionOrNull().isRateLimit()) {
                return@withContext manifestResult.map { it }
            }

            val fallback = if (prerelease) fetchDevReleases(forceRefresh = forceRefresh) else fetchStableReleases(forceRefresh = forceRefresh)
            fallback.map { list -> list.firstOrNull()?.withDefaultSigningKey() }
        }

    /** Reads the pinned signing key directly from disk. */
    fun readSigningKey(): String? =
        File(PatchCache.sourceDir(repoPath), SIGNING_KEY_FILE)
            .takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Trusts [signer] in place of the current pinned key, clearing any cached refusal so the source
     * can download releases signed by the new key. A null [signer] lets the source take unsigned bundles.
     */
    fun trustSigningKey(signer: String?) {
        val dir = PatchCache.sourceDir(repoPath)
        val keyFile = File(dir, SIGNING_KEY_FILE)
        if (signer == null) keyFile.delete() else keyFile.writeText(signer)
        File(dir, REFUSED_RELEASE_FILE).delete()
    }

    /** Downloads the patch `.mpp` for [release], returning the cached file if already downloaded. */
    suspend fun downloadPatches(
        release: Release,
        onProgress: (Float) -> Unit = {},
    ): Result<File> = downloadMutex.withLock { downloadVerified(release, onProgress) }

    private suspend fun downloadVerified(
        release: Release,
        onProgress: (Float) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        val asset = release.findPatchAsset()
            ?: return@withContext Result.failure(
                Exception("No .mpp patch files found in release ${release.tagName}")
            )

        val refusedFile = File(PatchCache.sourceDir(repoPath), REFUSED_RELEASE_FILE)
        val releaseMarker = listOf(release.tagName, release.createdAt ?: release.publishedAt.orEmpty(), (readSigningKey() ?: release.publicKey ?: officialSigningKey).orEmpty()).joinToString("|")
        val refused = refusedFile.takeIf { it.exists() }?.readLines()
        if (refused?.firstOrNull() == releaseMarker) {
            val refusedSigner = refused.getOrNull(1)?.takeIf { it.isNotEmpty() }
            return@withContext Result.failure(PatchBundleSignerChangedException(refusedSigner))
        }

        PatchCache.getCachedFile(repoPath, release)?.let { cachedFile ->
            Logger.info("Using cached patches: ${cachedFile.absolutePath} (${cachedFile.length()} bytes)")
            return@withContext runCatching {
                requireTrustedSigner(cachedFile, release.publicKey)
                refusedFile.delete()
                onProgress(1f)
                cachedFile
            }.recoverCatching { e ->
                when (e) {
                    is PatchBundleSignerChangedException -> {
                        refusedFile.writeText(listOf(releaseMarker, e.signer.orEmpty()).joinToString("\n"))
                        throw e
                    }
                    is SecurityException -> {
                        cachedFile.delete()
                        throw e
                    }
                    else -> throw e
                }
            }
        }

        val targetFile = PatchCache.cachedFile(repoPath, release, asset)
        val result = remoteSource.downloadAsset(asset, targetFile) { bytesRead, contentLength ->
            if (contentLength != null && contentLength > 0L) {
                onProgress((bytesRead.toFloat() / contentLength).coerceIn(0f, 1f))
            }
        }
        if (result.isSuccess) onProgress(1f)
        result.mapCatching { file ->
            try {
                requireTrustedSigner(file, release.publicKey)
                CacheManager.invalidateStorageStats()
                refusedFile.delete()
                file
            } catch (e: PatchBundleSignerChangedException) {
                file.delete()
                refusedFile.writeText(listOf(releaseMarker, e.signer.orEmpty()).joinToString("\n"))
                throw e
            } catch (e: SecurityException) {
                file.delete()
                throw e
            }
        }
    }

    /**
     * Checks that [bundle] is signed by the key this source trusts. If no key has been pinned yet,
     * it falls back to [publishedKey] or [officialSigningKey]. The first signed bundle pins its key,
     * and subsequent bundles must match it. If a mismatch occurs, [PatchBundleSignerChangedException]
     * is thrown carrying the new signer key.
     */
    private fun requireTrustedSigner(bundle: File, publishedKey: String? = null) {
        val expected = readSigningKey() ?: publishedKey ?: officialSigningKey
        val signer = PatchBundleSignature.verify(bundle)

        if (expected != null && signer != expected) {
            throw PatchBundleSignerChangedException(signer)
        }
        if (signer != null && readSigningKey() == null) {
            val keyFile = File(PatchCache.sourceDir(repoPath), SIGNING_KEY_FILE)
            keyFile.writeText(signer)
        }
    }

    fun resetSession() {
        manifests.clear()
        releases = SessionLookup()
    }

    /** Deletes cached releases and on-disk patch files. */
    fun clearCache(): Boolean {
        resetSession()
        return PatchCache.clearSource(repoPath)
    }
}
