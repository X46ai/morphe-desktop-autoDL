/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine

import app.morphe.engine.network.AccessTokens
import app.morphe.engine.network.TokenHost
import app.morphe.engine.util.Logger
import app.morphe.engine.util.normalizeVersion
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Properties
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Release channels supported for update checking. */
enum class ReleaseChannel { STABLE, DEV }

data class UpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val crossesDevToStable: Boolean,
    val downloadLink: String,
    val assetDownloadUrl: String = UpdateChecker.defaultAssetDownloadUrl(latestVersion),
    val assetName: String = UpdateChecker.defaultAssetName(latestVersion),
    val assetSizeBytes: Long? = null,
    val assetSha256: String? = null,
)

/** Outcome of checking GitHub for a newer Desktop release. */
sealed interface AppUpdateCheck {
    data object UpToDate : AppUpdateCheck
    data class Available(val info: UpdateInfo) : AppUpdateCheck
    data object Failed : AppUpdateCheck
}

object UpdateChecker {
    const val REPO = "X46ai/morphe-desktop-autoDL"
    private const val REQUEST_TIMEOUT_SECONDS = 12L
    private val tagPattern = Regex("""v[0-9]+[.][0-9]+[.][0-9]+(-[A-Za-z0-9.-]+)?""")
    private val desktopName = Regex("""morphe-desktop-[0-9]+[.][0-9]+[.][0-9]+(-[A-Za-z0-9.-]+)?""")

    private val httpClient: HttpClient by lazy {
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
            .build()
    }

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    @Serializable
    private data class GitHubTagRelease(
        @SerialName("tag_name") val tag: String,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val assets: List<GitHubTagAsset> = emptyList(),
    )

    @Serializable
    private data class GitHubTagAsset(
        val name: String,
        val digest: String? = null,
        val size: Long = 0L,
    )

    fun autoDLVersion(): String? = javaClass.getResourceAsStream("/app/morphe/cli/version.properties")
        ?.use { stream -> Properties().apply { load(stream) }.getProperty("autoDLVersion") }

    fun defaultAssetName(version: String): String =
        "AutoMorphe-${version.normalizeVersion()}.jar"

    fun defaultAssetDownloadUrl(version: String): String =
        "https://github.com/$REPO/releases/download/v${version.normalizeVersion()}/${defaultAssetName(version)}"

    fun releasePageUrl(version: String): String =
        "https://github.com/$REPO/releases/tag/v${version.normalizeVersion()}"

    fun upstreamVersion(): String? = javaClass.getResourceAsStream("/app/morphe/cli/version.properties")
        ?.use { stream -> Properties().apply { load(stream) }.getProperty("upstreamVersion") }

    private val appTag = Regex("""([0-9]+[.][0-9]+[.][0-9]+)(?:-b([1-9][0-9]*))?""")

    // Compare beta counters numerically and rank a stable build above its betas.
    internal fun compareAppVersions(a: String, b: String): Int {
        val left = appTag.matchEntire(a.normalizeVersion())
        val right = appTag.matchEntire(b.normalizeVersion())
        if (left == null || right == null) {
            return app.morphe.patcher.patch.compareVersions(a.normalizeVersion(), b.normalizeVersion())
        }
        val upstream = app.morphe.patcher.patch.compareVersions(left.groupValues[1], right.groupValues[1])
        if (upstream != 0) return upstream
        val x = left.groups[2]?.value
        val y = right.groups[2]?.value
        if (x == null) return if (y == null) 0 else 1
        if (y == null) return -1
        return x.length.compareTo(y.length).takeIf { it != 0 } ?: x.compareTo(y)
    }

    // The GitHub prerelease flag determines channel eligibility.
    internal fun resolveRelease(body: String, current: String, channel: ReleaseChannel): AppUpdateCheck {
        val releases = json.decodeFromString<List<GitHubTagRelease>>(body)
        val release = releases.filter {
            !it.draft && (!it.prerelease || channel == ReleaseChannel.DEV) && tagPattern.matches(it.tag)
        }.maxWithOrNull { a, b ->
            compareAppVersions(a.tag, b.tag)
        } ?: return AppUpdateCheck.UpToDate
        val latest = release.tag.normalizeVersion()
        if (compareAppVersions(latest, current) <= 0) return AppUpdateCheck.UpToDate
        val preferred = release.assets.filter { it.name == defaultAssetName(latest) }
        val asset = if (preferred.isNotEmpty()) preferred.singleOrNull() ?: return AppUpdateCheck.Failed
        else release.assets.singleOrNull {
            val suffix = "-autoDL-${release.tag}.jar"
            it.name.endsWith(suffix) && desktopName.matches(it.name.removeSuffix(suffix))
        } ?: return AppUpdateCheck.Failed
        val digest = asset.digest?.takeIf { it.matches(Regex("sha256:[0-9a-f]{64}")) }
            ?.substringAfter(':') ?: return AppUpdateCheck.Failed
        return AppUpdateCheck.Available(
            UpdateInfo(
                currentVersion = current,
                latestVersion = latest,
                crossesDevToStable = false,
                downloadLink = releasePageUrl(latest),
                assetDownloadUrl = "https://github.com/$REPO/releases/download/${release.tag}/${asset.name}",
                assetName = asset.name,
                assetSizeBytes = asset.size,
                assetSha256 = digest,
            )
        )
    }

    fun checkStatus(channel: ReleaseChannel? = null): AppUpdateCheck {
        val current = autoDLVersion() ?: return AppUpdateCheck.Failed
        return try {
            val builder = HttpRequest.newBuilder(URI("https://api.github.com/repos/$REPO/releases"))
                .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
                .header("Accept", "application/vnd.github+json")
                .header("Cache-Control", "no-cache")
            runCatching { runBlocking { AccessTokens.shared.usable(TokenHost.GITHUB) } }.getOrNull()
                ?.let { builder.header("Authorization", "Bearer $it") }
            val response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) return AppUpdateCheck.Failed
            val defaultChannel = if (appTag.matchEntire(current)?.groups?.get(2) != null) ReleaseChannel.DEV else ReleaseChannel.STABLE
            resolveRelease(response.body(), current, channel ?: defaultChannel)
        } catch (ex: Exception) {
            Logger.debug("Could not check for AutoMorphe update: $ex")
            AppUpdateCheck.Failed
        }
    }

    /** Checks GitHub for newer versions on [channel], returning [UpdateInfo] only when an update is available. */
    fun checkInfo(channel: ReleaseChannel? = null): UpdateInfo? =
        (checkStatus(channel) as? AppUpdateCheck.Available)?.info

    /** Reads the current build version from bundled properties, or null if missing. */
    fun currentVersion(): String? = javaClass.getResourceAsStream("/app/morphe/cli/version.properties")
        ?.use { stream ->
            Properties().apply { load(stream) }.getProperty("version")
        }

    /** Formats update notification message string, or null if up to date. */
    fun check(): String? {
        val info = checkInfo() ?: return null
        val trackChangesMessage = if (info.crossesDevToStable) {
            "\nNotice: The latest CLI is a stable release. Updating to that will stop dev " +
                    "update notifications. To keep receiving dev updates, skip stable update " +
                    "and wait for the next dev release."
        } else ""

        return "Update available: v${info.latestVersion} (current: v${info.currentVersion})" +
                "$trackChangesMessage\nRun 'automorphe utility update' or download from ${info.downloadLink}"
    }
}
