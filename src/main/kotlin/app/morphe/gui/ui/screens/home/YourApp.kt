package app.morphe.gui.ui.screens.home

import app.morphe.engine.apk.ApkRegistry
import app.morphe.engine.model.PatchedAppRecord
import app.morphe.engine.model.SupportedApp
import app.morphe.engine.util.isNewerVersion
import app.morphe.patcher.patch.FormFactor
import app.morphe.engine.config.EngineConfigRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** A list item, never written to patch history. */
data class YourApp(
    val packageName: String,
    val displayName: String,
    val apkVersion: String,
    val inputApkPath: String,
    val formFactor: FormFactor?,
    val history: PatchedAppRecord? = null,
) {
    val installedAppName: String get() = history?.installedAppName ?: displayName

    constructor(record: PatchedAppRecord) : this(
        record.packageName, record.displayName, record.apkVersion, record.inputApkPath, record.formFactor, record
    )
}

data class IndexedApp(val row: YourApp, val update: RecallUpdateInfo)

internal fun indexedApps(
    registry: ApkRegistry,
    apps: List<SupportedApp>,
    history: List<PatchedAppRecord>,
): Map<String, IndexedApp> {
    val patched = history.mapTo(mutableSetOf()) { it.packageName }
    return registry.bestInputs(apps, patched).mapNotNull { (app, input) ->
        val pkg = app.packageName
        val version = input.versionName ?: return@mapNotNull null
        val (suggested, channel) = suggestedAppVersion(app, version)
        pkg to IndexedApp(
            YourApp(pkg, app.displayName, version, input.file.path, app.formFactor),
            RecallUpdateInfo(
                sources = emptyList(), appUsedVersion = version, appChannel = channel,
                appSuggestedVersion = suggested, appOutdated = isNewerVersion(suggested, version),
                latestStableVersion = app.recommendedVersion,
                stableUpdateAvailable = isNewerVersion(app.recommendedVersion, version),
            ),
        )
    }.toMap()
}

internal fun HomeUiState.yourApps(): List<YourApp> =
    (patchedRecords.map(::YourApp) + indexedInputs.values.map { it.row }).distinctBy { it.packageName }

internal fun HomeUiState.yourUpdates() =
    indexedInputs.mapValues { it.value.update } + updateInfoByPackage

internal fun HomeUiState.yourStates() = patchedStates + indexedInputs.keys
    .filter { (patchedStates[it] ?: PatchedAppState.NEVER_PATCHED) == PatchedAppState.NEVER_PATCHED }
    .associateWith { PatchedAppState.READY }

/** Refresh on startup, source changes, first patch and verified input changes. */
internal suspend fun observeIndexedInputs(
    state: MutableStateFlow<HomeUiState>,
    registry: ApkRegistry,
    showUnpatched: Flow<Boolean> = EngineConfigRepository.shared.configFlow
        .map { it?.autoMorphe?.showUnpatched ?: true }.distinctUntilChanged(),
) {
    state.map { it.supportedApps to it.patchedRecords }.distinctUntilChanged()
        .combine(registry.changes) { catalog, _ -> catalog }
        .combine(showUnpatched) { catalog, show -> catalog to show }
        .collect { (catalog, show) ->
            val (apps, records) = catalog
            val inputs = if (!show) emptyMap() else withContext(Dispatchers.IO) { indexedApps(registry, apps, records) }
            state.update { current ->
                if (current.supportedApps == apps && current.patchedRecords == records)
                    current.copy(indexedInputs = inputs)
                else current
            }
        }
}
