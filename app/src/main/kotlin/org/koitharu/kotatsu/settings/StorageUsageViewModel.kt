package org.koitharu.kotatsu.settings

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.local.data.CacheDir
import org.koitharu.kotatsu.local.data.LocalStorageManager
import org.koitharu.kotatsu.novels.NovelLibraryRepository
import java.io.File
import org.koitharu.kotatsu.settings.userdata.storage.StorageUsage
import javax.inject.Inject

@HiltViewModel
class StorageUsageViewModel @Inject constructor(
    private val storageManager: LocalStorageManager,
    private val novels: NovelLibraryRepository,
    @ApplicationContext private val context: Context,
) : BaseViewModel() {

    val storageUsage: StateFlow<StorageUsage?> = flow {
        emit(loadStorageUsage())
    }.withErrorHandling()
        .stateIn(viewModelScope + Dispatchers.Default, SharingStarted.WhileSubscribed(1000), null)

    private suspend fun loadStorageUsage(): StorageUsage {
        val pagesCacheSize = storageManager.computeCacheSize(CacheDir.PAGES)
		val otherCacheSize = (storageManager.computeCacheSize() - pagesCacheSize).coerceAtLeast(0L) +
			measureUniqueFiles(listOf(context.codeCacheDir)) + novels.store.temporaryBytes()
        val mangaDirs = storageManager.getReadableDirs()
        val storageSize = measureUniqueFiles(mangaDirs)
        val ebookSize = novels.store.storedBookBytes()
        val novelDirectory = novels.store.storageDirectory()
		val cacheDirs = listOfNotNull(context.cacheDir, context.codeCacheDir, context.externalCacheDir) + context.externalCacheDirs.filterNotNull()
		val excludedDirs = mangaDirs + novelDirectory + cacheDirs
		val appDataRoots = listOf(File(context.applicationInfo.dataDir)) + context.getExternalFilesDirs(null).filterNotNull()
		val appDataSize = measureUniqueFiles(appDataRoots, excludedDirs)
        val totalBytes = pagesCacheSize + otherCacheSize + storageSize + ebookSize + appDataSize
        val availableSpace = context.filesDir.usableSpace
        fun percent(bytes: Long) = if (totalBytes > 0) (bytes.toDouble() / totalBytes).toFloat() else 0f
        return StorageUsage(
            savedManga = StorageUsage.Item(
                bytes = storageSize,
                percent = percent(storageSize),
            ),
            ebooks = StorageUsage.Item(
                bytes = ebookSize,
                percent = percent(ebookSize),
            ),
            pagesCache = StorageUsage.Item(
                bytes = pagesCacheSize,
                percent = percent(pagesCacheSize),
            ),
            otherCache = StorageUsage.Item(
                bytes = otherCacheSize,
                percent = percent(otherCacheSize),
            ),
            appData = StorageUsage.Item(
                bytes = appDataSize,
                percent = percent(appDataSize),
            ),
            available = StorageUsage.Item(
                bytes = availableSpace,
                percent = 0f,
            ),
            totalUsed = totalBytes,
            storedBookCount = novels.store.storedBookCount(),
        )
    }

	private fun measureUniqueFiles(roots: List<File>, excluded: List<File> = emptyList()): Long {
		val excludedPaths = excluded.map { it.normalizedPath() }
		val measured = HashSet<String>()
		return roots.sumOf { root ->
			root.walkTopDown().filter { file ->
				if (!file.isFile) return@filter false
				val path = file.normalizedPath()
				path !in measured && excludedPaths.none { path == it || path.startsWith(it + File.separator) }
			}.sumOf { file ->
				measured.add(file.normalizedPath())
				file.length()
			}
		}
	}

	private fun File.normalizedPath(): String = runCatching { canonicalPath }.getOrDefault(absolutePath)
}
