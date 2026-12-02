package org.koitharu.kotatsu.readingcompanion

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

internal enum class ReadingAchievementType {
	PROGRESS, BOOK_COMPLETED, DAILY_GOAL, WEEKLY_GOAL, MONTHLY_GOAL, STREAK, SERIES_CONTINUATION,
}

@Singleton
class ReadingAchievementRepository @Inject constructor(
	@ApplicationContext private val context: Context,
	private val database: MangaDatabase,
) {
	private val settings get() = ReadingCompanionSettings(context)
	private val dao get() = database.getReadingAchievementDao()

	suspend fun recordEpubProgress(mangaId: Long, title: String, from: Float, to: Float, now: Long = ReadingCompanionClock.nowMillis()) {
		if (!from.isFinite() || !to.isFinite() || to <= from) return
		val crossed = crossedMilestone(from, to)
		val type = if (to >= 1f && from < 1f) ReadingAchievementType.BOOK_COMPLETED else ReadingAchievementType.PROGRESS
		if (type == ReadingAchievementType.PROGRESS && crossed == null) return
		database.withTransaction {
			if (database.getStatsDao().findAll(mangaId).none { it.duration > 0L }) return@withTransaction
			if (type == ReadingAchievementType.BOOK_COMPLETED) {
				insertEvent(
					eventId = "title:$mangaId:completed",
					type = type,
					titleId = mangaId,
					title = title,
					contentType = "EPUB",
					periodKey = null,
					percent = 100,
					now = now,
				)
				maybeCreateMonthlyGoal(now)
				insertEvent(
					eventId = "title:$mangaId:series",
					type = ReadingAchievementType.SERIES_CONTINUATION,
					titleId = mangaId,
					title = title,
					contentType = "EPUB",
					periodKey = null,
					percent = 100,
					now = now,
				)
			} else {
				insertEvent(
					eventId = "title:$mangaId:progress:$crossed",
					type = type,
					titleId = mangaId,
					title = title,
					contentType = "EPUB",
					periodKey = null,
					percent = crossed,
					now = now,
				)
			}
		}
	}

	/** Called in the same Room transaction as a real, non-incognito stats update. */
	suspend fun onStatsChanged(before: List<AchievementSession>, after: List<AchievementSession>, now: Long = ReadingCompanionClock.nowMillis()) {
		val zone = ZoneId.systemDefault()
		val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
		val scope = settings.goalContentScope
		val beforeDays = ReadingGoalCalculator.dailyTotals(before, zone, scope)
		val afterDays = ReadingGoalCalculator.dailyTotals(after, zone, scope)
		val dailyTarget = TimeUnit.MINUTES.toMillis(settings.dailyGoalMinutes.toLong())
		if (dailyTarget > 0L) {
			for ((date, total) in afterDays) {
				if (ReadingGoalCalculator.crossesThreshold(beforeDays[date] ?: 0L, total, dailyTarget)) {
					insertEvent("daily:$date", ReadingAchievementType.DAILY_GOAL, null, null, scope.name, date.toString(), null, now)
				}
			}
		}
		val beforeWeeks = ReadingGoalCalculator.weeklyTotals(beforeDays)
		val afterWeeks = ReadingGoalCalculator.weeklyTotals(afterDays)
		val weeklyTarget = TimeUnit.MINUTES.toMillis(settings.weeklyGoalMinutes.toLong())
		if (weeklyTarget > 0L) {
			for ((monday, total) in afterWeeks) {
				if (ReadingGoalCalculator.crossesThreshold(beforeWeeks[monday] ?: 0L, total, weeklyTarget)) {
					insertEvent("weekly:$monday", ReadingAchievementType.WEEKLY_GOAL, null, null, scope.name, monday.toString(), null, now)
				}
			}
		}
		val minimum = TimeUnit.MINUTES.toMillis(settings.streakMinimumMinutes.toLong())
		val beforeStreak = ReadingGoalCalculator.streaks(beforeDays, today, minimum).first
		val afterStreak = ReadingGoalCalculator.streaks(afterDays, today, minimum).first
		val newlyReached = ReadingGoalCalculator.streakMilestonesCrossed(beforeStreak, afterStreak).maxOrNull()
		if (newlyReached != null) {
			val runStart = ReadingGoalCalculator.currentStreakStart(
				afterDays, today, minimum,
			) ?: today
			insertEvent("streak:$runStart:$newlyReached", ReadingAchievementType.STREAK, null, null, scope.name, runStart.toString(), newlyReached, now)
		}
	}

	suspend fun overview(now: Long = ReadingCompanionClock.nowMillis()): ReadingGoalOverview {
		val zone = ZoneId.systemDefault()
		val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
		val days = ReadingGoalCalculator.dailyTotals(database.getStatsDao().findAchievementSessions().map {
			AchievementSession(it.mangaId, it.startedAt, it.duration, it.contentType)
		}, zone, settings.goalContentScope)
		val streaks = ReadingGoalCalculator.streaks(days, today, TimeUnit.MINUTES.toMillis(settings.streakMinimumMinutes.toLong()))
		val monthStart = today.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()
		val nextMonth = today.plusMonths(1).withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()
		return ReadingGoalOverview(
			todayMillis = days[today] ?: 0L,
			dailyGoalMinutes = settings.dailyGoalMinutes,
			weekMillis = ReadingGoalCalculator.weekMillis(days, today),
			weeklyGoalMinutes = settings.weeklyGoalMinutes,
			monthCompletions = dao.countCompletions(monthStart, nextMonth, settings.goalContentScope.name),
			monthlyBookGoal = settings.monthlyBookGoal,
			currentStreak = streaks.first,
			longestStreak = streaks.second,
		)
	}

	suspend fun pending(now: Long = ReadingCompanionClock.nowMillis()): List<ReadingAchievementEntity> =
		dao.pending(now, now - EVENT_LIFETIME_MILLIS)

	suspend fun markDelivered(eventId: String, now: Long = ReadingCompanionClock.nowMillis()) {
		dao.markDelivered(eventId, now)
	}

	fun isNotificationEnabled(type: String): Boolean = when (type) {
		ReadingAchievementType.PROGRESS.name -> settings.milestonesEnabled
		ReadingAchievementType.BOOK_COMPLETED.name -> settings.completionEnabled
		ReadingAchievementType.DAILY_GOAL.name -> settings.dailyGoalAchievementEnabled
		ReadingAchievementType.WEEKLY_GOAL.name -> settings.weeklyGoalAchievementEnabled
		ReadingAchievementType.MONTHLY_GOAL.name -> settings.monthlyGoalAchievementEnabled
		ReadingAchievementType.STREAK.name -> settings.streaksEnabled
		else -> false
	}

	private suspend fun maybeCreateMonthlyGoal(now: Long) {
		val target = settings.monthlyBookGoal
		if (target <= 0 || !settings.goalContentScope.accepts("EPUB")) return
		val zone = ZoneId.systemDefault()
		val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
		val month = today.withDayOfMonth(1)
		val monthEnd = month.plusMonths(1)
		val count = dao.countCompletions(month.atStartOfDay(zone).toInstant().toEpochMilli(), monthEnd.atStartOfDay(zone).toInstant().toEpochMilli(), settings.goalContentScope.name)
		if (count >= target) {
			insertEvent("monthly:$month", ReadingAchievementType.MONTHLY_GOAL, null, null, settings.goalContentScope.name, month.toString(), count, now)
		}
	}

	private suspend fun insertEvent(
		eventId: String,
		type: ReadingAchievementType,
		titleId: Long?,
		title: String?,
		contentType: String,
		periodKey: String?,
		percent: Int?,
		now: Long,
	) {
		dao.insertIfNew(
			ReadingAchievementEntity(
				eventId = eventId,
				type = type.name,
				titleId = titleId,
				title = title,
				contentType = contentType,
				periodKey = periodKey,
				progressPercent = percent,
				createdAt = now,
				expiresAt = now + EVENT_LIFETIME_MILLIS,
			),
		)
	}

	companion object {
		private const val EVENT_LIFETIME_MILLIS = 3L * 24 * 60 * 60 * 1000

		internal fun crossedMilestone(from: Float, to: Float): Int? {
			if (!from.isFinite() || !to.isFinite() || to <= from || to >= 1f) return null
			return listOf(25, 50, 75, 90).lastOrNull { from < it / 100f && to >= it / 100f }
		}
	}
}

private fun AchievementContentScope.accepts(contentType: String): Boolean = when (this) {
	AchievementContentScope.ALL -> true
	AchievementContentScope.EPUB -> contentType == "EPUB"
	AchievementContentScope.MANGA -> contentType != "EPUB"
}
