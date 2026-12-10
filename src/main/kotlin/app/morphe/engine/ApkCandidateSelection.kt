package app.morphe.engine

import app.morphe.engine.apk.DownloadAbi
import java.io.File
import java.io.IOException

/** Stores verified files and deferred links for a single download request. */
internal class ApkCandidateSelection(
    private val checkActive: () -> Unit,
    private val status: (String) -> Unit,
    private val onDeferred: (Candidate) -> Unit = {},
) {
    data class Verified(val file: File, val abi: DownloadAbi)
    data class Candidate(
        val key: String,
        val abi: DownloadAbi,
        val preferredBuild: Boolean = false,
        val source: String? = null,
        val download: (DownloadAbi) -> Verified,
    )

    class DeferredArm32 : IOException(DownloadAbi.ARM32.label)

    private val architectures = mutableMapOf<File, DownloadAbi>()
    private val attempted = mutableSetOf<String>()
    private val actedOn = mutableSetOf<String>()
    private val verified = mutableMapOf<DownloadAbi, File>()
    private val pendingArm32 = linkedMapOf<String, Candidate>()

    fun ranked(candidates: List<Candidate>): List<Candidate> =
        candidates.sortedWith(compareBy<Candidate> { it.abi }.thenBy { !it.preferredBuild })

    fun cache(file: Verified) {
        checkActive()
        architectures[file.file] = file.abi
        verified.putIfAbsent(file.abi, file.file)
    }

    fun architectureOf(file: File): DownloadAbi = architectures.getValue(file)

    fun cachedSelection(): File? =
        verified[DownloadAbi.ARM64] ?: verified[DownloadAbi.UNIVERSAL] ?: verified[DownloadAbi.INDEPENDENT]

    fun consider(candidate: Candidate): File? {
        checkActive()
        // Preserve the resolver and metadata associated with a deferred URL.
        if (candidate.key in attempted || candidate.key in pendingArm32) return null
        status("Candidate architecture: ${candidate.abi.label} (${candidate.key.substringBefore('?')})")
        when (candidate.abi) {
            DownloadAbi.ARM32 -> {
                defer(candidate)
                return null
            }
            DownloadAbi.UNSUPPORTED -> {
                status("Rejected candidate: unsupported architecture")
                return null
            }
            else -> Unit
        }
        val limit = if (candidate.abi == DownloadAbi.UNIVERSAL) DownloadAbi.UNIVERSAL else DownloadAbi.UNKNOWN
        val selection = transfer(candidate, limit) ?: return null
        return selection.file.takeIf { selection.abi <= DownloadAbi.INDEPENDENT }
    }

    private fun defer(candidate: Candidate) {
        if (pendingArm32.putIfAbsent(candidate.key, candidate) == null) {
            onDeferred(candidate)
            status("Keeping armeabi-v7a link as fallback; continuing search for ARM64")
        }
    }

    private fun transfer(candidate: Candidate, limit: DownloadAbi): Verified? {
        checkActive()
        if (!attempted.add(candidate.key)) return null
        val result = try {
            candidate.download(limit)
        } catch (_: DeferredArm32) {
            attempted.remove(candidate.key)
            defer(candidate)
            return null
        }
        checkActive()
        if (result.abi == DownloadAbi.UNKNOWN || result.abi == DownloadAbi.UNSUPPORTED) {
            throw IOException("Rejected archive: ${result.abi.label}")
        }
        cache(result)
        status("Architecture verified: ${result.abi.label}")
        if (result.abi == DownloadAbi.ARM32 && limit == DownloadAbi.UNKNOWN) {
            onDeferred(candidate)
            status("Keeping verified ARM32 file as fallback; continuing search for ARM64")
        }
        return result
    }

    /** Prevents aliases and redirects from transferring the same final payload twice. */
    fun startPayload(url: String): Boolean = actedOn.add(url)

    fun fallback(attempt: (Candidate, () -> Verified?) -> Verified?): File? {
        checkActive()
        status("No verified ARM64-compatible variant found")
        verified[DownloadAbi.ARM32]?.let {
            status("Using previously verified armeabi-v7a fallback")
            return it
        }
        for (candidate in pendingArm32.values.toList()) {
            status("Trying armeabi-v7a fallback")
            attempt(candidate) { transfer(candidate, DownloadAbi.ARM32) }?.let { return it.file }
        }
        return null
    }
}
