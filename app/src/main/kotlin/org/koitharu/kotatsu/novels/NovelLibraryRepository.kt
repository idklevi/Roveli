package org.koitharu.kotatsu.novels

import android.content.Context
import android.net.Uri
import java.time.Instant
import java.io.File
import java.util.zip.ZipFile
import java.util.concurrent.ConcurrentHashMap
import org.jsoup.Jsoup
import org.koitharu.kotatsu.bookmarks.domain.Bookmark
import org.koitharu.kotatsu.bookmarks.domain.BookmarksRepository
import androidx.core.net.toUri
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.model.MangaHistory
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.util.longHashCode
import org.koitharu.kotatsu.stats.data.StatsRepository
import org.koitharu.kotatsu.stats.data.ReadingPaceRepository
import org.koitharu.kotatsu.readingcompanion.ReadingAchievementRepository
import javax.inject.Inject
import javax.inject.Singleton
import javax.inject.Provider

/**
 * Maps EPUB metadata into the existing list and chapter contracts. The file URI
 * identifies the content type; chapter URLs identify the archive, never manga pages.
 */
@Singleton
class NovelLibraryRepository @Inject constructor(
	@ApplicationContext private val context: Context,
	private val favouritesProvider: Provider<FavouritesRepository>,
	private val historyProvider: Provider<HistoryRepository>,
	private val bookmarks: BookmarksRepository,
	private val statsRepository: StatsRepository,
	private val readingPaceRepository: ReadingPaceRepository,
	private val readingAchievements: ReadingAchievementRepository,
	private val database: MangaDatabase,
	@LocalStorageChanges private val changes: MutableSharedFlow<LocalManga?>,
) {
	internal data class SeriesContinuationTarget(val seriesId: Long, val seriesName: String, val manga: Manga)

	internal val store = NovelStore(context)
	private val publishLock = Mutex()
	private val historyLock = Mutex()
	private val progressLock = Mutex()
	private val progressModels = ConcurrentHashMap<String, NovelProgress>()
	internal val series = NovelSeriesDatabase(context)

	internal suspend fun nextAvailableSeriesBook(completedBookId: String): SeriesContinuationTarget? = withContext(Dispatchers.IO) {
		val books = store.list()
		val group = series.synchronize(books).firstOrNull { entry -> entry.books.any { it.book.id == completedBookId } }
			?: return@withContext null
		val index = group.books.indexOfFirst { it.book.id == completedBookId }
		for (volume in group.books.drop(index + 1)) {
			if (!store.file(volume.book.id).isFile) continue
			val manga = asManga(volume.book, false)
			if ((historyProvider.get().getOne(manga)?.percent ?: 0f) < 1f) {
				return@withContext SeriesContinuationTarget(group.id, group.name, manga)
			}
		}
		null
	}

	internal suspend fun progressModel(item: NovelStore.LocalBook): NovelProgress = withContext(Dispatchers.IO) {
		progressModels[item.id] ?: progressLock.withLock {
			progressModels.getOrPut(item.id) { NovelProgress(chapterLengths(item)) }
		}
	}

	/** Measuring a book means reading all of it, so the result is kept. */
	private fun chapterLengths(item: NovelStore.LocalBook): List<Int> =
		store.index.chapterLengths(item.id, item.book.chapters.size) ?: run {
			ZipFile(store.file(item.id)).use { archive ->
				item.book.chapters.map { chapter ->
					val entry = archive.getEntry(chapter.path)
					if (entry == null || entry.size !in 1..8_388_608) 1 else {
						runCatching {
							val bytes = java.io.ByteArrayOutputStream()
							archive.getInputStream(entry).use { it.copyBounded(bytes, 8_388_608) }
							Jsoup.parse(EpubMarkup.decode(bytes.toByteArray())).body().text().length
						}.getOrDefault(1)
					}
				}
			}.also { store.index.saveChapterLengths(item.id, it) }
		}
	private val favourites get() = favouritesProvider.get()

	internal fun asManga(item: NovelStore.LocalBook, withDetails: Boolean): Manga {
		val archive = store.file(item.id).toUri().toString()
		val cover = store.cover(item)?.toUri()?.toString()
		val book = item.book
		return Manga(
			id = mangaId(item.id),
			title = book.title.ifBlank { context.getString(R.string.unknown) },
			altTitles = emptySet(),
			url = archive,
			publicUrl = archive,
			source = LocalMangaSource,
			coverUrl = cover,
			largeCoverUrl = cover,
			chapters = if (withDetails) book.chapters.mapIndexed { index, chapter ->
				MangaChapter(
					id = chapterId(item.id, chapter.path),
					title = chapter.title,
					number = (index + 1).toFloat(),
					volume = 0,
					source = LocalMangaSource,
					uploadDate = 0L,
					url = archive,
					scanlator = null,
					branch = null,
				)
			} else null,
			rating = -1f,
			contentRating = null,
			tags = emptySet(),
			state = null,
			authors = setOfNotNull(book.author?.takeIf(String::isNotBlank)),
			description = book.description,
		)
	}

	fun localBooks(): List<LocalManga> = store.list().map { LocalManga(asManga(it, false)) }

	fun indexedBook(file: File, withDetails: Boolean): LocalManga? {
		val id = file.epubId() ?: return null
		require(store.file(id) == file)
		return LocalManga(asManga(store.open(id), withDetails), file)
	}

	fun details(manga: Manga): Manga {
		val id = requireNotNull(manga.epubId())
		return if (store.file(id).isFile) asManga(store.open(id), true) else {
			val historical = series.metadata(id)
			manga.copy(
				description = manga.description ?: historical?.description,
				authors = manga.authors.ifEmpty { setOfNotNull(historical?.author) },
				chapters = emptyList(),
			)
		}
	}

	internal fun historicalMetadata(id: String) = series.metadata(id)

	suspend fun delete(manga: Manga, id: String): Boolean = withContext(Dispatchers.IO) {
		store.delete(id)
	}

	suspend fun permanentlyDeleteRecord(manga: Manga) = withContext(Dispatchers.IO) {
		val id = requireNotNull(manga.epubId())
		database.withTransaction {
			database.getHistoryDao().permanentlyDelete(manga.id)
			database.getBookmarksDao().deleteForManga(manga.id)
			database.getFavouritesDao().permanentlyDelete(manga.id)
			if (!store.file(id).isFile) {
				database.getPreferencesDao().delete(manga.id)
				database.getMangaDao().find(manga.id)?.let { database.getMangaDao().delete(listOf(it.manga)) }
			}
		}
		store.clearReadingState(id)
		if (!store.file(id).isFile) {
			store.deleteHistoricalAssets(id)
			series.deleteRecord(id)
		}
	}

	suspend fun importEpub(uri: Uri): Unit = withContext(Dispatchers.IO) {
		importEpubBook(uri)
		Unit
	}

	internal suspend fun importEpubBook(uri: Uri, providerId: String? = null, sourceUrl: String? = null): String = withContext(Dispatchers.IO) {
		val item = store.import(uri)
		series.record(item.id, item.book)
		series.provenance(item.id, providerId, sourceUrl)
		publish(item)
		item.id
	}

	fun mangaForBookId(id: String): Manga = asManga(store.open(id), true)

	suspend fun importLegacyBackup(uri: Uri): Pair<Int, Int> = withContext(Dispatchers.IO) {
		val result = store.importBackup(uri)
		migrate()
		result
	}

	suspend fun migrate() = withContext(Dispatchers.IO) {
		val books = store.list()
		series.recordAll(books)
		// Publishing again rewrites the library record of every book, so that is only done after an update.
		val isUpdated = store.settings().getInt(PUBLISHED_VERSION, 0) != BuildConfig.VERSION_CODE
		for (item in books) {
			if (isUpdated || !isPublished(item)) publish(item)
			val key = "${item.id}.weightedProgress"
			if (!store.settings().getBoolean(key, false)) {
				historyLock.withLock {
					val manga = asManga(item, false)
					if (historyProvider.get().recalculateNovel(manga, item.book.chapters.map { chapterId(item.id, it.path) },
							progressModel(item))) {
						store.settings().edit().putBoolean(key, true).apply()
					}
				}
			}
		}
		if (isUpdated) store.settings().edit().putInt(PUBLISHED_VERSION, BuildConfig.VERSION_CODE).apply()
	}

	private suspend fun isPublished(item: NovelStore.LocalBook) = store.settings().getBoolean("${item.id}.kotatsuPublished", false) &&
		database.getLocalMangaIndexDao().findPath(mangaId(item.id)) != null

	private suspend fun publish(item: NovelStore.LocalBook) = publishLock.withLock {
		series.record(item.id, item.book)
		val settings = store.settings()
		val key = "${item.id}.kotatsuPublished"
		val manga = asManga(item, true)
		if (settings.getBoolean(key, false)) {
			changes.emit(LocalManga(manga))
			return@withLock
		}
		// Importing or indexing a local EPUB must never express the user's favourite choice.
		// The former automatic “Novels” category has no per-record provenance, so migration
		// deliberately preserves those existing records rather than deleting possible user choices.
		if (settings.getLong("${item.id}.lastOpened", 0L) > 0 || settings.contains("${item.id}.chapter")) {
			val index = store.chapter(item.id)
			val timestamp = settings.getLong("${item.id}.lastOpened", 0L).takeIf { it > 0 } ?: System.currentTimeMillis()
			recordHistory(item, index, store.lastPosition(item.id, index), recordedAt = timestamp, restore = true)
		}
		for (index in item.book.chapters.indices) {
			if (store.isBookmarked(item.id, index) && !isBookmarked(item, index)) {
				setBookmark(item, index, store.lastPosition(item.id, index), true)
			}
		}
		settings.edit().putBoolean(key, true).apply()
		changes.emit(LocalManga(manga))
	}

	internal suspend fun recordHistory(
		item: NovelStore.LocalBook,
		index: Int,
		fraction: Float,
		recordedAt: Long = System.currentTimeMillis(),
		restore: Boolean = false,
	) = historyLock.withLock {
		withContext(Dispatchers.IO) {
			val manga = asManga(item, true)
			val chapters = requireNotNull(manga.chapters)
			val chapterIndex = index.coerceIn(chapters.indices)
			val history = historyProvider.get()
			val previous = history.getOne(manga)
			if (previous != null && (restore || previous.updatedAt.toEpochMilli() > recordedAt)) return@withContext
			history.addOrUpdate(
				manga, chapters[chapterIndex].id, 0, NovelProgress.encodePosition(fraction),
				progressModel(item).fraction(chapterIndex, fraction), force = restore, recordedAt = recordedAt,
				notifyTracking = false,
			)
		}
	}

	internal suspend fun history(item: NovelStore.LocalBook): MangaHistory? = withContext(Dispatchers.IO) {
		historyProvider.get().getOne(asManga(item, true))
	}

	internal suspend fun recordReadingSession(
		item: NovelStore.LocalBook,
		index: Int,
		fraction: Float,
		startedAt: Long,
		duration: Long,
		fromIndex: Int,
		fromFraction: Float,
		measurePace: Boolean,
	) {
		recordHistory(item, index, fraction)
		val manga = asManga(item, false)
		statsRepository.recordEpubSession(manga.id, startedAt, duration)
		if (duration > 0L) {
			val model = progressModel(item)
			readingAchievements.recordEpubProgress(
				manga.id, manga.title, model.fraction(fromIndex, fromFraction), model.fraction(index, fraction), startedAt + duration,
			)
		}
		if (measurePace && index == fromIndex) withContext(Dispatchers.IO) {
			val counts = store.readableWordCounts(item)
			val chapterWords = counts.getOrNull(index) ?: return@withContext
			val mangaId = asManga(item, false).id
			readingPaceRepository.recordEpubProgress(
				mangaId, index,
				(chapterWords * fromFraction.coerceIn(0f, 1f)).toLong(),
				(chapterWords * fraction.coerceIn(0f, 1f)).toLong(),
				duration,
			)
		}
	}

	internal fun observeBookmarks(item: NovelStore.LocalBook) = bookmarks.observeBookmarks(asManga(item, false))

	private suspend fun isBookmarked(item: NovelStore.LocalBook, index: Int): Boolean =
		bookmarks.observeBookmark(asManga(item, false), chapterId(item.id, item.book.chapters[index].path), 0).first() != null

	internal suspend fun setBookmark(item: NovelStore.LocalBook, index: Int, fraction: Float, enabled: Boolean) {
		val manga = asManga(item, false)
		val id = chapterId(item.id, item.book.chapters[index].path)
		if (enabled) {
			bookmarks.addBookmark(Bookmark(manga, id, id, 0, NovelProgress.encodePosition(fraction), manga.coverUrl.orEmpty(),
				Instant.now(), progressModel(item).fraction(index, fraction)))
		} else bookmarks.removeBookmark(manga.id, id, 0)
	}

	companion object {
		private const val PUBLISHED_VERSION = "publishedVersion"

		fun mangaId(bookId: String): Long = "kotatsu:epub:$bookId".longHashCode()
		fun chapterId(bookId: String, path: String): Long = "kotatsu:epub:$bookId:$path".longHashCode()
	}
}

internal fun Manga.epubId(): String? {
	if (source != LocalMangaSource) return null
	val uri = url.toUri()
	if (uri.scheme != "file") return null
	return uri.path?.let { File(it).epubId() }
}

private fun File.epubId(): String? {
	if (parentFile?.name != "novel-epubs" || extension != "epub") return null
	return nameWithoutExtension.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
}
