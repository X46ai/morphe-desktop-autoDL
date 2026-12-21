package app.morphe.gui.ui.components.settings

import app.morphe.engine.CacheManager
import app.morphe.engine.MorpheData
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class StorageStats(
    val directories: Map<CacheManager.Category, CacheManager.DirStats>,
    val freeBytes: Long,
)

/** Only display statistics are cached. Call read on the IO dispatcher. */
internal class StorageStatsCache(
    private val clock: () -> Long = System::nanoTime,
    private val revision: () -> Long = { CacheManager.storageRevision.value },
    private val scan: () -> StorageStats = {
        StorageStats(
            CacheManager.Category.entries.associateWith { CacheManager.getDirectoryStats(it.dir) },
            MorpheData.root.usableSpace,
        )
    },
) {
    private val mutex = Mutex()
    private var measuredAt = 0L
    private var measuredRevision = -1L
    @Volatile var last: StorageStats? = null
        private set

    suspend fun read(force: Boolean = false): StorageStats = mutex.withLock {
        val current = revision()
        last?.let {
            if (!force && measuredRevision == current && clock() - measuredAt < 60_000_000_000L) {
                return@withLock it
            }
        }
        // A download or deletion during the walk invalidates that scan too.
        var before = current
        var result = scan()
        while (before != revision()) {
            before = revision()
            result = scan()
        }
        measuredAt = clock()
        measuredRevision = before
        last = result
        result
    }
}
