package org.koitharu.kotatsu.stats.data

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.db.entity.ContentRating
import org.koitharu.kotatsu.core.model.withOverride
import org.koitharu.kotatsu.core.model.unwrap
import org.koitharu.kotatsu.core.ui.model.MangaOverride
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.novels.epubId
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.stats.domain.StatsPeriod
import org.koitharu.kotatsu.stats.domain.StatsRecord
import org.koitharu.kotatsu.stats.domain.DashboardContentType
import org.koitharu.kotatsu.stats.domain.DashboardSession
import org.koitharu.kotatsu.stats.domain.ReadingDashboard
import org.koitharu.kotatsu.stats.domain.ReadingDashboardCalculator
import org.koitharu.kotatsu.readingcompanion.AchievementSession
import org.koitharu.kotatsu.readingcompanion.ReadingAchievementRepository
import java.util.NavigableMap
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import java.time.LocalDate
import androidx.core.net.toUri
import javax.inject.Inject

class StatsRepository @Inject constructor(
	private val settings: AppSettings,
	private val db: MangaDatabase,
	private val achievements: ReadingAchievementRepository,
) {
	data class DashboardTitle(val manga: org.koitharu.kotatsu.parsers.model.Manga, val duration: Long, val progress: Float?, val type: DashboardContentType)
	data class DashboardSnapshot(val sessions: List<DashboardSession>, val titles: Map<Long, DashboardTitle>)
	data class EpubStatsSnapshot(
		val dashboard: ReadingDashboard,
		val progress: Float?,
		val currentChapter: Int?,
		val chapterCount: Int?,
		val firstRead: LocalDate?,
		val lastRead: LocalDate?,
		val lifetimeReadingDays: Int,
		val isOnDevice: Boolean,
	)

	suspend fun getDashboardSnapshot(categories: Set<Long>, mangaId: Long? = null): DashboardSnapshot {
		val dao = db.getStatsDao()
		val sessions = dao.findDashboardSessions(0L, System.currentTimeMillis(), categories, mangaId)
		val ids = sessions.mapTo(LinkedHashSet()) { it.mangaId }
		if (mangaId != null) ids += mangaId
		val titles = LinkedHashMap<Long, DashboardTitle>(ids.size)
		for (id in ids) {
			val row = db.getMangaDao().find(id) ?: continue
			var manga = row.toManga()
			val prefs = db.getPreferencesDao().find(id)
			if (prefs != null) {
				manga = manga.withOverride(MangaOverride(
					coverUrl = prefs.coverUrlOverride,
					title = prefs.titleOverride,
					contentRating = ContentRating(prefs.contentRatingOverride),
					author = prefs.authorOverride,
					description = prefs.descriptionOverride,
				))
			}
			val type = manga.dashboardContentType()
			titles[id] = DashboardTitle(manga, 0L, db.getHistoryDao().findProgress(id), type)
		}
		val dashboardSessions = sessions.mapNotNull { row ->
			titles[row.mangaId]?.let { title -> DashboardSession(row.mangaId, row.startedAt, row.duration, title.type) }
		}
		return DashboardSnapshot(dashboardSessions, titles)
	}

	suspend fun getEpubStats(manga: Manga, period: StatsPeriod): EpubStatsSnapshot {
		val id = manga.id
		val rows = db.getStatsDao().findAll(id)
		val type = manga.dashboardContentType()
		val sessions = rows.map { DashboardSession(id, it.startedAt, it.duration, type) }
		val dashboard = ReadingDashboardCalculator.calculate(sessions, period, type)
		val lifetime = ReadingDashboardCalculator.calculate(sessions, StatsPeriod.ALL, type)
		val history = db.getHistoryDao().find(id)
		val currentChapter = manga.chapters?.indexOfFirst { it.id == history?.chapterId }
			?.takeIf { it >= 0 }?.plus(1)
		val chapterCount = history?.chaptersCount?.takeIf { it > 0 }
			?: manga.chapters?.size?.takeIf { it > 0 }
		val path = manga.url.toUri().takeIf { it.scheme == "file" }?.path
		return EpubStatsSnapshot(
			dashboard = dashboard,
			progress = history?.percent,
			currentChapter = currentChapter,
			chapterCount = chapterCount,
			firstRead = rows.filter { it.duration > 0L }.minOfOrNull { it.startedAt }
				?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate() },
			lastRead = rows.filter { it.duration > 0L }.maxOfOrNull { it.startedAt + it.duration }
				?.let { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate() },
			lifetimeReadingDays = lifetime.readingDays,
			isOnDevice = path?.let { java.io.File(it).isFile } == true,
		)
	}

	private fun org.koitharu.kotatsu.parsers.model.Manga.dashboardContentType(): DashboardContentType {
		if (epubId() != null) return DashboardContentType.EPUB
		val source = source.unwrap()
		val contentType = (source as? org.koitharu.kotatsu.parsers.model.ParserMangaSource)?.contentType
		return when (contentType) {
			org.koitharu.kotatsu.parsers.model.ContentType.MANHWA -> DashboardContentType.MANHWA
			org.koitharu.kotatsu.parsers.model.ContentType.MANHUA -> DashboardContentType.MANHUA
			org.koitharu.kotatsu.parsers.model.ContentType.COMICS -> DashboardContentType.COMICS
			org.koitharu.kotatsu.parsers.model.ContentType.MANGA,
			org.koitharu.kotatsu.parsers.model.ContentType.ONE_SHOT -> DashboardContentType.MANGA
			else -> DashboardContentType.OTHER
		}
	}

	suspend fun getReadingStats(period: StatsPeriod, categories: Set<Long>, epubOnly: Boolean = false): List<StatsRecord> {
		val fromDate = if (period == StatsPeriod.ALL) {
			0L
		} else {
			System.currentTimeMillis() - TimeUnit.DAYS.toMillis(period.days.toLong())
		}
		val stats = db.getStatsDao().getDurationStats(fromDate, null, categories)
		val result = ArrayList<StatsRecord>(stats.size)
		var other = StatsRecord(null, 0)
		val records = stats.mapNotNull { (mangaEntity, duration) ->
			val manga = mangaEntity.toManga(emptySet(), null)
			if (epubOnly && manga.epubId() == null) null else StatsRecord(manga, duration)
		}
		val total = records.sumOf(StatsRecord::duration)
		for (record in records) {
			val manga = record.manga!!
			val duration = record.duration
			val percent = duration.toDouble() / total
			if (percent < 0.05 && !epubOnly) {
				other = other.copy(duration = other.duration + duration)
			} else {
				result += StatsRecord(
					manga = manga,
					duration = duration,
				)
			}
		}
		if (other.duration != 0L) {
			result += other
		}
		return result
	}

	suspend fun recordEpubSession(mangaId: Long, startedAt: Long, duration: Long) {
		if (!settings.isStatsEnabled || duration <= 0L) return
		val segments = splitAtLocalMidnight(startedAt, duration, java.time.ZoneId.systemDefault())
		db.withTransaction {
			val before = achievementSessions()
			for ((segmentStart, segmentDuration) in segments) {
				db.getStatsDao().addDuration(mangaId, segmentStart, segmentDuration)
			}
			achievements.onStatsChanged(before, achievementSessions(), startedAt + duration)
		}
	}

	private suspend fun achievementSessions(): List<AchievementSession> = db.getStatsDao().findAchievementSessions().map {
		AchievementSession(it.mangaId, it.startedAt, it.duration, it.contentType)
	}

	suspend fun getTimePerPage(mangaId: Long): Long = db.withTransaction {
		val dao = db.getStatsDao()
		val pages = dao.getReadPagesCount(mangaId)
		val time = if (pages >= 10) {
			dao.getAverageTimePerPage(mangaId)
		} else {
			dao.getAverageTimePerPage()
		}
		time
	}

	suspend fun getTotalPagesRead(mangaId: Long): Int {
		return db.getStatsDao().getReadPagesCount(mangaId)
	}

	suspend fun getMangaTimeline(mangaId: Long): NavigableMap<Long, Int> {
		val entities = db.getStatsDao().findAll(mangaId)
		val map = TreeMap<Long, Int>()
		for (e in entities) {
			map[e.startedAt] = e.pages
		}
		return map
	}

	suspend fun clearStats() {
		db.getStatsDao().clear()
	}

	fun observeHasStats(mangaId: Long): Flow<Boolean> = settings.observeAsFlow(AppSettings.KEY_STATS_ENABLED) {
		isStatsEnabled
	}.flatMapLatest { isEnabled ->
		if (isEnabled) {
			db.getStatsDao().observeRowCount(mangaId).map { it > 0 }
		} else {
			flowOf(false)
		}
	}.distinctUntilChanged()
}
