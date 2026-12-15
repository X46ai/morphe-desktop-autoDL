package app.morphe.engine.config

import kotlinx.serialization.Serializable

/** Shared by single downloads, the batch queue and patch history. */
@Serializable
data class AutoMorpheOptions(
    val browserFirst: Boolean = false,
    val showUnpatched: Boolean = true,
    val reuseDownloads: Boolean = true,
    val searchOtherSources: Boolean = true,
    val providerOrder: List<String> = emptyList(),
    val disabledProviders: Set<String> = emptySet(),
    val abiOrder: List<String> = emptyList(),
    val disabledAbis: Set<String> = setOf("X86_64", "X86"),
    val patchChannel: ApkChannel = ApkChannel.STABLE,
    val batchChannel: ApkChannel = ApkChannel.STABLE_THEN_PRERELEASE,
    val prereleaseFallback: Boolean = true,
    val targetSdk: Int = 0,
    val readTimeoutSeconds: Int = 30,
    val pruneOriginals: Boolean = true,
    val downloadAll: Boolean = false,
    val batchDelaySeconds: Int = 0,
    val continueAfterFailure: Boolean = true,
) {
    val readTimeoutMillis: Int get() = readTimeoutSeconds.coerceIn(5, 180) * 1000
    val batchDelayMillis: Long get() = batchDelaySeconds.coerceIn(0, 60) * 1000L
}
