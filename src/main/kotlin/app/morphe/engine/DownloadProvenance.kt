package app.morphe.engine

import app.morphe.engine.util.Logger
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object DownloadProvenance {
    private fun sidecar(apk: File) = File(apk.absolutePath + ".source")

    fun read(apk: File): String? = try {
        val file = sidecar(apk)
        if (file.isFile && file.length() in 1..512) {
            file.readText().trim().takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
        } else null
    } catch (_: IOException) {
        null
    }

    internal fun write(apk: File, source: String) {
        try {
            val temp = File.createTempFile("morphe-source-", ".tmp", apk.parentFile)
            try {
                temp.writeText(source)
                Files.move(temp.toPath(), sidecar(apk).toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temp.delete()
            }
        } catch (error: IOException) {
            sidecar(apk).delete()
            Logger.warn("Could not save APK download source: ${error.message}")
        }
    }
}

enum class DownloadSourceState { SEARCHING, UNAVAILABLE, FALLBACK, DOWNLOADING, SELECTED }
