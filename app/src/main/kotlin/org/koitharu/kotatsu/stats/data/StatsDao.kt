package org.koitharu.kotatsu.stats.data

import androidx.room.Dao
import androidx.room.MapColumn
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Upsert
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import org.koitharu.kotatsu.core.db.entity.MangaEntity
import kotlin.collections.forEach

@Dao
abstract class StatsDao {

	data class DashboardSession(
		val mangaId: Long,
		val startedAt: Long,
		val duration: Long,
	)

	data class AchievementSession(
		val mangaId: Long,
		val startedAt: Long,
		val duration: Long,
		val contentType: String,
	)

	@Query("SELECT stats.manga_id AS mangaId, stats.started_at AS startedAt, stats.duration AS duration, CASE WHEN manga.url LIKE '%/novel-epubs/%' THEN 'EPUB' ELSE 'MANGA' END AS contentType FROM stats JOIN manga ON manga.manga_id = stats.manga_id ORDER BY stats.started_at")
	abstract suspend fun findAchievementSessions(): List<AchievementSession>

	@RawQuery
	protected abstract suspend fun findDashboardSessionsImpl(query: SupportSQLiteQuery): List<DashboardSession>

	suspend fun findDashboardSessions(
		fromDate: Long,
		toDate: Long,
		categories: Set<Long>,
		mangaId: Long? = null,
	): List<DashboardSession> {
		val conditions = arrayListOf(
			"stats.started_at >= $fromDate",
			"stats.started_at <= $toDate",
		)
		if (categories.isNotEmpty()) {
			conditions += "stats.manga_id IN (SELECT manga_id FROM favourites WHERE category_id IN (${categories.joinToString(",")}))"
		}
		if (mangaId != null) conditions += "stats.manga_id = $mangaId"
		return findDashboardSessionsImpl(SimpleSQLiteQuery(
			"SELECT stats.manga_id AS mangaId, stats.started_at AS startedAt, stats.duration AS duration " +
			"FROM stats WHERE ${conditions.joinToString(" AND ")} ORDER BY stats.started_at",
		))
	}

	@Query("SELECT * FROM stats WHERE manga_id = :mangaId ORDER BY started_at")
	abstract suspend fun findAll(mangaId: Long): List<StatsEntity>

	@Query("SELECT MAX(started_at + duration) FROM stats WHERE duration > 0")
	abstract suspend fun findLatestSessionTime(): Long?

	@Query("SELECT IFNULL(SUM(pages),0) FROM stats WHERE manga_id = :mangaId")
	abstract suspend fun getReadPagesCount(mangaId: Long): Int

	@Query("SELECT IFNULL(SUM(duration)/SUM(pages), 0) FROM stats WHERE manga_id = :mangaId AND pages > 0")
	abstract suspend fun getAverageTimePerPage(mangaId: Long): Long

	@Query("SELECT IFNULL(SUM(duration)/SUM(pages), 0) FROM stats WHERE pages > 0")
	abstract suspend fun getAverageTimePerPage(): Long

	@Query("INSERT INTO stats (manga_id, started_at, duration, pages) VALUES (:mangaId, :startedAt, :duration, 0) ON CONFLICT(manga_id, started_at) DO UPDATE SET duration = duration + excluded.duration")
	abstract suspend fun addDuration(mangaId: Long, startedAt: Long, duration: Long)

	/** How much of each manga has actually gone past the reader's eyes, for everything they have read. */
	@Query("SELECT manga_id AS mangaId, SUM(pages) AS pages FROM stats GROUP BY manga_id")
	abstract suspend fun findPagesPerManga(): List<MangaPagesRead>

	/**
	 * Hands everything read of one manga to another: for a manga moved to another source, which is the same
	 * reading under a new id. The other has to be in the history already, as these rows hang on it. A session
	 * the other already has from the very same moment stays as it is.
	 */
	@Query("UPDATE OR IGNORE stats SET manga_id = :toMangaId WHERE manga_id = :fromMangaId")
	abstract suspend fun moveAll(fromMangaId: Long, toMangaId: Long)

	@Query("DELETE FROM stats")
	abstract suspend fun clear()

	@Query("SELECT COUNT(*) FROM stats WHERE manga_id = :mangaId")
	abstract fun observeRowCount(mangaId: Long): Flow<Int>

	@Upsert
	abstract suspend fun upsert(entity: StatsEntity)

	suspend fun getDurationStats(
		fromDate: Long,
		isNsfw: Boolean?,
		favouriteCategories: Set<Long>
	): Map<MangaEntity, Long> {
		val conditions = ArrayList<String>()
		conditions.add("stats.started_at >= $fromDate")
		if (favouriteCategories.isNotEmpty()) {
			val ids = favouriteCategories.joinToString(",")
			conditions.add("stats.manga_id IN (SELECT manga_id FROM favourites WHERE category_id IN ($ids))")
		}
		if (isNsfw != null) {
			val flag = if (isNsfw) 1 else 0
			conditions.add("manga.nsfw = $flag")
		}
		val where = conditions.joinToString(separator = " AND ")
		val query = SimpleSQLiteQuery(
			"SELECT manga.*, SUM(duration) AS d FROM stats LEFT JOIN manga ON manga.manga_id = stats.manga_id WHERE $where GROUP BY manga.manga_id ORDER BY d DESC",
		)
		return getDurationStatsImpl(query)
	}

	@RawQuery
	protected abstract suspend fun getDurationStatsImpl(
		query: SupportSQLiteQuery
	): Map<@MapColumn("manga") MangaEntity, @MapColumn("d") Long>

	@Query("SELECT * FROM stats ORDER BY started_at LIMIT :limit OFFSET :offset")
	protected abstract suspend fun findAll(offset: Int, limit: Int): List<StatsEntity>
	fun dumpEnabled(): Flow<StatsEntity> = flow {
		val window = 10
		var offset = 0
		while (currentCoroutineContext().isActive) {
			val list = findAll(offset, window)
			if (list.isEmpty()) {
				break
			}
			offset += window
			list.forEach { emit(it) }
		}
	}
}

data class MangaPagesRead(val mangaId: Long, val pages: Int)
