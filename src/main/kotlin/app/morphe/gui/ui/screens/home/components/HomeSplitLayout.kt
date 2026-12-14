/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.gui.ui.screens.home.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import app.morphe.engine.RecommendedApkDownloader
import app.morphe.engine.util.Logger
import app.morphe.engine.model.SupportedApp
import app.morphe.gui.util.LocalPatchSourceHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import app.morphe.engine.model.PatchedAppRecord
import app.morphe.gui.ui.screens.home.HomeUiState

@Composable
internal fun HomeSplitLayout(
    uiState: HomeUiState,
    padding: Dp,
    sourceNamesByPackage: Map<String, List<String>>,
    patchSourcesForSelectedApk: List<String>,
    patchesLoaded: Boolean,
    onSortModeChange: (HomeAppSortMode) -> Unit,
    onShowDetail: (PatchedAppRecord) -> Unit,
    onFilterChange: (AppListFilter) -> Unit,
    onPinFilter: (AppListFilter) -> Unit,
    onRetry: () -> Unit,
    onManageSources: () -> Unit,
    onClearClick: () -> Unit,
    onChangeClick: () -> Unit,
    onContinueClick: () -> Unit,
    selectedPatchSource: String? = null,
    onSelectPatchSource: ((String) -> Unit)? = null,
    isSimple: Boolean = false,
    hasPendingBatchQueue: Boolean = false,
    isBatchRunning: Boolean = false,
    onPatchOutdatedAll: () -> Unit = {},
    onDownloadedApk: (File) -> Unit = {},
    onBatchPatchSelected: (List<String>) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val patchSourceHeaders = LocalPatchSourceHeader.current
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var downloadStatus by remember { mutableStateOf<ApkDownloadStatus?>(null) }

    val downloadVersion: (SupportedApp, String?, String?) -> Unit = { app, version, originalUrl ->
        if (downloadJob == null) {
            val status = ApkDownloadStatus(app, version)
            downloadStatus = status
            downloadJob = scope.launch {
                try {
                    val apk = RecommendedApkDownloader.download(
                        app = app,
                        version = version,
                        originalUrl = originalUrl,
                        patchSourceHeaders = patchSourceHeaders(app.packageName),
                        onSource = { source, state -> scope.launch { status.sourceChanged(source, state) } },
                        onProgress = { received, total -> scope.launch {
                            status.received = received
                            status.total = total
                        } },
                    )
                    Logger.info("autoDL loading verified APK for patching: ${apk.absolutePath}")
                    onDownloadedApk(apk)
                    downloadStatus = null
                } catch (cancelled: CancellationException) {
                    downloadStatus = null
                    throw cancelled
                } catch (error: Exception) {
                    Logger.error("autoDL download failed", error)
                    status.failed = true
                } finally {
                    downloadJob = null
                }
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .padding(
                start = 10.dp,
                end = padding,
                top = 4.dp,
                bottom = padding,
            ),
        contentAlignment = Alignment.Center,
    ) {
        val bodyViewport = this.maxHeight
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(padding),
            verticalAlignment = Alignment.Top,
        ) {
            SupportedAppsListPane(
                supportedApps = uiState.supportedApps,
                patchedStates = remember(uiState.patchedStates, uiState.updateInfoByPackage) {
                    uiState.patchedStates.mapValues { (pkg, state) ->
                        uiState.updateInfoByPackage[pkg]?.updateState ?: state
                    }
                },
                patchedRecords = uiState.patchedRecords,
                deviceAppInfo = uiState.deviceAppInfo,
                updateInfoByPackage = uiState.updateInfoByPackage,
                selectedApk = uiState.apkInfo,
                sortMode = uiState.sortMode,
                onSortModeChange = onSortModeChange,
                onShowDetail = onShowDetail,
                filter = uiState.appListFilter,
                onFilterChange = onFilterChange,
                pinnedFilter = uiState.pinnedAppListFilter,
                onPinFilter = onPinFilter,
                sourceNamesByPackage = sourceNamesByPackage,
                isLoading = uiState.isLoadingPatches,
                loadError = uiState.patchLoadError,
                onRetry = onRetry,
                onManageSources = onManageSources,
                isSimple = isSimple,
                onPatchOutdatedAll = onPatchOutdatedAll,
                onDownloadVersion = downloadVersion,
                onBatchPatchSelected = onBatchPatchSelected,
                hasPendingBatchQueue = hasPendingBatchQueue,
                isBatchRunning = isBatchRunning,
                modifier = Modifier
                    .weight(1.2f)
                    .heightIn(max = bodyViewport),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .align(Alignment.CenterVertically)
                    .heightIn(max = bodyViewport)
                    .padding(top = 16.dp)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val currentDownload = downloadStatus
                if (currentDownload != null) {
                    Box(Modifier.widthIn(max = 500.dp).fillMaxWidth()) {
                        ApkDownloadCard(currentDownload) {
                            if (currentDownload.failed) downloadStatus = null else downloadJob?.cancel()
                        }
                    }
                } else {
                    MiddleContent(
                        uiState = uiState,
                        patchesLoaded = patchesLoaded,
                        onClearClick = onClearClick,
                        onChangeClick = onChangeClick,
                        onContinueClick = onContinueClick,
                        patchSourceNames = patchSourcesForSelectedApk,
                        selectedPatchSource = selectedPatchSource,
                        onSelectPatchSource = onSelectPatchSource,
                        isSimple = isSimple,
                    )
                }
            }
        }
    }
}
