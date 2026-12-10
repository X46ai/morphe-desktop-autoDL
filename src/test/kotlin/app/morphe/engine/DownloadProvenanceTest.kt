package app.morphe.engine

import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DownloadProvenanceTest {
    @TempDir
    lateinit var directory: File

    @Test
    fun `source follows the individual cache file and can be replaced`() {
        val apk = File(directory, "app-arm64.apk").apply { writeText("test") }
        val other = File(directory, "app-arm32.apk").apply { writeText("test") }
        assertNull(DownloadProvenance.read(apk))
        DownloadProvenance.write(apk, "APKMirror")
        assertEquals("APKMirror", DownloadProvenance.read(File(apk.absolutePath)))
        assertNull(DownloadProvenance.read(other))
        DownloadProvenance.write(apk, "F-Droid")
        assertEquals("F-Droid", DownloadProvenance.read(apk))
    }
}
