/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.gui.ui.screens.home.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import app.morphe.engine.RecommendedApkDownloader
import app.morphe.engine.util.Logger
import app.morphe.engine.model.SupportedApp
import app.morphe.gui.ui.components.MorpheButton
import app.morphe.gui.ui.components.MorpheButtonSize
import app.morphe.gui.ui.components.MorpheButtonVariant
import app.morphe.gui.ui.theme.MorpheTheme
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
    var downloadingPackage by remember { mutableStateOf<String?>(null) }
    var downloadStatus by remember { mutableStateOf<String?>(null) }
    val downloadHistory = remember { mutableStateListOf<String>() }
    val statusScroll = rememberScrollState()
    LaunchedEffect(downloadHistory.size, downloadStatus, statusScroll.maxValue) {
        statusScroll.scrollTo(statusScroll.maxValue)
    }

    val downloadVersion: (SupportedApp, String?, String?) -> Unit = { app, version, originalUrl ->
        val versionLabel = version ?: "latest stable"
        if (downloadingPackage == null) {
            Logger.info("autoDL requested from app list: ${app.packageName}, version=$versionLabel")
            downloadHistory.clear()
            downloadingPackage = app.packageName
            downloadStatus = "Downloading ${app.displayName} $versionLabel..."
            downloadJob = scope.launch {
                var sourceStatus = "Resolving original Morphe link"
                try {
                    val apk = RecommendedApkDownloader.download(
                        app = app,
                        version = version,
                        originalUrl = originalUrl,
                        patchSourceHeaders = patchSourceHeaders(app.packageName),
                        onProgress = { received, total ->
                            scope.launch {
                                downloadStatus = if (total != null && total > 0) {
                                    "$sourceStatus\n${app.displayName} $versionLabel: ${received * 100 / total}%"
                                } else {
                                    "$sourceStatus\n${app.displayName} $versionLabel: ${received / 1024 / 1024} MiB"
                                }
                            }
                        },
                        onStatus = { status -> scope.launch {
                            sourceStatus = status
                            downloadHistory.add(status)
                            if (downloadHistory.size > 200) downloadHistory.removeAt(0)
                            downloadStatus = status
                        } },
                    )
                    Logger.info("autoDL loading verified APK for patching: ${apk.absolutePath}")
                    onDownloadedApk(apk)
                    downloadStatus = "Downloaded, verified and selected: ${apk.name}"
                } catch (cancelled: CancellationException) {
                    Logger.info("autoDL cancelled by user")
                    downloadStatus = "Download cancelled"
                    throw cancelled
                } catch (error: Exception) {
                    Logger.error("autoDL download failed", error)
                    downloadStatus = "Download failed: ${error.message ?: "unknown error"}"
                } finally {
                    downloadingPackage = null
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
                patchedStates = uiState.patchedStates,
                patchedRecords = uiState.patchedRecords,
                deviceAppInfo = uiState.deviceAppInfo,
                updateInfoByPackage = uiState.updateInfoByPackage,
                selectedApk = uiState.apkInfo,
                sortMode = uiState.sortMode,
                onSortModeChange = onSortModeChange,
                onShowDetail = onShowDetail,
                filter = uiState.appListFilter,
                onFilterChange = onFilterChange,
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
                Box {
                    Column {
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = (downloadHistory + listOfNotNull(downloadStatus).filter { it != downloadHistory.lastOrNull() }).joinToString("\n\n").ifBlank { "Download status" },
                            modifier = Modifier.weight(1f).height(112.dp).verticalScroll(statusScroll),
                            style = MorpheTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (downloadingPackage != null) {
                            MorpheButton(
                                label = "Cancel",
                                size = MorpheButtonSize.COMPACT,
                                variant = MorpheButtonVariant.OUTLINED,
                                onClick = { downloadJob?.cancel() },
                            )
                        }
                    }
                    }
                }
            }
        }
    }
}
