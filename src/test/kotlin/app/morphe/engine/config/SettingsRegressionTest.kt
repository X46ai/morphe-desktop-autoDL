@file:Suppress("DEPRECATION", "DEPRECATION_ERROR")
@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package app.morphe.engine.config

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.ImageComposeScene
import app.morphe.gui.ui.components.settings.AutoMorpheSection
import app.morphe.gui.ui.components.settings.autoMorpheGroups
import app.morphe.gui.ui.theme.MorpheTheme
import app.morphe.gui.ui.theme.ThemePreference

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import app.morphe.gui.LocalIsPatching
import app.morphe.engine.CacheManager
import app.morphe.engine.SaveOriginalApk
import app.morphe.gui.data.model.AppConfig
import app.morphe.gui.data.repository.ConfigRepository
import app.morphe.gui.data.repository.UpdateCheckRepository
import app.morphe.gui.ui.components.SettingsStateHolder
import app.morphe.gui.ui.theme.backgrounds.BackgroundType
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull

class SettingsRegressionTest {
    private val dir = Files.createTempDirectory("automorphe-settings").toFile()
    private val file = dir.resolve("config.json")

    @AfterTest fun cleanup() { dir.deleteRecursively() }

    @Test fun defaultsAndExplicitChoices() {
        assertFalse(AppConfig().enableParallax)
        assertEquals("NONE", AppConfig().backgroundType)
        assertEquals(SaveOriginalApk.MOVE, EngineConfig().saveOriginalApkMode())
        assertNull(EngineConfig().saveOriginalApkMode(saveByDefault = false))
        assertEquals(SaveOriginalApk.COPY, EngineConfig(saveOriginalApks = true, moveOriginalApks = false).saveOriginalApkMode())
        assertNull(EngineConfig(saveOriginalApks = false).saveOriginalApkMode())
        assertEquals(30_000, AutoMorpheOptions().readTimeoutMillis)
        assertEquals(5000, AutoMorpheOptions(readTimeoutSeconds = 0).readTimeoutMillis)
        assertEquals(60_000L, AutoMorpheOptions(batchDelaySeconds = Int.MAX_VALUE).batchDelayMillis)
    }

    private val gui = ConfigRepository(file)
    private val engine = EngineConfigRepository(file)
    private fun CoroutineScope.settings() = SettingsStateHolder(
            gui, engine, UpdateCheckRepository(gui), this, { "en" }, {}, { error("unused") },
            { true }, {}, { false }, {}, mutableStateOf(false), mutableStateOf(true),
            mutableStateOf(null), mutableStateOf(BackgroundType.NONE), mutableStateOf(false),
            mutableStateOf(true), mutableStateOf(AppConfig().motionPreference),
            mutableStateOf(AppConfig().notifications), mutableStateOf(true),
        )
    @Test fun settingsMenuRendersAndFilters() = runBlocking {
        val holder = settings()
        var counts = emptyList<Int>()
        var filtered = 0
        val scene = ImageComposeScene(width = 820, height = 1500) {
            MorpheTheme(themePreference = ThemePreference.LIGHT) {
                val groups = autoMorpheGroups("AutoMorphe")
                counts = groups.map { it.rows.size }
                filtered = autoMorpheGroups("APKMirror").sumOf { it.rows.size }
                CompositionLocalProvider(LocalIsPatching provides mutableStateOf(false)) {
                    Column { AutoMorpheSection(holder, false, groups) }
                }
            }
        }
        try {
            repeat(3) { scene.render(System.nanoTime()).close() }
            assertEquals(listOf(2, 8, 4), counts)
            assertEquals(2, filtered)
        } finally {
            scene.close()
        }
    }

