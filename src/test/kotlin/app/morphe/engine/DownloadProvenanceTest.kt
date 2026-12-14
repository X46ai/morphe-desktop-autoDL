package app.morphe.engine

import app.morphe.engine.apk.ApkInspectionResult
import app.morphe.engine.apk.ApkRegistry
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.*

class DownloadProvenanceTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun sourceSurvivesRestartAndNeverCreatesSidecars() {
        val apk = File(directory, "download-com.app-1-42-arm64.apk").apply { writeText("test") }
        val index = File(directory, "apk-index.json")
        val info = ApkInspectionResult(apk, "com.app", "1", 42, null, null, emptySet(), false)
        val registry = ApkRegistry(index)
        registry.register(info, downloadSource = "APKMirror")
        registry.register(info)
        assertEquals("APKMirror", ApkRegistry(index).downloadSource(apk))
        registry.register(info, downloadSource = "F-Droid")
        assertEquals("F-Droid", ApkRegistry(index).downloadSource(apk))
        assertEquals(listOf(apk), registry.downloads("com.app", "1"))
        assertTrue(index.readLines().size > 5)
        assertFalse(File(apk.path + ".source").exists())
        apk.appendText("modified")
        assertNull(registry.downloadSource(apk))
        assertTrue(registry.downloads("com.app", "1").isEmpty())
    }
}
