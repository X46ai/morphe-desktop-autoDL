/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 *
 * Unofficial auto-download extension.
 */
package app.morphe.engine

import app.morphe.engine.apk.ApkInspector
import app.morphe.engine.model.SupportedApp
import app.morphe.patcher.patch.SupportedAbi
import app.morphe.engine.util.Logger
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Downloads an exact recommended *single-file APK*, never a search-results HTML page.
 *
 * The source is not trusted: after downloading, the APK manifest must match the package name,
 * recommended version and, when declared, one of the patch bundle's required build codes.
 * The existing version chip remains the manual fallback when no exact APK is available.
 */
object RecommendedApkDownloader {
    private const val MAX_BYTES = 1_000_000_000L
    private val unsafe = Regex("[^A-Za-z0-9._-]")

    suspend fun download(
        app: SupportedApp,
        onProgress: (downloaded: Long, total: Long?) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        val version = app.recommendedVersion?.takeIf { it.isNotBlank() }
            ?: throw IOException("No recommended version for ${app.displayName}")
        val packageName = app.packageName
        require(packageName.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) {
            "Invalid package name"
        }
        val codes = app.requiredBuildCodes(version)
        val directory = File(MorpheData.root, "downloaded-apks").apply {
            check(mkdirs() || isDirectory) { "Cannot create APK download directory" }
        }
        val prefix = "${packageName.replace(unsafe, "_")}-${version.removePrefix("v").replace(unsafe, "_")}-"

        fun isMatch(file: File): Boolean {
            val inspected = ApkInspector.inspect(file) ?: return false
            return !inspected.isBundle &&
                inspected.packageName == packageName &&
                inspected.versionName?.removePrefix("v") == version.removePrefix("v") &&
                (codes.isEmpty() || inspected.versionCode in codes)
        }

        // Reuse cached APKs only after checking their contents again.
        directory.listFiles { file -> file.isFile && file.name.startsWith(prefix) && file.extension == "apk" }
            ?.firstOrNull { isMatch(it) }?.let { return@withContext it }

        // APKPure's public direct endpoint supports exact versionCode selection.
        // Without declared build codes the latest candidate is still checked against the exact
        // recommended version (never blindly accepted).
        val urls = linkedSetOf<String>()
        val preferredArm64Code = (app.versionAbiBuildCodes[version.removePrefix("v")]
            ?: app.versionAbiBuildCodes[version])?.get(SupportedAbi.ARM64_V8A)
        val requestedCodes: List<Int?> = if (codes.isEmpty()) listOf(null) else {
            codes.sortedWith(compareBy<Int> { it != preferredArm64Code }.thenBy { it }).map { it }
        }
        requestedCodes.forEach { code ->
            urls += "https://d.apkpure.com/b/APK/$packageName" +
                (if (code == null) "" else "?versionCode=$code")
        }

        val errors = mutableListOf<String>()
        for (url in urls) {
            coroutineContext.ensureActive()
            val temp = File.createTempFile("morphe-apk-", ".apk", directory)
            var connection: HttpURLConnection? = null
            try {
                connection = URI(url).toURL().openConnection() as HttpURLConnection
                connection.instanceFollowRedirects = true
                connection.connectTimeout = 15_000
                connection.readTimeout = 45_000
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 MorpheDesktop-autoDL/1.0")
                connection.setRequestProperty("Accept", "application/vnd.android.package-archive, application/octet-stream, */*")
                val status = connection.responseCode
                if (status !in 200..299) throw IOException("HTTP $status")
                val mime = connection.contentType.orEmpty().lowercase()
                if (mime.contains("text/html") || mime.contains("application/json") ||
                    mime.contains("text/plain") || mime.contains("xml")) {
                    throw IOException("Provider returned a webpage instead of an APK")
                }
                val total = connection.contentLengthLong.takeIf { it > 0 }
                if (total != null && total > MAX_BYTES) throw IOException("APK exceeds size limit")
                var bytes = 0L
                var lastNotified = 0L
                onProgress(0, total)
                connection.inputStream.use { input ->
                    temp.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytes += count
                            if (bytes > MAX_BYTES) throw IOException("APK exceeds size limit")
                            output.write(buffer, 0, count)
                            if (bytes - lastNotified >= 1024 * 1024) {
                                lastNotified = bytes
                                onProgress(bytes, total)
                            }
                        }
                    }
                }
                if (bytes == 0L) throw IOException("Empty download")
                if (!isMatch(temp)) throw IOException("APK package, version, or build does not match patches")
                val inspected = ApkInspector.inspect(temp)!!
                val target = File(directory, "$prefix${inspected.versionCode}.apk")
                try {
                    Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                onProgress(bytes, total ?: bytes)
                return@withContext target
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.warn("APK auto-download failed (${url.substringBefore('?')}): ${e.message}")
                errors += e.message ?: e::class.simpleName.orEmpty()
            } finally {
                connection?.disconnect()
                temp.delete()
            }
        }
        throw IOException(
            "No matching single-file APK was available from APKPure" +
                errors.lastOrNull()?.let { ": $it" }.orEmpty()
        )
    }
}
