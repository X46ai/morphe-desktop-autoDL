package app.morphe.engine

import app.morphe.engine.apk.DownloadAbi
import java.io.File
import java.io.IOException

/** Stores verified files and deferred links for a single download request. */
internal class ApkCandidateSelection(
    private val checkActive: () -> Unit,
    private val status: (String) -> Unit,
) {
    data class Verified(val file: File, val abi: DownloadAbi)
    data class Candidate(
        val key: String,
        val abi: DownloadAbi,
        val preferredBuild: Boolean = false,
        val mayBeLandingPage: Boolean = false,
        val download: (DownloadAbi) -> Verified,
    )

    class DeferredArchitecture(val abi: DownloadAbi) : IOException(abi.label)

    private val headerHints = mutableMapOf<String, DownloadAbi>()
    private val architectures = mutableMapOf<File, DownloadAbi>()
    private val attempted = mutableSetOf<String>()
    private val actedOn = mutableSetOf<String>()
    private val verified = mutableMapOf<DownloadAbi, File>()
    private val pending = mutableMapOf<DownloadAbi, MutableMap<String, Candidate>>()

    fun ranked(candidates: List<Candidate>): List<Candidate> =
        candidates.sortedWith(compareBy<Candidate> { !it.preferredBuild }.thenBy { it.abi })

    fun cache(file: Verified) {
        checkActive()
        architectures[file.file] = file.abi
        verified.putIfAbsent(file.abi, file.file)
    }

    fun architectureOf(file: File): DownloadAbi = architectures.getValue(file)

    fun hasVerifiedUniversal(): Boolean = DownloadAbi.UNIVERSAL in verified

    fun cachedSelection(): File? =
        verified[DownloadAbi.ARM64] ?: verified[DownloadAbi.INDEPENDENT]
            ?.takeIf { DownloadAbi.UNIVERSAL !in verified }

    fun consider(candidate: Candidate): File? {
        checkActive()
        if (candidate.key in attempted) return null
        val knownAbi = if (candidate.abi == DownloadAbi.UNKNOWN) headerHints[candidate.key] ?: candidate.abi
            else candidate.abi
        status("Candidate architecture: ${knownAbi.label} (${candidate.key.substringBefore('?')})")
        if (knownAbi == DownloadAbi.UNKNOWN && hasVerifiedUniversal() && !candidate.mayBeLandingPage) {
            status("Skipping opaque candidate while a verified ARM64-compatible APK is available")
            return null
        }
        when (knownAbi) {
            DownloadAbi.ARM32, DownloadAbi.UNIVERSAL -> {
                defer(candidate.copy(abi = knownAbi))
                return null
            }
            DownloadAbi.UNSUPPORTED -> {
                status("Rejected candidate: unsupported architecture")
                return null
            }
            else -> Unit
        }
        val selection = transfer(candidate, DownloadAbi.UNKNOWN) ?: return null
        return when (selection.abi) {
            DownloadAbi.ARM64 -> selection.file
            DownloadAbi.INDEPENDENT -> selection.file.takeIf {
                DownloadAbi.UNIVERSAL !in verified && pending[DownloadAbi.UNIVERSAL].isNullOrEmpty()
            }
            else -> null
        }
    }

    private fun defer(candidate: Candidate) {
        val links = pending.getOrPut(candidate.abi) { linkedMapOf() }
        if (links.putIfAbsent(candidate.key, candidate) == null && candidate.abi == DownloadAbi.ARM32) {
            status("Keeping armeabi-v7a link as fallback; continuing search for ARM64")
        }
    }

    private fun transfer(candidate: Candidate, limit: DownloadAbi): Verified? {
        checkActive()
        if (!attempted.add(candidate.key)) return null
        val result = try {
            candidate.download(limit)
        } catch (deferred: DeferredArchitecture) {
            attempted.remove(candidate.key)
            headerHints[candidate.key] = deferred.abi
            defer(candidate.copy(abi = deferred.abi))
            return null
        }
        checkActive()
        if (result.abi == DownloadAbi.UNKNOWN || result.abi == DownloadAbi.UNSUPPORTED) {
            throw IOException("Rejected archive: ${result.abi.label}")
        }
        cache(result)
        status("Architecture verified: ${result.abi.label}")
        if (result.abi == DownloadAbi.ARM32) {
            status("Keeping verified ARM32 file as fallback; continuing search for ARM64")
        }
        return result
    }

    /** Prevents aliases and redirects from transferring the same final payload twice. */
    fun startPayload(url: String): Boolean = actedOn.add(url)

    fun fallback(attempt: (Candidate, () -> Verified?) -> Verified?): File? {
        checkActive()
        for (abi in listOf(DownloadAbi.UNIVERSAL, DownloadAbi.ARM32)) {
            if (abi == DownloadAbi.ARM32) {
                verified[DownloadAbi.INDEPENDENT]?.let { return it }
                status("No verified ARM64-compatible variant found")
            }
            verified[abi]?.let {
                status("Using previously verified ${abi.label} fallback")
                return it
            }
            for (candidate in pending[abi]?.values.orEmpty().toList()) {
                status("Trying ${abi.label} fallback")
                val result = attempt(candidate) { transfer(candidate, abi) } ?: continue
                if (result.abi <= abi) return result.file
            }
        }
        return null
    }
}
