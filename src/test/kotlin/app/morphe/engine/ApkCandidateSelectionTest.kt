package app.morphe.engine

import app.morphe.engine.ApkCandidateSelection.Candidate
import app.morphe.engine.ApkCandidateSelection.Verified
import app.morphe.engine.apk.DownloadAbi
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ApkCandidateSelectionTest {
    private val transfers = mutableListOf<String>()
    private val messages = mutableListOf<String>()
    private var cancelled = false
    private val selection = ApkCandidateSelection(
        { if (cancelled) throw CancellationException("Test cancellation") }, { messages.add(it) },
    )

    private fun candidate(name: String, hint: DownloadAbi, actual: DownloadAbi = hint,
                          preferred: Boolean = false) = Candidate(name, hint, preferred) {
        transfers += name
        Verified(File(name), actual)
    }

    private fun provider(vararg candidates: Candidate): File? =
        selection.ranked(candidates.toList()).firstNotNullOfOrNull(selection::consider)

    private fun fallback(): File? = selection.fallback { _, transfer -> transfer() }

    @Test
    fun `ARM64 split outranks earlier ARM32 standalone when provider metadata is available`() {
        val result = provider(
            candidate("v7.apk", DownloadAbi.ARM32),
            candidate("v8.xapk", DownloadAbi.ARM64),
        )
        assertEquals(File("v8.xapk"), result)
        assertEquals(listOf("v8.xapk"), transfers)
    }

    @Test
    fun `known ARM64 build is tried before architecture-only matches`() {
        assertEquals(File("morphe.apkm"), provider(
            candidate("plain.apk", DownloadAbi.UNKNOWN, DownloadAbi.ARM64),
            candidate("labeled.apk", DownloadAbi.ARM64),
            candidate("morphe.apkm", DownloadAbi.ARM64, preferred = true),
        ))
        assertEquals(listOf("morphe.apkm"), transfers)
    }

    @Test
    fun `known ARM32 link from first provider is deferred while searching later providers`() {
        assertNull(provider(candidate("first.apk", DownloadAbi.ARM32)))
        assertEquals(File("second.apk"), provider(candidate("second.apk", DownloadAbi.ARM64)))
        assertEquals(listOf("second.apk"), transfers)
    }

    @Test
    fun `cached ARM32 is kept during online search and ARM64 cache is immediately reusable`() {
        selection.cache(Verified(File("cached-v7.apk"), DownloadAbi.ARM32))
        assertNull(selection.cachedSelection())
        assertEquals(File("online.apk"), provider(candidate("online.apk", DownloadAbi.ARM64)))
        assertEquals(File("online.apk"), selection.cachedSelection())
    }

    @Test
    fun `cached or already downloaded ARM32 avoids another transfer after search`() {
        assertNull(provider(candidate("opaque-url", DownloadAbi.UNKNOWN, DownloadAbi.ARM32)))
        assertNull(provider(candidate("v7.apk", DownloadAbi.ARM32)))
        assertEquals(File("opaque-url"), fallback())
        assertEquals(listOf("opaque-url"), transfers)
    }

    @Test
    fun `generic rediscovery cannot consume the APKMirror fallback URL`() {
        val link = "https://example.test/lg-gallery-9-60-32-android-apk-download/"
        val mirror = Candidate(link, DownloadAbi.ARM32) {
            assertEquals(DownloadAbi.ARM32, it)
            transfers += "APKMirror fallback"
            Verified(File("gallery.apk"), DownloadAbi.ARM32)
        }
        val generic = Candidate(link, DownloadAbi.UNKNOWN) {
            error("The generic resolver must not open the deferred APKMirror page")
        }
        assertNull(provider(mirror))
        assertNull(provider(generic))
        assertEquals(emptyList(), transfers)
        assertEquals(File("gallery.apk"), fallback())
        assertEquals(listOf("APKMirror fallback"), transfers)
        assertEquals("Architecture verified: armeabi-v7a", messages.last())
    }

    @Test
    fun `only fallback is downloaded when ARM64 search yields nothing`() {
        val v7 = candidate("v7.apk", DownloadAbi.ARM32)
        assertNull(provider(v7, v7))
        assertEquals(File("v7.apk"), fallback())
        assertEquals(listOf("v7.apk"), transfers)
    }

    @Test
    fun `ARM64-only is preferred on the same provider even when the universal build is preferred`() {
        assertEquals(File("v8.apk"), provider(
            candidate("bundle.apkm", DownloadAbi.UNIVERSAL, preferred = true),
            candidate("v8.apk", DownloadAbi.ARM64),
        ))
        assertEquals(listOf("v8.apk"), transfers)
    }

    @Test
    fun `a universal archive completes the search without contacting a later provider`() {
        val sources = listOf(
            { provider(candidate("v7.apk", DownloadAbi.ARM32), candidate("bundle.apkm", DownloadAbi.UNIVERSAL)) },
            { error("A verified ARM64-compatible bundle must complete the search") },
        )
        assertEquals(File("bundle.apkm"), sources.firstNotNullOfOrNull { it() })
        assertEquals(listOf("bundle.apkm"), transfers)
    }

    @Test
    fun `a universal hint does not stop the search if validation finds only ARM32`() {
        val sources = listOf(
            { provider(candidate("bundle.apkm", DownloadAbi.UNIVERSAL, DownloadAbi.ARM32)) },
            { provider(candidate("v8.apk", DownloadAbi.ARM64)) },
        )
        assertEquals(File("v8.apk"), sources.firstNotNullOfOrNull { it() })
        assertEquals(listOf("bundle.apkm", "v8.apk"), transfers)
    }

    @Test
    fun `header hint defers opaque URL before reading its payload`() {
        val opaque = Candidate("opaque", DownloadAbi.UNKNOWN) { limit ->
            if (limit != DownloadAbi.ARM32) throw ApkCandidateSelection.DeferredArm32()
            transfers += "opaque"
            Verified(File("selected.apk"), DownloadAbi.ARM32)
        }
        assertNull(provider(opaque))
        assertNull(provider(opaque))
        assertEquals(emptyList(), transfers)
        assertEquals(File("selected.apk"), fallback())
    }

    @Test
    fun `unsupported or unverifiable candidates are never accepted`() {
        assertNull(provider(candidate("x86.apk", DownloadAbi.UNSUPPORTED)))
        assertFailsWith<IOException> {
            provider(candidate("unknown.apk", DownloadAbi.UNKNOWN))
        }
        assertNull(fallback())
    }

    @Test
    fun `cancellation interrupts candidate search and transfer without using fallback`() {
        assertNull(provider(candidate("v7.apk", DownloadAbi.ARM32)))
        assertFailsWith<CancellationException> {
            provider(Candidate("v8.apk", DownloadAbi.ARM64) {
                cancelled = true
                Verified(File("v8.apk"), DownloadAbi.ARM64)
            })
        }
        assertFailsWith<CancellationException> { provider(candidate("other.apk", DownloadAbi.ARM64)) }
        assertFailsWith<CancellationException> { fallback() }
        assertEquals(emptyList(), transfers)
    }
    @Test
    fun `a verified opaque universal archive completes the search immediately`() {
        assertEquals(File("first"), provider(candidate("first", DownloadAbi.UNKNOWN, DownloadAbi.UNIVERSAL)))
        assertEquals(File("first"), selection.cachedSelection())
        assertEquals(listOf("first"), transfers)
    }
}
