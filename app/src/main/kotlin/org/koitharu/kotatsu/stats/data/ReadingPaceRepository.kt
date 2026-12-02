package org.koitharu.kotatsu.stats.data

import android.content.Context
import androidx.annotation.VisibleForTesting
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Stores bounded pace samples derived from forward reader progress. */
@Singleton
class ReadingPaceRepository @Inject constructor(
	@ApplicationContext context: Context,
) {
	private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

	@Synchronized
	fun recordEpubProgress(mangaId: Long, chapter: Int, fromWord: Long, toWord: Long, durationMillis: Long) {
		if (chapter < 0 || fromWord < 0 || toWord <= fromWord || durationMillis !in MIN_SAMPLE_MILLIS..MAX_SAMPLE_MILLIS) return
		val prefix = "$mangaId.epub.$chapter"
		val previousMaximum = preferences.getLong("$prefix.maximum", -1L)
		val maximum = maxOf(previousMaximum, fromWord)
		val newlyReadWords = toWord - maximum
		val wpm = if (previousMaximum >= 0L && fromWord < previousMaximum) 0L
		else newlyReadWords * 60_000L / durationMillis
		val edit = preferences.edit().putLong("$prefix.maximum", maxOf(maximum, toWord))
		if (newlyReadWords >= MIN_WORDS && wpm in MIN_WPM..MAX_WPM) {
			appendBounded(edit, "$mangaId.epub.wpm", wpm)
		}
		edit.apply()
	}

	fun epubWordsPerMinute(mangaId: Long): List<Long> = readSamples("$mangaId.epub.wpm")

	@Synchronized
	fun recordMangaPageTransition(mangaId: Long, previousChapter: Long, previousPage: Int, chapter: Long, page: Int, elapsedMillis: Long) {
		if (previousChapter != chapter || page - previousPage !in 1..2 || elapsedMillis !in MIN_PAGE_MILLIS..MAX_SAMPLE_MILLIS) return
		val pages = page - previousPage
		val millisPerPage = elapsedMillis / pages
		if (millisPerPage !in MIN_MILLIS_PER_PAGE..MAX_MILLIS_PER_PAGE) return
		val edit = preferences.edit()
		appendBounded(edit, "$mangaId.manga.millisPerPage", millisPerPage)
		edit.apply()
	}

	fun mangaMillisPerPage(mangaId: Long): List<Long> = readSamples("$mangaId.manga.millisPerPage")

	fun recordKnownChapterPageCount(mangaId: Long, chapterId: Long, pageCount: Int) {
		if (pageCount > 0) preferences.edit().putInt("$mangaId.manga.pages.$chapterId", pageCount).apply()
	}

	fun knownChapterPageCount(mangaId: Long, chapterId: Long): Int =
		preferences.getInt("$mangaId.manga.pages.$chapterId", 0)

	@VisibleForTesting
	internal fun clearForTests() = preferences.edit().clear().commit()

	private fun readSamples(key: String): List<Long> = preferences.getString(key, null)
		?.split(',')?.mapNotNull(String::toLongOrNull).orEmpty()

	private fun appendBounded(edit: android.content.SharedPreferences.Editor, key: String, sample: Long) {
		val samples = readSamples(key).takeLast(MAX_SAMPLES - 1) + sample
		edit.putString(key, samples.joinToString(","))
	}

	private companion object {
		const val PREFERENCES = "reading-pace-measurements"
		const val MAX_SAMPLES = 40
		const val MIN_WORDS = 8L
		const val MIN_WPM = 20L
		const val MAX_WPM = 1_000L
		const val MIN_SAMPLE_MILLIS = 20_000L
		const val MIN_PAGE_MILLIS = 2_000L
		const val MAX_SAMPLE_MILLIS = 300_000L
		const val MIN_MILLIS_PER_PAGE = 1_000L
		const val MAX_MILLIS_PER_PAGE = 300_000L
	}
}
