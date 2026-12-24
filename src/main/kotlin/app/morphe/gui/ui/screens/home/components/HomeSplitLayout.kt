/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.gui.ui.screens.home.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import app.morphe.gui.ui.screens.home.yourStates
import app.morphe.gui.ui.screens.home.yourApps
import app.morphe.gui.ui.screens.home.yourUpdates
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import app.morphe.engine.DownloadFailure
import app.morphe.engine.RecommendedApkDownloader
import app.morphe.engine.config.ApkChannel
import app.morphe.engine.DownloadSourceState
import app.morphe.engine.util.Logger
import app.morphe.engine.model.SupportedApp
import app.morphe.gui.util.LocalPatchSourceHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import app.morphe.engine.util.PatchSourceHeaders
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
    val downloader = rememberApkDownloader()
    val downloadVersion: (SupportedApp, String?, String?) -> Unit = { app, version, url ->
        downloader.start(app, version, url, onVerified = onDownloadedApk)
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
                patchedStates = remember(uiState.patchedStates, uiState.indexedInputs) {
                    uiState.yourStates()
                },
                yourApps = remember(uiState.patchedRecords, uiState.indexedInputs) { uiState.yourApps() },
                onLoadInput = onDownloadedApk,
                deviceAppInfo = uiState.deviceAppInfo,
                updateInfoByPackage = remember(uiState.updateInfoByPackage, uiState.indexedInputs) { uiState.yourUpdates() },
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
                val currentDownload = downloader.status
                if (currentDownload != null) {
                    Box(Modifier.widthIn(max = 500.dp).fillMaxWidth()) {
                        ApkDownloadCard(currentDownload) {
                            downloader.cancel()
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

@Composable
internal fun rememberApkDownloader(): ApkDownloader {
    val scope = rememberCoroutineScope()
    val headers = rememberUpdatedState(LocalPatchSourceHeader.current)
    return remember(scope) { ApkDownloader(scope) { headers.value(it) } }
}

internal class ApkDownloader(
    private val scope: CoroutineScope,
    private val headers: (String) -> PatchSourceHeaders?,
) {
    var status by mutableStateOf<ApkDownloadStatus?>(null)
        private set
    private var job: Job? = null
    val busy get() = status?.failed == false

    fun cancel() {
        job?.cancel()
        status = null
    }

    fun start(
        app: SupportedApp,
        version: String?,
        url: String?,
        channel: ApkChannel? = null,
        onVerified: (File) -> Unit,
    ) {
        if (job?.isActive == true) return
        val current = ApkDownloadStatus(app, version)
        status = current
        job = scope.launch {
            try {
                val source: (String, DownloadSourceState) -> Unit = { name, state ->
                    scope.launch { current.sourceChanged(name, state) }
                }
                val progress: (Long, Long?) -> Unit = { received, total ->
                    scope.launch {
                        current.received = received
                        current.total = total
                    }
                }
                val check: (Int, Int) -> Unit = { index, count ->
                    scope.launch { current.checking(index, count) }
                }
                val apk = if (channel == null) {
                    RecommendedApkDownloader.download(app, version, url, patchSourceHeaders = headers(app.packageName),
                        onSource = source, onProgress = progress)
                } else {
                    RecommendedApkDownloader.update(app, channel, headers(app.packageName), progress, source, current::beginVersion, check)
                }
                if (status === current) {
                    status = null
                    onVerified(apk)
                }
            } catch (cancelled: CancellationException) {
                if (status === current) status = null
                throw cancelled
            } catch (error: Exception) {
                Logger.error("AutoMorphe download failed", error)
                current.mirrorPage = (error as? DownloadFailure)?.mirrorPage
                current.failed = true
            }
        }
    }
}
