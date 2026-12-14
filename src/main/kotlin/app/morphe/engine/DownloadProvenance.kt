package app.morphe.engine

import app.morphe.engine.apk.ApkRegistry
import java.io.File

object DownloadProvenance {
    fun read(apk: File): String? = ApkRegistry.shared.downloadSource(apk)
}

enum class DownloadSourceState { SEARCHING, UNAVAILABLE, FALLBACK, DOWNLOADING, SELECTED }
