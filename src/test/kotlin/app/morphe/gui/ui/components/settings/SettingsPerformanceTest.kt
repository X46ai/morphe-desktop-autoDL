package app.morphe.gui.ui.components.settings

import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking

class SettingsPerformanceTest {
    @Test fun reuseExpiresAndExplicitRefreshBypassesIt() = runBlocking {
        var time = 0L
        var revision = 0L
        var scans = 0L
        val cache = StorageStatsCache({ time }, { revision }) { StorageStats(emptyMap(), ++scans) }
        assertNull(cache.last)
        assertEquals(1L, cache.read().freeBytes)
        time = 59_999_999_999L
        assertEquals(1L, cache.read().freeBytes)
        time++
        assertEquals(2L, cache.read().freeBytes)
        assertEquals(3L, cache.read(force = true).freeBytes)
        revision++
        assertEquals(4L, cache.read().freeBytes)
    }

    @Test fun concurrentReadersShareScanAndDiscardInvalidatedResult() = runBlocking {
        val scans = AtomicInteger()
        var revision = 0L
        val cache = StorageStatsCache({ 0L }, { revision }) {
            val n = scans.incrementAndGet()
            if (n == 1) revision++
            StorageStats(emptyMap(), n.toLong())
        }
        val results = List(8) { async(Dispatchers.Default) { cache.read() } }.awaitAll()
        assertTrue(results.all { it.freeBytes == 2L })
        assertEquals(2, scans.get())
    }

    @Test fun searchPreservesCaseInsensitiveMultiWordMatching() {
        val texts = listOf("AutoMorphe", "APK downloads", "ARM64")
        assertTrue(matchesSettingQuery("  ARM64   apk\tAUTO ", texts))
        assertTrue(matchesSettingQuery("  ", texts))
        assertFalse(matchesSettingQuery("apk signing", texts))
    }
}
