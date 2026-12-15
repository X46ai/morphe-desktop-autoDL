package app.morphe.desktop.command

import app.morphe.engine.apk.DownloadAbi
import app.morphe.engine.config.*
import app.morphe.engine.util.PortablePaths
import app.morphe.gui.data.model.AppConfig
import app.morphe.gui.data.model.MorpheFill
import app.morphe.gui.data.repository.LanguageRepository
import java.io.File
import kotlinx.serialization.json.*

internal val settingsJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
    classDiscriminator = "#kind"
}

internal data class Preferences(val gui: AppConfig, val engine: EngineConfig) {
    val am get() = engine.autoMorphe
    fun auto(options: AutoMorpheOptions) = copy(engine = engine.copy(autoMorphe = options))
}

internal class Setting(
    val row: String,
    val name: String,
    val values: String,
    val example: String,
    val secret: Boolean = false,
    val read: Preferences.() -> String,
    val write: Preferences.(String) -> Preferences,
) {
    fun command(jar: String) = "java -jar $jar settings set $name $example"
    fun apply(state: Preferences, value: String): Preferences {
        require(value.isNotBlank() && '\u0000' !in value)
        return write(state, value)
    }
}

private fun String.choice(options: String): String = options.split(' ').first { it.equals(this, true) }
private fun String.toggle() = choice("on off") == "on"
private fun Boolean.display() = if (this) "on" else "off"
private fun String.path() = if (this == "default") null else PortablePaths.storableForm(File(this).absolutePath)
private fun String.color(): Int {
    require(matches(Regex("[a-fA-F0-9]{6}")))
    return 0xff000000.toInt() or toInt(16)
}
private fun String.ordered(options: Collection<String>): List<String> =
    split(',').map { token -> options.first { it.equals(token.trim(), true) } }
        .also { require(it.distinct().size == it.size) }

private val sources = ApkProvider.entries.associateBy { it.name.lowercase() }
private val variants = defaultAbis.associateBy {
    when (it) {
        DownloadAbi.UNIVERSAL -> "universal"
        DownloadAbi.INDEPENDENT -> "independent"
        else -> it.label
    }
}
private val channels = mapOf("stable" to ApkChannel.STABLE, "prerelease" to ApkChannel.PRERELEASE,
    "stable-then-prerelease" to ApkChannel.STABLE_THEN_PRERELEASE)

