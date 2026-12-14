package app.morphe.engine.apk

import app.morphe.engine.MorpheData
import app.morphe.engine.model.SupportedApp
import app.morphe.engine.model.VersionStatus
import app.morphe.engine.patches.resolveVersionStatus
import app.morphe.engine.util.Logger
import app.morphe.patcher.patch.compareVersions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Only indexes inspected files. No directory traversal or parsing during lookup. */
class ApkRegistry(private val index: File) {
    @Serializable
    private data class Entry(
        val path: String, val size: Long, val modified: Long, val output: Boolean,
        val pkg: String, val version: String?, val code: Int?, val sdk: Int?,
        val label: String?, val abis: Set<String>, val bundle: Boolean,
    ) {
        fun matches(file: File) = file.isFile && size == file.length() && modified == file.lastModified()
        fun result() = ApkInspectionResult(File(path), pkg, version, code, sdk, label, abis, bundle)
    }

    private val entries by lazy {
        runCatching {
            if (index.isFile) Json.decodeFromString<List<Entry>>(index.readText()) else emptyList()
        }.getOrElse {
            Logger.warn("Cannot load APK index: ${it.message}")
            emptyList()
        }.associateByTo(linkedMapOf()) { it.path }
    }
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    @Synchronized
    fun register(info: ApkInspectionResult, output: Boolean = false) {
        val file = info.file.absoluteFile.normalize()
        if (!file.isFile || info.packageName.isBlank()) return
        val old = entries[file.path]
        val entry = Entry(file.path, file.length(), file.lastModified(),
            output || (old?.output == true && old.matches(file)),
            info.packageName, info.versionName, info.versionCode, info.minSdkVersion,
            info.applicationLabel, info.architectures, info.isBundle)
        if (entry == old) return
        entries.remove(file.path)
        entries[file.path] = entry
        runCatching {
            index.parentFile.mkdirs()
            val temp = File(index.parentFile, index.name + ".tmp")
            temp.writeText(Json.encodeToString(entries.values.toList()))
            Files.move(temp.toPath(), index.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.onFailure { Logger.warn("Cannot persist APK index: ${it.message}") }
        revision.update { it + 1 }
    }

    @Synchronized
    fun known(file: File) = entries.containsKey(file.absoluteFile.normalize().path)

    @Synchronized
    fun cached(file: File): ApkInspectionResult? =
        entries[file.absoluteFile.normalize().path]?.takeIf { it.matches(file) }?.result()

    fun inspect(file: File): ApkInspectionResult? {
        cached(file)?.let {
            // A reselected file can be unchanged while its patched counterpart was removed.
            revision.update { value -> value + 1 }
            return it
        }
        val stamp = file.lastModified()
        val size = file.length()
        val info = ApkInspector.inspect(file) ?: return null
        if (stamp != file.lastModified() || size != file.length()) return null
        register(info)
        return info
    }

    @Synchronized
    fun best(pkg: String, app: SupportedApp?, outputPath: String?, preferred: String? = null): ApkInspectionResult? =
        entries.values.toList().asReversed().asSequence()
            .filter { !it.output && it.pkg == pkg && it.path != outputPath && !it.version.isNullOrBlank() }
            .filter { preferred == null || it.version == preferred }
            .filter { app == null || resolveVersionStatus(it.version!!, app, it.code).status !in
                setOf(VersionStatus.UNSUPPORTED, VersionStatus.BUILD_UNSUPPORTED) }
            .filter { it.matches(File(it.path)) }
            .maxWithOrNull { a, b ->
                compareVersions(a.version!!, b.version!!).takeIf { it != 0 } ?: compareValues(a.code, b.code)
            }?.result()

    companion object {
        val shared by lazy { ApkRegistry(File(MorpheData.root, "apk-index.json")) }
    }
}
