/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */

package app.morphe.engine

import app.morphe.engine.util.Logger
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.DosFileAttributeView
import app.morphe.engine.workspace.WorkspaceManager
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Manages cache sizing and deletion across patches, logs, avatars, app icons, and workspace scratch. */
object CacheManager {
    private val changes = MutableStateFlow(0L)
    internal val storageRevision = changes.asStateFlow()
    internal fun invalidateStorageStats() = changes.update { it + 1 }

    /** Summary of files and byte size for a single directory. */
    data class DirStats(
        val bytes: Long,
        val fileCount: Int,
    )

    /** Summary of files and bytes cleared from a single directory. */
    data class DirResult(
        val label: String,
        val bytesFreed: Long,
        val filesDeleted: Int,
        val failedFiles: Int,
        val firstFailure: String? = null,
    )

    /** A cache folder that can be sized and cleared on its own. */
    enum class Category(val label: String) {
        PATCHES("Patches"),
        LOGS("Logs"),
        TEMP("Temp"),
        AVATARS("Avatars"),
        APP_ICONS("App icons");

        val dir: File
            get() = when (this) {
                PATCHES -> MorpheData.patchesDir
                LOGS -> MorpheData.logsDir
                TEMP -> WorkspaceManager.scratchDir
                AVATARS -> MorpheData.avatarsDir
                APP_ICONS -> MorpheData.appIconsDir
            }

        /** Deletes all files in this category's folder. */
        fun clear(): DirResult = clearDirectoryContents(label, dir).also { invalidateStorageStats() }
    }

    /** Overall outcome of a [clearCaches] run. */
    data class ClearResult(
        val perDirectory: List<DirResult>,
    ) {
        val failedFiles: Int get() = perDirectory.sumOf { it.failedFiles }
        val success: Boolean get() = failedFiles == 0
    }

    /** Computes total byte size of files inside [dir]. */
    fun getDirectorySize(dir: File): Long = getDirectoryStats(dir).bytes

    /** Computes total byte size and file count of files inside [dir]. */
    fun getDirectoryStats(dir: File): DirStats = try {
        var bytes = 0L
        var count = 0
        Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) bytes += attrs.size()
                count++
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
        })
        DirStats(bytes, count)
    } catch (_: Exception) {
        DirStats(0L, 0)
    }

    /** Deletes every [Category]: cached patches, logs, temporary scratch files, avatars, and app icons. */
    fun clearCaches(): ClearResult = ClearResult(Category.entries.map { it.clear() })

    /** Deletes all files inside [dir], returning deletion metrics. */
    fun clearDirectoryContents(label: String, dir: File): DirResult {
        var bytesFreed = 0L
        var filesDeleted = 0
        var failedFiles = 0

        var firstFailure: String? = null
        val root = dir.toPath()
        val pending = linkedMapOf<Path, Long?>()

        fun report(path: Path, error: Exception) {
            if (error is NoSuchFileException || Files.notExists(path, NOFOLLOW_LINKS)) return
            val reason = (error as? java.nio.file.FileSystemException)?.reason ?: error.javaClass.simpleName
            val detail = "$path ($reason)"
            if (firstFailure == null) firstFailure = detail
            failedFiles++
            Logger.warn("Cannot clear $label: $detail")
        }

        fun remove(path: Path, bytes: Long?, retry: Boolean = false) {
            try {
                val deleted = try {
                    Files.deleteIfExists(path)
                } catch (denied: AccessDeniedException) {
                    // Windows refuses to delete read-only files even in a writable cache.
                    if (File.separatorChar != '\\' || !Files.isRegularFile(path, NOFOLLOW_LINKS)) throw denied
                    val dos = Files.getFileAttributeView(path, DosFileAttributeView::class.java, NOFOLLOW_LINKS)
                    if (dos == null || !dos.readAttributes().isReadOnly) throw denied
                    dos.setReadOnly(false)
                    try {
                        Files.deleteIfExists(path)
                    } catch (e: IOException) {
                        runCatching { dos.setReadOnly(true) }
                        throw e
                    }
                }
                if (deleted && bytes != null) {
                    bytesFreed += bytes
                    filesDeleted++
                }
            } catch (e: IOException) {
                if (retry) report(path, e) else pending[path] = bytes
            } catch (e: SecurityException) {
                report(path, e)
            }
        }

        // Do not follow links or remove the category root. Visit children before
        // their directories so one locked file does not prevent sibling cleanup.
        try {
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (file == root) report(file, java.nio.file.NotDirectoryException(file.toString()))
                    else remove(file, if (attrs.isRegularFile) attrs.size() else 0L)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    report(file, exc)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) report(dir, exc)
                    else if (dir != root) remove(dir, null)
                    return FileVisitResult.CONTINUE
                }
            })
            if (pending.isNotEmpty()) {
                // Retry transient locks once, after all directory handles have closed.
                Thread.sleep(150)
                pending.forEach { (path, bytes) -> remove(path, bytes, retry = true) }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            report(root, e)
        } catch (e: IOException) {
            report(root, e)
        } catch (e: SecurityException) {
            report(root, e)
        }
        return DirResult(label, bytesFreed, filesDeleted, failedFiles, firstFailure)
    }
}
