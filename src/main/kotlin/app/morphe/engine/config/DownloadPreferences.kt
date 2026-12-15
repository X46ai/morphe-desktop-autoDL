package app.morphe.engine.config

import app.morphe.engine.apk.DownloadAbi
import app.morphe.engine.model.SupportedApp
import kotlinx.coroutines.CancellationException
import java.io.IOException

enum class ApkChannel { STABLE, PRERELEASE, STABLE_THEN_PRERELEASE }

internal enum class ApkProvider(val title: String, vararg val domains: String) {
    ORIGINAL("Morphe original link"),
    APKPURE("APKPure", "apkpure.com", "apkpure.net", "winudf.com"),
    APKMIRROR("APKMirror", "apkmirror.com"),
    UPTODOWN("Uptodown", "uptodown.com"),
    FDROID("F-Droid", "f-droid.org"),
    APTOIDE("Aptoide", "aptoide.com"),
    OFFICIAL("Official apps registry"),
    GITHUB("GitHub Releases", "github.com", "githubusercontent.com");

    companion object {
        fun forHost(host: String) = entries.firstOrNull { provider ->
            provider.domains.any { host == it || host.endsWith(".$it") }
        }
    }
}

internal val defaultAbis = listOf(DownloadAbi.ARM64, DownloadAbi.UNIVERSAL,
    DownloadAbi.INDEPENDENT, DownloadAbi.ARM32, DownloadAbi.X86_64, DownloadAbi.X86)

internal fun <T : Enum<T>> List<T>.orderedBy(ids: List<String>) =
    sortedBy { ids.indexOf(it.name).takeIf { pos -> pos >= 0 } ?: Int.MAX_VALUE }

internal fun AutoMorpheOptions.providers() = ApkProvider.entries.orderedBy(providerOrder)
    .filter { it.name !in disabledProviders && (searchOtherSources || it == ApkProvider.ORIGINAL) }

internal fun AutoMorpheOptions.architectures() = defaultAbis.orderedBy(abiOrder)
    .filterNot { it.name in disabledAbis }

internal data class ApkTarget(val version: String?, val url: String?, val prerelease: Boolean)

internal fun SupportedApp.updateTargets(channel: ApkChannel): List<ApkTarget> {
    val stable = recommendedVersion ?: SupportedApp.getRecommendedVersion(supportedVersions)
    val preview = SupportedApp.getRecommendedVersion(experimentalVersions)
    val unrestricted = stable == null && preview == null
    return buildList {
        if (channel != ApkChannel.PRERELEASE && (stable != null || unrestricted))
            add(ApkTarget(stable, apkDownloadUrl ?: downloadUrl(stable ?: "any"), false))
        if (channel != ApkChannel.STABLE && (preview != null || unrestricted))
            add(ApkTarget(preview, experimentalDownloadUrl ?: downloadUrl(preview), true))
    }
}

/** Only an exhausted download search can trigger a channel fallback. */
internal suspend fun <T> tryTargets(targets: List<ApkTarget>, fetch: suspend (ApkTarget) -> T): T {
    var previous: IOException? = null
    for (target in targets) {
        try {
            return fetch(target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            previous?.let { error.addSuppressed(it) }
            previous = error
        }
    }
    throw previous ?: IOException("No supported APK for the selected release channel")
}
