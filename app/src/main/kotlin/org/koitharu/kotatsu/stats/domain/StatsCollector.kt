package org.koitharu.kotatsu.stats.domain

import androidx.room.withTransaction
import androidx.collection.LongSparseArray
import androidx.collection.set
import dagger.hilt.android.ViewModelLifecycle
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.RetainedLifecycleCoroutineScope
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.ui.ReaderState
import org.koitharu.kotatsu.stats.data.StatsEntity
import org.koitharu.kotatsu.stats.data.ReadingPaceRepository
import org.koitharu.kotatsu.readingcompanion.AchievementSession
import org.koitharu.kotatsu.readingcompanion.ReadingAchievementRepository
import javax.inject.Inject

@ViewModelScoped
class StatsCollector @Inject constructor(
	private val db: MangaDatabase,
	private val settings: AppSettings,
	private val readingPace: ReadingPaceRepository,
	private val achievements: ReadingAchievementRepository,
	lifecycle: ViewModelLifecycle,
) {

	private val viewModelScope = RetainedLifecycleCoroutineScope(lifecycle)
	private val stats = LongSparseArray<Entry>(1)

	@Synchronized
	fun onStateChanged(mangaId: Long, state: ReaderState) {
		if (!settings.isStatsEnabled) {
			return
		}
		val now = System.currentTimeMillis()
		val entry = stats[mangaId]
		if (entry == null) {
			stats[mangaId] = Entry(
				state = state,
				stats = StatsEntity(
					mangaId = mangaId,
					startedAt = now,
					duration = 0,
					pages = 0,
				),
				lastPageChangeAt = now,
			)
			return
		}
		val positionChanged = entry.state.chapterId != state.chapterId || entry.state.page != state.page
		val pagesDelta = if (entry.state.chapterId == state.chapterId && state.page > entry.state.page) 1 else 0
		val pageChangedAt = if (positionChanged) now else entry.lastPageChangeAt
		if (entry.state.chapterId == state.chapterId && entry.state.page != state.page) {
			readingPace.recordMangaPageTransition(
				mangaId, entry.state.chapterId, entry.state.page, state.chapterId, state.page,
				now - entry.lastPageChangeAt,
			)
		}
		val newEntry = entry.copy(
			state = state,
			stats = StatsEntity(
				mangaId = mangaId,
				startedAt = entry.stats.startedAt,
				duration = (now - entry.stats.startedAt).coerceAtLeast(0L),
				pages = entry.stats.pages + pagesDelta,
			),
			lastPageChangeAt = pageChangedAt,
		)
		stats[mangaId] = newEntry
		commit(newEntry.stats)
	}

	@Synchronized
	fun onPause(mangaId: Long) {
		if (!settings.isStatsEnabled) {
			stats.remove(mangaId)
			return
		}
		stats[mangaId]?.let { entry ->
			val now = System.currentTimeMillis()
			val final = entry.stats.copy(duration = (now - entry.stats.startedAt).coerceAtLeast(0L))
			commit(final, forceAchievementCheck = true)
			stats.remove(mangaId)
		}
	}

	private fun commit(entity: StatsEntity, forceAchievementCheck: Boolean = false) {
		viewModelScope.launch(Dispatchers.Default) {
			runCatchingCancellable {
				db.withTransaction {
					val dao = db.getStatsDao()
					val existing = dao.findAll(entity.mangaId).firstOrNull { it.startedAt == entity.startedAt }
					val shouldCheck = forceAchievementCheck || existing == null || entity.duration / 60_000L > existing.duration / 60_000L
					val before = if (shouldCheck) achievementSessions() else emptyList()
					dao.upsert(entity)
					if (shouldCheck) achievements.onStatsChanged(before, achievementSessions(), entity.startedAt + entity.duration)
				}
			}.onFailure { e ->
				e.printStackTraceDebug()
			}
		}
	}

	private suspend fun achievementSessions(): List<AchievementSession> = db.getStatsDao().findAchievementSessions().map {
		AchievementSession(it.mangaId, it.startedAt, it.duration, it.contentType)
	}

	private data class Entry(
		val state: ReaderState,
		val stats: StatsEntity,
		val lastPageChangeAt: Long,
	)
}