    @Test fun rapidChangesAcrossSectionsPersistInOneFile() = runBlocking {
        val holder = settings()
        val observer = launch { engine.configFlow.filterNotNull().collect(holder::acceptEngineConfig) }
        try {
            holder.setDeveloperOptions(true)
            holder.setValidateFingerprints(true)
            holder.setVerifyWithSdk(true)
            holder.setAutoCleanupTempFiles(false)
            holder.setAutoRouteLinks(true)
            holder.setDisableStockLinks(true)
            holder.setSaveOriginalApkMode(SaveOriginalApk.COPY)
            holder.setDownloadMissingAppIcons(false)
            holder.setShowMoreAppsCard(false)
            holder.setEnableParallax(true)
            holder.setBackgroundType(BackgroundType.MESH)
            holder.setOutlines(false)
            holder.setSharpCorners(true)
            holder.changeAutoMorphe { it.copy(batchDelaySeconds = 5) }
            holder.changeAutoMorphe { it.copy(patchChannel = ApkChannel.PRERELEASE, batchChannel = ApkChannel.STABLE) }
            holder.changeAutoMorphe { it.copy(providerOrder = listOf("FDROID"), disabledProviders = setOf("APKPURE")) }
            holder.changeAutoMorphe { it.copy(abiOrder = listOf("ARM32"), disabledAbis = setOf("UNIVERSAL")) }
            holder.changeAutoMorphe { it.copy(downloadAll = true) }
            holder.setVerifyWithSdk(false)
            assertFalse(holder.engineConfig.verifyWithSdk)
            assertTrue(holder.engineConfig.validateFingerprints)
            val writes = coroutineContext.job.children.filter { it !== observer }.toList()
            writes.joinAll()
            val saved = EngineConfigRepository(file).loadConfig()
            assertEquals(saved, holder.engineConfig)
            assertTrue(saved.developerOptions && saved.validateFingerprints && saved.autoRouteLinksAfterInstall)
            assertTrue(saved.disableStockLinksAfterInstall && saved.autoMorphe.downloadAll)
            assertFalse(saved.verifyWithSdk || saved.autoCleanupTempFiles)
            assertEquals(5, saved.autoMorphe.batchDelaySeconds)
            assertEquals(ApkChannel.PRERELEASE, saved.autoMorphe.patchChannel)
            assertEquals(ApkChannel.STABLE, saved.autoMorphe.batchChannel)
            assertEquals(ApkProvider.FDROID, saved.autoMorphe.providers().first())
            assertFalse(ApkProvider.APKPURE in saved.autoMorphe.providers())
            assertEquals("ARM32", saved.autoMorphe.architectures().first().name)
            assertFalse(saved.autoMorphe.architectures().any { it.name == "UNIVERSAL" })
            assertEquals(SaveOriginalApk.COPY, saved.saveOriginalApkMode())
            val prefs = ConfigRepository(file).loadConfig()
            assertFalse(prefs.downloadMissingAppIcons || prefs.showMoreAppsCard || prefs.useOutlines)
            assertTrue(prefs.useSharpCorners && prefs.enableParallax)
            assertEquals("MESH", prefs.backgroundType)
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test fun cachesClearIndependentlyAndCanBeClearedAgain() {
        for (category in CacheManager.Category.entries) {
            val root = dir.resolve(category.name)
            root.resolve("nested").mkdirs()
            root.resolve("nested/test").writeText("test")
            root.resolve("empty").createNewFile()
            val result = CacheManager.clearDirectoryContents(category.label, root)
            assertEquals(0, result.failedFiles)
            assertEquals(2, result.filesDeleted)
            assertEquals(4L, result.bytesFreed)
            assertTrue(root.isDirectory)
            assertEquals(0, CacheManager.getDirectoryStats(root).fileCount)
            assertEquals(0, CacheManager.clearDirectoryContents(category.label, root).failedFiles)
        }
        assertEquals(0, CacheManager.clearDirectoryContents("missing", dir.resolve("missing")).failedFiles)
    }

    @Test fun neverFollowsLinksAndReportsWrongCacheRoot() {
        file.writeText("untouched")
        val result = CacheManager.clearDirectoryContents("cache", file)
        assertEquals(1, result.failedFiles)
        assertTrue(result.firstFailure.orEmpty().contains("config.json"))
        val cache = dir.resolve("cache").apply { mkdirs() }
        val link = cache.resolve("link").toPath()
        if (runCatching { Files.createSymbolicLink(link, dir.toPath()) }.isSuccess) {
            assertEquals(0, CacheManager.clearDirectoryContents("cache", cache).failedFiles)
            assertFalse(Files.exists(link))
        }
        assertEquals("untouched", file.readText())
    }
}
