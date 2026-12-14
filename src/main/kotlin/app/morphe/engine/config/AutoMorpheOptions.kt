package app.morphe.engine.config

import kotlinx.serialization.Serializable

/** Shared by single downloads, the batch queue and patch history. */
@Serializable
data class AutoMorpheOptions(
    val browserFirst: Boolean = false,
    val showUnpatched: Boolean = true,
    val reuseDownloads: Boolean = true,
    val searchOtherSources: Boolean = true,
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
