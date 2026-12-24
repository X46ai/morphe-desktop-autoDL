package app.morphe.engine.apk

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.jupiter.api.io.TempDir
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DownloadArchiveInspectorTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `classifies ARM64-only, universal, ARM32, x86-only and library-free APKs`() {
        val cases = mapOf(
            setOf("arm64-v8a") to DownloadAbi.ARM64,
            setOf("arm64-v8a", "armeabi-v7a") to DownloadAbi.UNIVERSAL,
            setOf("armeabi-v7a") to DownloadAbi.ARM32,
            setOf("x86", "x86_64") to DownloadAbi.X86_64,
            setOf("x86") to DownloadAbi.X86,
            setOf("mips") to DownloadAbi.UNSUPPORTED,
            emptySet<String>() to DownloadAbi.INDEPENDENT,
        )
        for ((abis, expected) in cases) {
            assertEquals(expected, inspect("test.apk", apk(abis)).abi)
        }
    }

    @Test
    fun `reads native libraries in split APKs across archive formats`() {
        val base = "base.apk" to apk(splitRequired = true)
        val split = "splits/config.arm64_v8a.apk" to apk(setOf("arm64-v8a"), "config.arm64_v8a")
        for (format in listOf("xapk", "apks", "apkm")) {
            val result = inspect("bundle.$format", zip(base, split))
            assertEquals(DownloadAbi.ARM64, result.abi)
            result.requireTarget("com.example.fixture", "1.2", setOf(42))
        }
    }

    @Test
    fun `rejects an ABI split whose claimed architecture cannot be verified`() {
        val archive = zip("base.apk" to apk(), "config.arm64_v8a.apk" to apk(split = "config.arm64_v8a"))
        assertFailsWith<IOException> { inspect("unknown.apks", archive) }
    }

    @Test
    fun `rejects malformed, incomplete or mismatched install sets`() {
        assertFailsWith<IOException> { inspect("invalid.apk", zip()) }
        assertFailsWith<IOException> { inspect("base-only.apk", apk(splitRequired = true)) }
        assertFailsWith<IOException> { inspect("config-only.apk", apk(setOf("arm64-v8a"), "config.arm64_v8a")) }
        val mixed = zip("base.apk" to apk(), "config.arm64_v8a.apk" to apk(
            setOf("arm64-v8a"), "config.arm64_v8a", packageName = "com.example.other",
        ))
        assertFailsWith<IOException> { inspect("mixed.apkm", mixed) }
    }

    @Test
    fun `ARM64 never bypasses package, version or allowed build checks`() {
        val result = inspect("good.apk", apk(setOf("arm64-v8a")))
        assertFailsWith<IOException> { result.requireTarget("com.example.other", "1.2", setOf(42)) }
        assertFailsWith<IOException> { result.requireTarget("com.example.fixture", "1.3", setOf(42)) }
        assertFailsWith<IOException> { result.requireTarget("com.example.fixture", "1.2", setOf(43)) }
        result.requireTarget("com.example.fixture", "v1.2", setOf(42))
    }

    @Test
    fun `recognizes common ABI spellings and multi-architecture metadata`() {
        for (name in listOf("app-arm64.apk", "app-aarch64.apk", "app-arm64_v8a.apk", "app-v8a.apk")) {
            assertEquals(DownloadAbi.ARM64, DownloadAbi.hint(name))
        }
        assertEquals(DownloadAbi.ARM32, DownloadAbi.hint("app-armv7.apk"))
        assertEquals(DownloadAbi.ARM32, DownloadAbi.hint("app-armeabi-v7a.apk"))
        assertEquals(DownloadAbi.UNIVERSAL, DownloadAbi.hint("armeabi-v7a + arm64-v8a"))
        assertEquals(DownloadAbi.UNKNOWN, DownloadAbi.hint("standard.apk"))
    }

    @Test
    fun `latest verifies the package and accepts a concrete stable version`() {
        val stable = DownloadArchiveInspector.Result("com.example.fixture", "17", 42, DownloadAbi.ARM64)
        stable.requireTarget("com.example.fixture", null, emptySet())
        assertFailsWith<IOException> { stable.requireTarget("com.example.other", null, emptySet()) }
        val beta = stable.copy(version = "17-beta")
        assertFailsWith<IOException> { beta.requireTarget("com.example.fixture", null, emptySet()) }
        beta.requireTarget("com.example.fixture", "17-beta", emptySet())
    }

    private fun inspect(name: String, bytes: ByteArray): DownloadArchiveInspector.Result {
        val file = File(dir, name).apply { writeBytes(bytes) }
        return DownloadArchiveInspector.inspect(file, file.extension) {}
    }

    @Test
    fun `Uptodown skips the wrong build from the prefix and rejects unidentifiable full downloads`() {
        val guard = app.morphe.engine.UptodownGuard(setOf(386421780))
        val mismatch = assertFailsWith<IOException> { guard.checkPrefix(apk()) }
        kotlin.test.assertTrue(mismatch.message!!.contains("42 rejected early"))
        assertEquals(386421780, guard.checkPrefix(byteArrayOf(1), 386421780L))
        assertFailsWith<IOException> { guard.checkPrefix(byteArrayOf(1)) }
        app.morphe.engine.UptodownGuard(setOf(42)).checkPrefix(apk())
    }

    @Test
    fun `Uptodown identifies the base APK in a split archive prefix`() {
        val guard = app.morphe.engine.UptodownGuard(setOf(42))
        assertEquals(42, guard.checkPrefix(zip("base.apk" to apk())))
        assertEquals(42, guard.checkPrefix(apk(), 123L))
    }

    private fun apk(
        abis: Set<String> = emptySet(),
        split: String? = null,
        splitRequired: Boolean = false,
        packageName: String = "com.example.fixture",
    ): ByteArray {
        val manifest = AndroidManifestBlock().apply {
            this.packageName = packageName
            versionName = "1.2"
            versionCode = 42
            if (split != null) setSplit(split, true)
            if (splitRequired) {
                getOrCreateApplicationElement().getOrCreateAttribute("isSplitRequired", 0)
                    .setValueAsBoolean(true)
            }
            refresh()
        }
        val libraries = abis.map { "lib/$it/libfixture.so" to byteArrayOf(1) }
        return zip(AndroidManifestBlock.FILE_NAME to manifest.bytes, *libraries.toTypedArray())
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return buffer.toByteArray()
    }
}
