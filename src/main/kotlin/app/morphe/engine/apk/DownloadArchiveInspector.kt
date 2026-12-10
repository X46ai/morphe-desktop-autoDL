package app.morphe.engine.apk

import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import app.morphe.engine.downloadhelper.ReleaseVersion
import com.reandroid.arsc.value.DataType
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** Validates the install set and classifies it from actual APK directory entries. */
internal object DownloadArchiveInspector {
    private const val MAX_MANIFEST = 4_000_000L
    private const val MAX_EXPANDED_APKS = 1_000_000_000L
    private const val MAX_SPLITS = 128
    private const val MAX_ENTRIES = 100_000
    private val nativeLibrary = Regex("""lib/([^/]+)/[^/]+\.so""")

    data class Result(val packageName: String?, val version: String?, val code: Int?, val abi: DownloadAbi) {
        fun requireTarget(pkg: String, expectedVersion: String?, allowedCodes: Set<Int>) {
            if (packageName != pkg) throw IOException("Wrong package: $packageName; expected $pkg")
            if (expectedVersion != null && normalizeVersion(version) != normalizeVersion(expectedVersion)) {
                throw IOException("Wrong version: $version; expected $expectedVersion")
            }
            if (expectedVersion == null && !ReleaseVersion.isStable(version)) {
                throw IOException("APK has no stable version label: $version")
            }
            if (allowedCodes.isNotEmpty() && code !in allowedCodes) {
                throw IOException("Wrong build code: $code; expected ${allowedCodes.sorted()}")
            }
            if (abi == DownloadAbi.UNSUPPORTED || abi == DownloadAbi.UNKNOWN) {
                throw IOException("Rejected archive: ${abi.label}")
            }
        }
    }

    fun normalizeVersion(value: String?): String =
        value.orEmpty().trim().replace(" ", "").trimStart('v', 'V')

    private data class Member(
        val manifest: AndroidManifestBlock,
        val libraries: Set<String>,
    )

    fun inspect(file: File, format: String, checkActive: () -> Unit): Result {
        if (file.length() !in 1..MAX_EXPANDED_APKS) throw IOException("Invalid archive size")
        val members = ZipFile(file).use { zip ->
            if (format == "apk") listOf(readApk(zip, checkActive))
            else readBundle(zip, file.parentFile, checkActive)
        }
        val base = members.singleOrNull { !it.manifest.isSplit }
            ?: throw IOException("Archive must contain exactly one base APK")
        val splits = members.filter { it !== base }
        val manifest = base.manifest
        val splitNames = splits.map { it.manifest.split }.toSet()
        if (splitNames.size != splits.size || splits.any {
                it.manifest.packageName != manifest.packageName ||
                    it.manifest.versionCode != manifest.versionCode ||
                    (!it.manifest.versionName.isNullOrBlank() && it.manifest.versionName != manifest.versionName)
            }) throw IOException("Archive contains duplicate or mismatched splits")

        for (member in members) {
            val root = member.manifest.manifestElement
            val app = member.manifest.applicationElement
            val requiresSplits = listOfNotNull(root, app).any {
                it.searchAttributeByName("isSplitRequired")?.let { attr ->
                    attr.dataType == DataType.BOOLEAN && attr.dataAsBoolean
                } == true || !it.searchAttributeByName("requiredSplitTypes")?.valueString.isNullOrBlank()
            } || app?.getElements("meta-data")?.asSequence()?.any {
                it.searchAttributeByName("name")?.valueString == "com.android.vending.splits.required" &&
                    it.searchAttributeByName("value")?.let { attr ->
                        attr.dataType == DataType.BOOLEAN && attr.dataAsBoolean
                    } == true
            } == true
            val dependencies = root.getElements("uses-split").asSequence()
                .mapNotNull { it.searchAttributeByName("name")?.valueString }
            val configTarget = root.searchAttributeByName("configForSplit")?.valueString
            if ((requiresSplits && splits.isEmpty()) ||
                dependencies.any { it !in splitNames } ||
                (!configTarget.isNullOrEmpty() && configTarget !in splitNames)
            ) throw IOException("APK is missing required splits")
        }

        val libraries = members.flatMap { it.libraries }.toSet()
        return Result(manifest.packageName, manifest.versionName, manifest.versionCode,
            DownloadAbi.fromLibraries(libraries))
    }

    private fun readApk(zip: ZipFile, checkActive: () -> Unit): Member {
        if (zip.size() > MAX_ENTRIES) throw IOException("APK contains too many entries")
        val manifest = zip.getEntry("AndroidManifest.xml")
            ?: throw IOException("APK manifest is missing")
        if (manifest.size !in 1..MAX_MANIFEST) throw IOException("Invalid APK manifest size")
        val parsed = zip.getInputStream(manifest).use {
            val bytes = it.readNBytes(MAX_MANIFEST.toInt() + 1)
            if (bytes.size.toLong() != manifest.size) throw IOException("Invalid APK manifest size")
            AndroidManifestBlock.load(bytes.inputStream()).also { block ->
                if (block.packageName.isNullOrBlank()) throw IOException("APK package name is missing")
            }
        }
        val libraries = zip.entries().asSequence().mapNotNull { entry ->
            checkActive()
            if (entry.isDirectory) return@mapNotNull null
            val abi = nativeLibrary.matchEntire(entry.name)?.groupValues?.get(1)
            if (abi != null && entry.size <= 0) throw IOException("Invalid native library entry")
            abi
        }.toSet()
        if (DownloadAbi.hint(parsed.split) != DownloadAbi.UNKNOWN && libraries.isEmpty()) {
            throw IOException("Architecture unknown: ABI split has no native libraries")
        }
        return Member(parsed, libraries)
    }

    private fun readBundle(zip: ZipFile, tempDir: File, checkActive: () -> Unit): List<Member> {
        if (zip.size() > MAX_ENTRIES) throw IOException("Bundle contains too many entries")
        val entries = zip.entries().asSequence()
            .filter { !it.isDirectory && it.name.endsWith(".apk", ignoreCase = true) }.toList()
        if (entries.size !in 1..MAX_SPLITS) throw IOException("Invalid number of embedded APKs")
        var remaining = MAX_EXPANDED_APKS
        return entries.map { entry ->
            checkActive()
            if (entry.size !in 1..remaining) throw IOException("Embedded APKs exceed inspection limit")
            val temp = File.createTempFile("morphe-split-", ".tmp", tempDir)
            try {
                zip.getInputStream(entry).use { input ->
                    temp.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var size = 0L
                        while (true) {
                            checkActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            size += count
                            if (size > entry.size) throw IOException("Invalid embedded APK size")
                            output.write(buffer, 0, count)
                        }
                        if (size != entry.size) throw IOException("Incomplete embedded APK")
                    }
                }
                remaining -= entry.size
                ZipFile(temp).use { readApk(it, checkActive) }
            } finally {
                temp.delete()
            }
        }
    }
}
