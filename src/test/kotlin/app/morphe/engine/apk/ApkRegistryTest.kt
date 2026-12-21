package app.morphe.engine.apk

import app.morphe.engine.model.PatchedAppRecord
import app.morphe.engine.util.FileChecksum
import app.morphe.engine.RecommendedApkDownloader
import app.morphe.gui.ui.screens.home.newestSourceVersion
import app.morphe.gui.ui.screens.home.HomeUiState
import app.morphe.gui.ui.screens.home.indexedApps
import app.morphe.gui.ui.screens.home.yourApps
import app.morphe.gui.ui.screens.home.yourStates
import app.morphe.gui.ui.screens.home.yourUpdates
import app.morphe.gui.batch.registeredBatchInput
import app.morphe.gui.ui.screens.home.fileState
import app.morphe.gui.ui.screens.home.components.statusBadges
import app.morphe.engine.model.SupportedApp
import app.morphe.engine.model.PatchMetadata
import app.morphe.engine.model.CompatiblePackage
import app.morphe.engine.patches.SupportedAppCatalog
import app.morphe.engine.util.isNewerVersion
import app.morphe.gui.ui.screens.home.updateBaseline
import app.morphe.gui.ui.screens.home.suggestedAppVersion
import app.morphe.gui.ui.screens.home.PatchedAppState
import app.morphe.gui.ui.screens.home.RecallUpdateInfo
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*
import app.morphe.gui.ui.screens.home.observeIndexedInputs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class ApkRegistryTest {
    private val dir = Files.createTempDirectory("apk-index").toFile()
    private val index = File(dir, "index.json")
    private val registry = ApkRegistry(index)
    private val pkg = "org.example.app"
    private val app = SupportedApp(pkg, "Test", listOf("2.0", "1.0"), recommendedVersion = "2.0",
        versionBuildCodes = mapOf("2.0" to setOf(42)))

    @AfterTest fun cleanup() { dir.deleteRecursively() }

    private fun apk(name: String, version: String, code: Int = 42, id: String = pkg): File {
        val manifest = AndroidManifestBlock().apply {
            packageName = id
            versionName = version
            versionCode = code
            refresh()
        }
        return File(dir, name).also { file ->
            ZipOutputStream(file.outputStream()).use {
                it.putNextEntry(ZipEntry(AndroidManifestBlock.FILE_NAME))
                it.write(manifest.bytes)
            }
        }
    }

    @Test fun inspectedApksSurviveRestartAndRetainMultipleVersions() {
        val latest = apk("renamed.apk", "2.0")
        val original = apk("older.apk", "1.0")
        registry.inspect(latest)
        registry.inspect(original)
        registry.inspect(apk("unsupported.apk", "3.0"))
        registry.inspect(apk("wrong-build.apk", "2.0", 44))
        registry.inspect(apk("wrong-package.apk", "2.0", id = "org.example.other"))
        val restored = ApkRegistry(index)
        assertEquals(latest, restored.best(pkg, app, null)?.file)
        assertEquals(original, restored.best(pkg, app, null, "1.0")?.file)
        latest.delete()
        assertNull(restored.best(pkg, app, null, "2.0"))
        assertEquals(original, restored.best(pkg, app, null)?.file)
    }

    @Test fun corruptOrChangedApksDoNotReplaceValidInputs() {
        val good = apk("good.apk", "1.0")
        registry.inspect(good)
        val bad = File(dir, "bad.apk").apply { writeText("broken") }
        assertNull(registry.inspect(bad))
        assertEquals(good, registry.best(pkg, app, null)?.file)
        good.appendText("changed")
        assertNull(registry.cached(good))
        assertNull(registry.best(pkg, app, null))
    }

    @Test fun outputIsNeverAutomaticallyReusedAsInput() {
        val file = apk("patched.apk", "2.0")
        val info = assertNotNull(registry.inspect(file))
        assertNull(registry.best(pkg, app, file.path))
        registry.register(info, output = true)
        registry.inspect(file)
        assertNull(ApkRegistry(index).best(pkg, app, null))
    }

    @Test fun patchedOutputNeedsNoOriginalAndNewInputRestoresReadiness() {
        val output = File(dir, "patched.apk").apply { writeText("output") }
        val record = PatchedAppRecord(pkg, displayName = "Test", apkVersion = "1.0",
            inputApkPath = File(dir, "deleted.apk").path, outputApkPath = output.path,
            outputApkSize = output.length(), patchedAt = 1, patchedWithMorpheVersion = "test")
        assertEquals(PatchedAppState.PATCHED, fileState(record, app, registry))
        output.delete()
        assertEquals(PatchedAppState.APK_MISSING, fileState(record, app, registry))
        registry.inspect(apk("wrong.apk", "3.0"))
        assertEquals(PatchedAppState.APK_MISSING, fileState(record, app, registry))
        registry.inspect(apk("replacement.apk", "2.0"))
        assertEquals(PatchedAppState.READY, fileState(record, app, registry))
        assertEquals("1.0", record.apkVersion)
    }

    @Test fun batchRestoresLegacyInputButNeverSubstitutesItForAnAppUpdate() {
        val old = apk("original.apk", "1.0")
        val record = PatchedAppRecord(pkg, displayName = "Test", apkVersion = "1.0",
            inputApkPath = old.path, outputApkPath = File(dir, "deleted.apk").path,
            patchedAt = 1, patchedWithMorpheVersion = "test")
        fun resolve(version: String?) = registeredBatchInput(registry, pkg, app, record, version)?.file
        assertEquals(old, resolve(null))
        assertNull(resolve("2.0"))
        val replacement = apk("new.apk", "2.0")
        registry.inspect(replacement)
        assertEquals(replacement, resolve("2.0"))
        assertEquals(replacement, resolve(null))
        replacement.delete()
        assertNull(resolve("2.0"))
        assertEquals(old, resolve(null))
    }

    @Test fun newSourceOffersHigherStableVersionWithoutDiscardingTheOlderInput() {
        val old = apk("old.apk", "1.0")
        registry.inspect(old)
        val record = PatchedAppRecord(pkg, displayName = "Test", apkVersion = "2.0",
            inputApkPath = old.path, outputApkPath = File(dir, "deleted.apk").path,
            patchedAt = 1, patchedWithMorpheVersion = "test")
        fun catalog(vararg versions: String) = SupportedAppCatalog.extractSupportedAppsFromMetadata(
            versions.map { version ->
                PatchMetadata("source-$version", compatiblePackages = listOf(
                    CompatiblePackage(pkg, versions = listOf(version), experimentalVersions = listOf("4.0")),
                ))
            },
        ).single()
        val before = catalog("1.0")
        val after = catalog("1.0", "2.0")
        val used = updateBaseline(record, after, registry)
        assertEquals("1.0", used)
        assertFalse(isNewerVersion(suggestedAppVersion(before, used).first, used))
        assertEquals("2.0", suggestedAppVersion(after, used).first)
        assertTrue(isNewerVersion(suggestedAppVersion(after, used).first, used))
        assertEquals(old, registry.best(pkg, after, null, "1.0")?.file)
        assertEquals("3.0", suggestedAppVersion(catalog("1.0", "3.0"), used).first)
        File(record.outputApkPath).writeText("patched")
        assertEquals("2.0", updateBaseline(record, after, registry))
    }

    @Test fun missingOutputCanShowAllThreeUpdateLabels() {
        val missing = PatchedAppState.APK_MISSING
        for (update in PatchedAppState.entries.filter { it.isUpdate }) {
            assertEquals(listOf(missing, update), statusBadges(missing, update))
            assertEquals(listOf(update), statusBadges(PatchedAppState.READY, update))
        }
        assertEquals(listOf(missing), statusBadges(missing, null))
    }

    @Test fun appUpgradeIncludesNewerUsedBundleEvenWithoutScopedChangelog() {
        val bundle = RecallUpdateInfo.SourceUpdate("Patches", "1.0", "2.0", "2.0")
        val info = RecallUpdateInfo(listOf(bundle), "1.0", RecallUpdateInfo.AppChannel.STABLE, "2.0", true)
        assertTrue(info.patchesChanged)
        assertEquals(PatchedAppState.BOTH_UPDATES, info.updateState)
        assertEquals(listOf(PatchedAppState.APK_MISSING, PatchedAppState.BOTH_UPDATES),
            statusBadges(PatchedAppState.APK_MISSING, info.updateState))
        assertEquals(PatchedAppState.APP_UPDATE, info.copy(sources = emptyList()).updateState)
        assertEquals(PatchedAppState.APP_UPDATE, info.copy(sources = listOf(
            bundle.copy(usedVersion = "2.0")
        )).updateState)
        assertEquals(PatchedAppState.PATCHED_WITH_UPDATES, info.copy(appOutdated = false).updateState)
    }

    @Test fun patchOnlyUpdatesFollowUsedBundlesWithoutAnApkUpgrade() {
        fun bundle(used: String, resolved: String, available: String?) =
            RecallUpdateInfo.SourceUpdate("Patches", used, resolved, newestSourceVersion(resolved, available))
        val current = bundle("2.6.0", "2.6.0", null)
        val info = RecallUpdateInfo(listOf(current), "1.0", RecallUpdateInfo.AppChannel.STABLE, "1.0", false)
        assertNull(info.updateState)
        assertNull(info.copy(sources = listOf(bundle("2.6.0", "2.5.0", "2.5.1"))).updateState)
        for (newer in listOf(
            bundle("2.5.0", "2.6.0", null),
            bundle("2.5.0", "2.5.0", "2.6.0"),
            bundle("2.6.0-dev.1", "2.6.0-dev.1", "2.6.0-dev.2"),
            bundle("2.6.0-dev.2", "2.6.0", null),
        )) {
            val update = info.copy(sources = listOf(current, newer.copy(name = "Other")))
            assertEquals(PatchedAppState.PATCHED_WITH_UPDATES, update.updateState, newer.toString())
            assertEquals(listOf(PatchedAppState.PATCHED_WITH_UPDATES),
                statusBadges(PatchedAppState.PATCHED, update.updateState))
            assertNull(update.copy(sources = listOf(current)).updateState)
        }
    }

    @Test fun downloaderReusesVerifiedManualInputButRejectsWrongBuildAndOutput() {
        val manual = apk("manual.apk", "2.0")
        registry.inspect(manual)
        registry.inspect(apk("wrong-build.apk", "2.0", code = 123))
        fun select(output: String?) = RecommendedApkDownloader.verifiedCache(registry, app, "2.0", output)?.file
        assertEquals(manual, select(null))
        assertNull(RecommendedApkDownloader.verifiedCache(registry, app, "2.0", null, order = listOf(DownloadAbi.ARM64)))
        assertNull(select(manual.path))
        registry.register(registry.cached(manual)!!, output = true)
        assertNull(select(null))
    }

    @Test fun startupPrunesDeletedFilesAndBackfillsLegacyChecksums() {
        val missing = download("1.0")
        val kept = apk("manual.apk", "2.0")
        registry.inspect(kept)
        val hash = FileChecksum.sha256(kept)
        assertTrue(index.readText().contains(hash))
        index.writeText(index.readText().replace("\"$hash\"", "null"))
        missing.delete()
        ApkRegistry(index).reconcile()
        val restored = ApkRegistry(index)
        assertFalse(restored.known(missing))
        assertTrue(index.readText().contains(hash))
        assertEquals(listOf(kept), restored.downloads(pkg, "v2.0"))
        assertTrue(restored.integrityMatches(kept))
    }

    @Test fun changedContentsWithUnchangedTimestampAreNotTrustedOrDeleted() {
        val old = download("1.0")
        val stamp = old.lastModified()
        old.writeBytes(old.readBytes().also { it[0] = 0 })
        assertTrue(old.setLastModified(stamp))
        assertFalse(registry.integrityMatches(old))
        registry.retainOriginals(dir, pkg, history(download("2.0")))
        assertTrue(old.exists())
    }

    @Test fun cleanupHandlesBothDownloadNamingSchemes() {
        val old = download("1.0")
        val next = apk("$pkg-2.0-42-arm64.apk", "2.0")
        registry.register(ApkInspector.inspect(next)!!, downloadSource = "Test")
        registry.retainOriginals(dir, pkg, history(next), previous = history(old))
        assertFalse(old.exists())
        registry.retainOriginals(dir, pkg, history(download("3.0")), previous = history(next))
        assertFalse(next.exists())
    }

    @Test fun staleRemoteMetadataCannotHideAnAlreadyLoadedPatchRelease() {
        assertEquals("2.0", newestSourceVersion("2.0", "1.0"))
        assertEquals("2.0", newestSourceVersion("1.0", "2.0"))
        assertEquals("2.0", newestSourceVersion("2.0", null))
    }

    private fun download(version: String): File {
        val file = apk("download-$pkg-$version-42-arm64.apk", version)
        registry.register(assertNotNull(ApkInspector.inspect(file)), downloadSource = "Test")
        return file
    }

    private fun history(file: File) = PatchedAppRecord(
        pkg, displayName = "Test", apkVersion = registry.cached(file)!!.versionName!!,
        inputApkPath = file.path, outputApkPath = File(dir, "patched.apk").path,
        patchedAt = 1, patchedWithMorpheVersion = "test",
    )

    @Test fun yourAppsReactsToDownloadsCatalogChangesAndFirstPatch() = runBlocking {
        val state = MutableStateFlow(HomeUiState(supportedApps = listOf(app)))
        val visible = MutableStateFlow(true)
        val observer = launch { observeIndexedInputs(state, registry, visible) }
        try {
            withTimeout(10_000) {
                val input = download("1.0")
                state.first { it.yourApps().singleOrNull()?.inputApkPath == input.path }
                visible.value = false
                state.first { it.yourApps().isEmpty() }
                visible.value = true
                state.first { it.yourApps().size == 1 }
                state.update { it.copy(supportedApps = emptyList()) }
                state.first { it.yourApps().isEmpty() }
                state.update { it.copy(supportedApps = listOf(app)) }
                state.first { it.yourUpdates()[pkg]?.appOutdated == true }
                val next = download("2.0")
                state.first { it.yourApps().singleOrNull()?.inputApkPath == next.path }
                val patched = history(next)
                state.update { it.copy(patchedRecords = listOf(patched)) }
                val final = state.first { it.indexedInputs.isEmpty() }
                assertEquals(patched, final.yourApps().single().history)
            }
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test fun verifiedDownloadAppearsBeforePatchingAndSurvivesRestart() {
        val before = registry.changes.value
        val input = download("2.0")
        registry.retainOriginals(dir, pkg, null, selectedDownload = input)
        assertTrue(registry.changes.value > before)
        for (indexReader in listOf(registry, ApkRegistry(index))) {
            indexReader.reconcile()
            val state = HomeUiState(
                patchedStates = mapOf(pkg to PatchedAppState.NEVER_PATCHED),
                indexedInputs = indexedApps(indexReader, listOf(app), emptyList()),
            )
            val row = state.yourApps().single()
            assertEquals(input.path, row.inputApkPath)
            assertNull(row.history)
            assertEquals(PatchedAppState.READY, state.yourStates()[pkg])
            assertNull(state.yourUpdates().getValue(pkg).updateState)
            assertEquals(input, registeredBatchInput(indexReader, pkg, app, null, null)?.file)
        }
        input.delete()
        val restored = ApkRegistry(index)
        restored.reconcile()
        assertTrue(indexedApps(restored, listOf(app), emptyList()).isEmpty())
    }

    @Test fun manualInputAndDownloadShareOneRowUntilPatchHistoryTakesOver() {
        val old = apk("manual.apk", "1.0")
        registry.inspect(old)
        val oldRow = indexedApps(registry, listOf(app), emptyList()).getValue(pkg)
        assertEquals(PatchedAppState.APP_UPDATE, oldRow.update.updateState)
        val latest = download("2.0")
        val inputs = indexedApps(registry, listOf(app), emptyList())
        assertEquals(latest.path, inputs.values.single().row.inputApkPath)
        val record = history(old)
        val state = HomeUiState(patchedRecords = listOf(record), indexedInputs = inputs,
            patchedStates = mapOf(pkg to PatchedAppState.PATCHED))
        assertEquals(record, state.yourApps().single().history)
        assertEquals(PatchedAppState.PATCHED, state.yourStates()[pkg])
        assertTrue(indexedApps(registry, listOf(app), listOf(record)).isEmpty())
    }

    @Test fun unverifiedChangedUnsupportedAndOutputFilesDoNotCreateReadyRows() {
        apk("unindexed.apk", "2.0")
        registry.inspect(apk("wrong-build.apk", "2.0", 44))
        registry.inspect(apk("unsupported.apk", "3.0"))
        registry.register(assertNotNull(ApkInspector.inspect(apk("patched.apk", "2.0"))), output = true)
        val file = download("1.0")
        file.appendText("changed")
        assertTrue(indexedApps(registry, listOf(app), emptyList()).isEmpty())
    }

    @Test fun keepsRollbackAndSelectedDownloadUntilSuccessfulPatch() {
        val first = download("1.0")
        val patched = history(first)
        val second = download("2.0")
        registry.retainOriginals(dir, pkg, patched, second)
        val third = download("3.0")
        registry.retainOriginals(dir, pkg, patched, third)
        assertTrue(first.exists())
        assertFalse(second.exists())
        assertFalse(ApkRegistry(index).known(second))
        assertTrue(third.exists())
        registry.retainOriginals(dir, pkg, patched, first)
        assertTrue(third.exists())
        registry.retainOriginals(dir, pkg, history(third), previous = patched)
        assertFalse(first.exists())
        assertTrue(third.exists())
        assertEquals("Test", ApkRegistry(index).downloadSource(third))
    }

    @Test fun invalidReplacementAndManualFilesAreProtected() {
        val first = download("1.0")
        val next = download("2.0")
        registry.retainOriginals(dir, pkg, history(first), File(dir, "invalid.apk"))
        assertTrue(first.exists() && next.exists())
        val manual = apk("manual.apk", "1.1")
        registry.inspect(manual)
        val modified = download("1.2")
        modified.appendText("externally changed")
        val outside = File(dir, "outside").apply { mkdir() }
        val external = download("1.3").copyTo(File(outside, "download-$pkg-1.3.apk"))
        registry.register(ApkInspector.inspect(external)!!, downloadSource = "Test")
        val other = apk("download-other.app-1.apk", "1", id = "other.app")
        registry.register(ApkInspector.inspect(other)!!, downloadSource = "Test")
        registry.retainOriginals(dir, pkg, history(next))
        assertTrue(listOf(manual, modified, external, other, next).all { it.exists() })
    }

    @Test fun patchingAnOlderVersionKeepsANewerDownload() {
        val old = apk("$pkg-1.0.apk", "1.0")
        registry.register(ApkInspector.inspect(old)!!, storedCopy = true)
        val newer = download("3.0")
        registry.retainOriginals(dir, pkg, history(old))
        assertTrue(newer.exists() && old.exists())
        registry.retainOriginals(dir, pkg, history(newer), previous = history(old))
        assertFalse(old.exists())
        assertTrue(newer.exists())
    }
}
