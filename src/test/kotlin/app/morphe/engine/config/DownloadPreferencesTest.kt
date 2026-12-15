package app.morphe.engine.config

import app.morphe.engine.ApkCandidateSelection
import app.morphe.engine.ApkCandidateSelection.Candidate
import app.morphe.engine.ApkCandidateSelection.Verified
import app.morphe.engine.apk.DownloadAbi
import app.morphe.engine.model.SupportedApp
import app.morphe.gui.batch.BatchPatchItem
import app.morphe.gui.batch.BatchTarget
import java.io.File
import java.io.IOException
import kotlin.test.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class DownloadPreferencesTest {
    private val app = SupportedApp("test.app", "App", listOf("1.0", "2.0"), listOf("3.0", "4.0"),
        recommendedVersion = "2.0", apkDownloadUrl = "stable", experimentalDownloadUrl = "preview")

    @Test fun channelOrderAndExactLinks() {
        assertEquals(listOf("2.0"), app.updateTargets(ApkChannel.STABLE).map { it.version })
        assertEquals(listOf("4.0"), app.updateTargets(ApkChannel.PRERELEASE).map { it.version })
        assertEquals(listOf("stable", "preview"), app.updateTargets(ApkChannel.STABLE_THEN_PRERELEASE).map { it.url })
        val preOnly = app.copy(recommendedVersion = null, supportedVersions = emptyList())
        assertTrue(preOnly.updateTargets(ApkChannel.STABLE).isEmpty())
        assertEquals("4.0", preOnly.updateTargets(ApkChannel.STABLE_THEN_PRERELEASE).single().version)
        val stableOnly = app.copy(experimentalVersions = emptyList())
        assertTrue(stableOnly.updateTargets(ApkChannel.PRERELEASE).isEmpty())
        val any = stableOnly.copy(recommendedVersion = null, supportedVersions = emptyList())
        assertEquals(listOf(false, true), any.updateTargets(ApkChannel.STABLE_THEN_PRERELEASE).map { it.prerelease })
    }

    @Test fun onlyFallbackOnDownloadFailure() = runBlocking {
        val targets = app.updateTargets(ApkChannel.STABLE_THEN_PRERELEASE)
        val seen = mutableListOf<String?>()
        assertEquals("preview", tryTargets(targets) {
            seen += it.version
            if (!it.prerelease) throw IOException("wrong APK")
            it.url
        })
        assertEquals(listOf<String?>("2.0", "4.0"), seen)
        assertEquals("stable", tryTargets(targets) { it.url })
        assertFailsWith<CancellationException> {
            tryTargets<Unit>(targets) { if (!it.prerelease) throw CancellationException() }
        }
        assertFailsWith<IOException> {
            tryTargets<Unit>(app.updateTargets(ApkChannel.STABLE)) { throw IOException() }
        }
        Unit
    }

    @Test fun batchChoiceOverridesAnUpdateBannerTarget() {
        val item = BatchPatchItem(BatchTarget(app.packageName, requiredVersion = "2.0"), "Test",
            downloadApp = app, downloadChannel = ApkChannel.PRERELEASE)
        assertEquals("4.0", item.downloadVersion)
        assertEquals("2.0", item.copy(downloadChannel = ApkChannel.STABLE).downloadVersion)
    }

    @Test fun providerSelectionAndMigration() {
        val options = AutoMorpheOptions(providerOrder = listOf("GITHUB", "UNKNOWN", "GITHUB", "APKPURE"),
            disabledProviders = setOf("APKPURE", "ORIGINAL"))
        assertEquals(ApkProvider.GITHUB, options.providers().first())
        assertEquals(6, options.providers().distinct().size)
        assertFalse(ApkProvider.APKPURE in options.providers())
        assertEquals(listOf(ApkProvider.ORIGINAL), AutoMorpheOptions(searchOtherSources = false).providers())
        assertEquals(ApkProvider.APKPURE, ApkProvider.forHost("d.apkpure.com"))
        assertNull(ApkProvider.forHost("notapkpure.com"))
    }

    @Test fun customOrderAndDisabledVariantsAreRespectedAcrossProviders() {
        val order = listOf(DownloadAbi.X86_64, DownloadAbi.ARM32, DownloadAbi.INDEPENDENT)
        val selection = ApkCandidateSelection({}, {}, order)
        val sent = mutableListOf<DownloadAbi>()
        fun offer(abi: DownloadAbi) = selection.consider(Candidate(abi.name, abi) {
            sent += abi
            Verified(File(abi.name), abi)
        })
        assertNull(offer(DownloadAbi.ARM64))
        assertNull(offer(DownloadAbi.INDEPENDENT))
        assertNull(offer(DownloadAbi.ARM32))
        assertTrue(sent.isEmpty())
        assertEquals(File("ARM32"), selection.fallback { _, fetch -> fetch() })
        assertEquals(listOf(DownloadAbi.ARM32), sent)
        assertEquals(File("X86_64"), offer(DownloadAbi.X86_64))
        assertEquals(DownloadAbi.X86_64, DownloadAbi.hint("build-x86_64.apk"))
    }

    @Test fun opaqueArchivesMustPassActualArchitectureCheck() {
        val selection = ApkCandidateSelection({}, {}, listOf(DownloadAbi.ARM32))
        assertFailsWith<IOException> {
            selection.consider(Candidate("opaque", DownloadAbi.UNKNOWN) {
                Verified(File("wrong"), DownloadAbi.ARM64)
            })
        }
        assertNull(selection.fallback { _, fetch -> fetch() })
    }
}
