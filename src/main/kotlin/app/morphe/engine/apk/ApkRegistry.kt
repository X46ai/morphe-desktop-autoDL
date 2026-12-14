package app.morphe.engine.apk

import app.morphe.engine.MorpheData
import app.morphe.engine.model.PatchedAppRecord
import app.morphe.engine.model.SupportedApp
import app.morphe.engine.model.VersionStatus
import app.morphe.engine.patches.resolveVersionStatus
import app.morphe.engine.util.Logger
import app.morphe.engine.util.FileChecksum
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
        val downloadSource: String? = null,
        val storedCopy: Boolean = false,
        val sha256: String? = null,
    ) {
        fun matches(file: File) = file.isFile && size == file.length() && modified == file.lastModified()
        fun result() = ApkInspectionResult(File(path), pkg, version, code, sdk, label, abis, bundle)
    }

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    private val entries by lazy {
        runCatching {
            if (index.isFile) json.decodeFromString<List<Entry>>(index.readText()) else emptyList()
        }.getOrElse {
            Logger.warn("Cannot load APK index: ${it.message}")
            emptyList()
        }.associateByTo(linkedMapOf()) { it.path }
    }
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    /** Check known paths only. Legacy entries get a checksum once. */
    fun reconcile() {
        val legacy = synchronized(this) {
            if (entries.values.removeAll { Files.notExists(File(it.path).toPath()) }) persist()
            entries.values.filter { it.sha256 == null && it.matches(File(it.path)) }
        }
        // Streaming large APKs must not block UI lookups or concurrent registrations.
        val hashes = legacy.mapNotNull { entry ->
            FileChecksum.fingerprintOrNull(entry.path).first?.let { entry to it }
        }
        synchronized(this) {
            var changed = false
            for ((entry, hash) in hashes) {
                if (entries[entry.path] != entry || !entry.matches(File(entry.path))) continue
                entries[entry.path] = entry.copy(sha256 = hash)
                changed = true
            }
            if (changed) persist()
        }
    }

    fun register(
        info: ApkInspectionResult,
        output: Boolean = false,
        downloadSource: String? = null,
        storedCopy: Boolean = false,
        sha256: String? = null,
    ) {
        val file = info.file.absoluteFile.normalize()
        if (!file.isFile || info.packageName.isBlank()) return
        val length = file.length()
        val modified = file.lastModified()
        val hash = sha256 ?: FileChecksum.fingerprintOrNull(file.path).first
        if (!file.isFile || file.length() != length || file.lastModified() != modified) return
        synchronized(this) {
            saveEntry(info, file, output, downloadSource, storedCopy, hash)
        }
    }

    private fun saveEntry(
        info: ApkInspectionResult, file: File, output: Boolean, downloadSource: String?,
        storedCopy: Boolean, hash: String?,
    ) {
        val old = entries[file.path]
        val entry = Entry(file.path, file.length(), file.lastModified(),
            output || (old?.output == true && old.matches(file)),
            info.packageName, info.versionName, info.versionCode, info.minSdkVersion,
            info.applicationLabel, info.architectures, info.isBundle,
            if (output) null else downloadSource ?: old?.takeIf { it.matches(file) }?.downloadSource,
            storedCopy || (old?.storedCopy == true && old.matches(file)), hash)
        if (entry == old) return
        entries.remove(file.path)
        entries[file.path] = entry
        persist()
    }

    private fun persist() {
        runCatching {
            index.parentFile.mkdirs()
            val temp = File(index.parentFile, index.name + ".tmp")
            temp.writeText(json.encodeToString(entries.values.toList()))
            Files.move(temp.toPath(), index.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.onFailure { Logger.warn("Cannot persist APK index: ${it.message}") }
        revision.update { it + 1 }
    }

    /** Run only after final download selection or a durably recorded successful patch. */
    @Synchronized
    internal fun retainOriginals(
        directory: File,
        pkg: String,
        history: PatchedAppRecord?,
        selectedDownload: File? = null,
        previous: PatchedAppRecord? = null,
    ) {
        require(history == null || history.packageName == pkg)
        val root = directory.absoluteFile.normalize()
        val patchedInput = history?.let { File(it.inputApkPath).absoluteFile.normalize() }
        val selected = selectedDownload?.absoluteFile?.normalize()
        val previousInput = previous?.takeIf { it.packageName == pkg }?.let { File(it.inputApkPath).absoluteFile.normalize() }
        if (selected == null && (patchedInput == null || !patchedInput.isFile)) return

        val managed = entries.values.filter { entry ->
            val file = File(entry.path)
            entry.pkg == pkg && !entry.output && file.parentFile == root &&
                entry.path != history?.outputApkPath && entry.path != previous?.outputApkPath &&
                !Files.isSymbolicLink(file.toPath()) && entry.matches(file) &&
                ((entry.downloadSource != null && (file.name.startsWith("download-$pkg-") || file.name.startsWith("$pkg-"))) ||
                    (file.name.startsWith("$pkg-") && (entry.storedCopy || file == previousInput)))
        }
        // Never discard a working download if the replacement was not indexed successfully.
        if (selected != null && managed.none { it.path == selected.path && it.downloadSource != null }) return
        val patchedVersion = patchedInput?.let { entries[it.path] }?.takeIf {
            it.pkg == pkg && it.matches(File(it.path))
        }?.version ?: history?.apkVersion
        val pending = selected?.takeUnless { it == patchedInput }?.path ?: managed.asSequence()
            .filter { it.downloadSource != null && it.path != patchedInput?.path }
            .filter { !it.version.isNullOrBlank() && patchedVersion != null && compareVersions(it.version, patchedVersion) > 0 }
            .maxWithOrNull { a, b -> compareVersions(a.version!!, b.version!!).takeIf { it != 0 }
                ?: a.modified.compareTo(b.modified) }?.path

        var changed = false
        for (entry in managed) {
            if (entry.path == pending || entry.path == patchedInput?.path) continue
            val file = File(entry.path)
            if (!entry.matches(file)) continue
            if (entry.sha256 == null || FileChecksum.fingerprintOrNull(entry.path).first != entry.sha256) continue
            if (file.delete()) {
                entries.remove(entry.path)
                changed = true
            } else Logger.warn("Could not remove obsolete original: ${file.name}")
        }
        if (changed) persist()
    }

    @Synchronized
    fun downloadSource(file: File): String? =
        entries[file.absoluteFile.normalize().path]?.takeIf { it.matches(file) }?.downloadSource

    @Synchronized
    fun downloads(pkg: String, version: String): List<File> = entries.values.asSequence()
        .filter { !it.output && it.pkg == pkg &&
            DownloadArchiveInspector.normalizeVersion(it.version) == DownloadArchiveInspector.normalizeVersion(version) }
        .mapNotNull { entry -> File(entry.path).takeIf(entry::matches) }
        .sortedByDescending(File::lastModified).toList()

    fun integrityMatches(file: File): Boolean {
        val entry = synchronized(this) { entries[file.absoluteFile.normalize().path] } ?: return false
        return entry.matches(file) && (entry.sha256 == null || FileChecksum.fingerprintOrNull(file.path).first == entry.sha256)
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

    /** Group indexed inputs once. No directory traversal or APK analysis. */
    @Synchronized
    internal fun bestInputs(apps: List<SupportedApp>, excluded: Set<String>): List<Pair<SupportedApp, ApkInspectionResult>> {
        val inputs = entries.values.filter { !it.output && it.pkg !in excluded }.groupBy { it.pkg }
        return apps.mapNotNull { app ->
            val candidates = inputs[app.packageName] ?: return@mapNotNull null
            bestMatch(candidates, app, null)?.let { app to it }
        }
    }

    @Synchronized
    fun best(pkg: String, app: SupportedApp?, outputPath: String?, preferred: String? = null): ApkInspectionResult? =
        bestMatch(entries.values.filter { !it.output && it.pkg == pkg && it.path != outputPath }, app, preferred)

    private fun bestMatch(inputs: List<Entry>, app: SupportedApp?, preferred: String?): ApkInspectionResult? =
        inputs.asReversed().asSequence()
            .filter { !it.version.isNullOrBlank() }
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