internal val settingCatalog = buildList<Setting> {
    fun option(row: String, name: String, values: String, example: String,
               read: Preferences.() -> String, write: Preferences.(String) -> Preferences) {
        add(Setting(row, name, values, example, false, read, write))
    }
    fun toggle(row: String, name: String, read: Preferences.() -> Boolean, write: Preferences.(Boolean) -> Preferences) =
        option(row, name, "on off", "on", { read().display() }) { write(it.toggle()) }
    fun choice(row: String, name: String, values: String, read: Preferences.() -> String, write: Preferences.(String) -> Preferences) =
        option(row, name, values, values.substringBefore(' '), read) { write(it.choice(values)) }

    // AutoMorphe
    toggle("am_browserfirst", "download-on-left-click", { !am.browserFirst }) { auto(am.copy(browserFirst = !it)) }
    toggle("am_showunpatched", "show-unpatched", { am.showUnpatched }) { auto(am.copy(showUnpatched = it)) }
    toggle("am_reusedownloads", "reuse-downloads", { am.reuseDownloads }) { auto(am.copy(reuseDownloads = it)) }
    toggle("am_prereleasefallback", "prerelease-fallback", { am.prereleaseFallback }) { auto(am.copy(prereleaseFallback = it)) }
    toggle("am_pruneoriginals", "prune-originals", { am.pruneOriginals }) { auto(am.copy(pruneOriginals = it)) }
    toggle("am_downloadall", "download-all", { am.downloadAll }) { auto(am.copy(downloadAll = it)) }
    toggle("am_continueafterfailure", "continue-after-failure", { am.continueAfterFailure }) { auto(am.copy(continueAfterFailure = it)) }
    choice("am_targetsdk", "target-sdk", "0 26 27 28 29 30 31 32 33 34 35 36 37", { am.targetSdk.toString() }) {
        auto(am.copy(targetSdk = it.toInt()))
    }
    choice("am_readtimeoutseconds", "read-timeout-seconds", "15 30 45 60 90 120 180", { am.readTimeoutSeconds.toString() }) {
        auto(am.copy(readTimeoutSeconds = it.toInt()))
    }
    choice("am_batchdelayseconds", "batch-delay-seconds", "0 1 2 5 10 15 30 60", { am.batchDelaySeconds.toString() }) {
        auto(am.copy(batchDelaySeconds = it.toInt()))
    }
    choice("am_patch_channel", "patch-channel", channels.keys.joinToString(" "),
        { channels.entries.first { it.value == am.patchChannel }.key }) {
        auto(am.copy(patchChannel = channels.getValue(it)))
    }
    choice("am_batch_channel", "batch-channel", channels.keys.joinToString(" "),
        { channels.entries.first { it.value == am.batchChannel }.key }) {
        auto(am.copy(batchChannel = channels.getValue(it)))
    }
    option("am_sources", "download-sources", "CSV " + sources.keys.joinToString(" "), sources.keys.take(3).joinToString(","),
        { am.providers().joinToString(",") { item -> sources.entries.first { it.value == item }.key } }) { value ->
        val active = value.ordered(sources.keys).map { sources.getValue(it).name }
        val inactive = sources.values.map { it.name }.toSet() - active.toSet()
        auto(am.copy(searchOtherSources = true, providerOrder = active + inactive, disabledProviders = inactive))
    }
    option("am_arch", "download-variants", "CSV " + variants.keys.joinToString(" "), variants.keys.take(3).joinToString(","),
        { am.architectures().joinToString(",") { item -> variants.entries.first { it.value == item }.key } }) { value ->
        val active = value.ordered(variants.keys).map { variants.getValue(it).name }
        val inactive = variants.values.map { it.name }.toSet() - active.toSet()
        auto(am.copy(abiOrder = active + inactive, disabledAbis = inactive))
    }

    // Appearance and system
    toggle("parallax", "enable-parallax", { gui.enableParallax }) { copy(gui = gui.copy(enableParallax = it)) }
    toggle("sharp_corners", "use-sharp-corners", { gui.useSharpCorners }) { copy(gui = gui.copy(useSharpCorners = it)) }
    toggle("outlines", "use-outlines", { gui.useOutlines }) { copy(gui = gui.copy(useOutlines = it)) }
    toggle("app_icons", "show-app-icons", { gui.showAppIcons }) { copy(gui = gui.copy(showAppIcons = it)) }
    toggle("more_apps", "show-more-apps-card", { gui.showMoreAppsCard }) { copy(gui = gui.copy(showMoreAppsCard = it)) }
    toggle("auto_cleanup", "auto-cleanup-temp-files", { engine.autoCleanupTempFiles }) { copy(engine = engine.copy(autoCleanupTempFiles = it)) }
    toggle("auto_start_adb", "auto-start-adb", { engine.autoStartAdb }) { copy(engine = engine.copy(autoStartAdb = it)) }
    toggle("auto_install_after_patching", "auto-install-after-patching", { engine.autoInstallAfterPatching }) { copy(engine = engine.copy(autoInstallAfterPatching = it)) }
    toggle("route_links", "auto-route-links-after-install", { engine.autoRouteLinksAfterInstall }) { copy(engine = engine.copy(autoRouteLinksAfterInstall = it)) }
    toggle("disable_stock_links", "disable-stock-links-after-install", { engine.disableStockLinksAfterInstall }) { copy(engine = engine.copy(disableStockLinksAfterInstall = it)) }
    toggle("developer_options", "developer-options", { engine.developerOptions }) { copy(engine = engine.copy(developerOptions = it)) }
    toggle("validate_fingerprints", "validate-fingerprints", { engine.validateFingerprints }) { copy(engine = engine.copy(validateFingerprints = it)) }
    toggle("verify_sdk", "verify-with-sdk", { engine.verifyWithSdk }) { copy(engine = engine.copy(verifyWithSdk = it)) }
    choice("theme_mode", "theme", "dark light amoled system",
        { gui.themePreference.lowercase() }) { copy(gui = gui.copy(themePreference = it.uppercase())) }
    choice("color_style", "color-style", "morphe monochrome",
        { gui.themeStyle.lowercase() }) { copy(gui = gui.copy(themeStyle = it.uppercase())) }
    choice("bg_type", "background", "none circles rings mesh space shapes snow grid particles lava matrix",
        { gui.backgroundType.lowercase() }) { copy(gui = gui.copy(backgroundType = it.uppercase())) }
    option("output_folder", "output-folder", "path / default", "default", { engine.defaultOutputDirectory ?: "default" }) {
        copy(engine = engine.copy(defaultOutputDirectory = it.path()))
    }
    option("sdk_path", "sdk-path", "path / default", "default", { engine.customAndroidSdkPath ?: "default" }) {
        copy(engine = engine.copy(customAndroidSdkPath = it.path()))
    }
    option("signing", "keystore", "path / default", "default", { engine.keystorePath ?: "default" }) {
        copy(engine = engine.copy(keystorePath = it.path()))
    }
    option("language", "language", "system / language tag", "nl-NL", { gui.language }) { value ->
        val code = if (value == "system") value else LanguageRepository().filterLanguages("", "en")
            .first { it.code.equals(value, true) }.code
        copy(gui = gui.copy(language = code))
    }
    option("accent_color", "accent", "RRGGBB / default", "3366FF",
        { gui.customAccentColorArgb?.let { "%06X".format(it and 0xffffff) } ?: "default" }) {
        copy(gui = gui.copy(customAccentColorArgb = if (it == "default") null else it.color()))
    }
    option("app_cards", "card-fill", "RRGGBB / default / accent / MorpheFill JSON", "3366FF",
        { gui.globalCardFill?.let { settingsJson.encodeToString(MorpheFill.serializer(), it) } ?: "default" }) {
        val fill = when {
            it == "default" -> null
            it == "accent" -> MorpheFill.Accent
            it.startsWith("{") -> settingsJson.decodeFromString(MorpheFill.serializer(), it)
            else -> MorpheFill.Solid(it.color())
        }
        if (fill is MorpheFill.Gradient) require(fill.stops.size >= 2 && fill.stops.all { stop -> stop.position in 0f..1f })
        copy(gui = gui.copy(globalCardFill = fill))
    }
    choice("update_channel", "update-channel", "stable dev off", { gui.updateChannelPreference?.lowercase() ?: "auto" }) {
        copy(gui = gui.copy(updateChannelPreference = it.uppercase(), userDidChooseUpdateChannel = true,
            dismissedUpdateVersion = null))
    }
    choice("save_original_apks", "keep-originals", "move copy off",
        { engine.saveOriginalApkMode()?.name?.lowercase() ?: "off" }) {
        copy(engine = engine.copy(saveOriginalApks = it != "off", moveOriginalApks = it == "move"))
    }
    toggle("expert_mode", "expert-mode", { !gui.useSimpleMode }) { copy(gui = gui.copy(useSimpleMode = !it)) }
    for (arch in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
        toggle(arch, "keep-$arch", { arch in engine.keepArchitectures }) {
            val keep = if (it) engine.keepArchitectures + arch else engine.keepArchitectures - arch
            copy(engine = engine.copy(keepArchitectures = keep))
        }
    }

    option("signing", "key-alias", "alias", "mykey", { engine.keystoreAlias }) {
        copy(engine = engine.copy(keystoreAlias = it))
    }
    fun secret(row: String, name: String, read: Preferences.() -> String?, write: Preferences.(String) -> Preferences) {
        add(Setting(row, name, "stdin / clear", "stdin", true,
            { if (read().isNullOrEmpty()) "unset" else "configured" }, write))
    }
    secret("signing", "keystore-password", { engine.keystorePassword }) {
        copy(engine = engine.copy(keystorePassword = it.ifEmpty { null }))
    }
    secret("signing", "key-password", { engine.keystoreEntryPassword }) {
        copy(engine = engine.copy(keystoreEntryPassword = it))
    }
    secret("access_tokens_editor", "github-token", { engine.gitHubPat }) {
        copy(engine = engine.copy(gitHubPat = it.trim()))
    }
    secret("access_tokens_editor", "gitlab-token", { engine.gitLabPat }) {
        copy(engine = engine.copy(gitLabPat = it.trim()))
    }
}
