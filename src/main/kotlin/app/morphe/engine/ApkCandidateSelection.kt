package app.morphe.engine

import app.morphe.engine.apk.DownloadAbi
import app.morphe.engine.config.architectures
import java.io.File
import java.io.IOException

/** Stores verified files and deferred links for a single download request. */
internal class ApkCandidateSelection(
    private val checkActive: () -> Unit,
    private val status: (String) -> Unit,
    private val order: List<DownloadAbi> = app.morphe.engine.config.AutoMorpheOptions().architectures(),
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

    class Deferred(val hint: DownloadAbi) : IOException(hint.label)

    private val architectures = mutableMapOf<File, DownloadAbi>()
    private val attempted = mutableSetOf<String>()
    private val actedOn = mutableSetOf<String>()
    private val verified = mutableMapOf<DownloadAbi, File>()
    private val pending = linkedMapOf<String, Candidate>()

    private fun rank(abi: DownloadAbi) = when (abi) {
        DownloadAbi.UNKNOWN -> 0
        else -> order.indexOf(abi).takeIf { it >= 0 } ?: Int.MAX_VALUE
    }

    fun ranked(candidates: List<Candidate>): List<Candidate> =
        candidates.sortedWith(compareBy<Candidate> { if (it.abi == DownloadAbi.UNKNOWN) 1 else rank(it.abi) }.thenBy { !it.preferredBuild })

    fun cache(file: Verified) {
        checkActive()
        architectures[file.file] = file.abi
        verified.putIfAbsent(file.abi, file.file)
    }

    fun architectureOf(file: File): DownloadAbi = architectures.getValue(file)

    fun cachedSelection(): File? =
        verified[order.firstOrNull()]

    fun consider(candidate: Candidate): File? {
        checkActive()
        // Preserve the resolver and metadata associated with a deferred URL.
        if (candidate.key in attempted || candidate.key in pending) return null
        status("Candidate architecture: ${candidate.abi.label} (${candidate.key.substringBefore('?')})")
        if (candidate.abi != DownloadAbi.UNKNOWN && candidate.abi !in order) return null
        if (rank(candidate.abi) > 0) {
            defer(candidate)
            return null
        }
        val selection = transfer(candidate, DownloadAbi.UNKNOWN) ?: return null
        return selection.file.takeIf { selection.abi == order.first() }
    }

    private fun defer(candidate: Candidate) {
        if (candidate.abi in order && pending.putIfAbsent(candidate.key, candidate) == null) {
            onDeferred(candidate)
            status("Deferred variant: ${candidate.abi.label}")
        }
    }

    private fun transfer(candidate: Candidate, limit: DownloadAbi): Verified? {
        checkActive()
        if (!attempted.add(candidate.key)) return null
        val result = try {
            candidate.download(limit)
        } catch (deferred: Deferred) {
            attempted.remove(candidate.key)
            defer(candidate.copy(abi = deferred.hint))
            return null
        }
        checkActive()
        if (result.abi !in order) {
            throw IOException("Rejected archive: ${result.abi.label}")
        }
        cache(result)
        status("Architecture verified: ${result.abi.label}")
        if (result.abi != order.first() && limit == DownloadAbi.UNKNOWN) {
            onDeferred(candidate)
            status("Verified fallback: ${result.abi.label}")
        }
        return result
    }

    /** Prevents aliases and redirects from transferring the same final payload twice. */
    fun startPayload(url: String): Boolean = actedOn.add(url)

    fun fallback(attempt: (Candidate, () -> Verified?) -> Verified?): File? {
        checkActive()
        for (abi in order) {
            verified[abi]?.let { return it }
            for (candidate in pending.values.filter { it.abi == abi }) {
                checkActive()
                status("Trying fallback: ${abi.label}")
                pending.remove(candidate.key)
                val result = attempt(candidate) { transfer(candidate, abi) } ?: continue
                if (rank(result.abi) <= rank(abi)) return result.file
            }
        }
        return null
    }
}
