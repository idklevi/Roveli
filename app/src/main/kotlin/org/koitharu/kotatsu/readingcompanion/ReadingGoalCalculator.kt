package org.koitharu.kotatsu.readingcompanion

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

enum class AchievementContentScope { ALL, EPUB, MANGA }

data class AchievementSession(
	val mangaId: Long,
	val startedAt: Long,
	val duration: Long,
	val contentType: String,
)

data class ReadingGoalOverview(
	val todayMillis: Long,
	val dailyGoalMinutes: Int,
	val weekMillis: Long,
	val weeklyGoalMinutes: Int,
	val monthCompletions: Int,
	val monthlyBookGoal: Int,
	val currentStreak: Int,
	val longestStreak: Int,
)

internal object ReadingGoalCalculator {
	fun dailyTotals(sessions: List<AchievementSession>, zone: ZoneId, scope: AchievementContentScope = AchievementContentScope.ALL): Map<LocalDate, Long> {
		val totals = HashMap<LocalDate, Long>()
		for (session in sessions) {
			if (session.duration <= 0 || !scope.accepts(session.contentType)) continue
			var cursor = Instant.ofEpochMilli(session.startedAt).atZone(zone)
			var remaining = session.duration
			while (remaining > 0L) {
				val next = cursor.toLocalDate().plusDays(1).atStartOfDay(zone)
				val span = minOf(remaining, next.toInstant().toEpochMilli() - cursor.toInstant().toEpochMilli())
				if (span <= 0L) break
				totals[cursor.toLocalDate()] = (totals[cursor.toLocalDate()] ?: 0L) + span
				cursor = cursor.plusNanos(span * 1_000_000L)
				remaining -= span
			}
		}
		return totals
	}

	fun weekMillis(daily: Map<LocalDate, Long>, date: LocalDate): Long {
		val monday = date.minusDays((date.dayOfWeek.value - 1).toLong())
		return daily.asSequence().filter { !it.key.isBefore(monday) && !it.key.isAfter(date) }.sumOf { it.value }
	}

	fun streaks(daily: Map<LocalDate, Long>, through: LocalDate, minimumMillis: Long): Pair<Int, Int> {
		val active = daily.filterValues { it >= minimumMillis }.keys
		var cursor = if (through in active) through else through.minusDays(1)
		var current = 0
		while (cursor in active) { current++; cursor = cursor.minusDays(1) }
		var best = 0
		var run = 0
		var previous: LocalDate? = null
		for (date in active.sorted()) {
			run = if (previous?.plusDays(1) == date) run + 1 else 1
			best = maxOf(best, run)
			previous = date
		}
		return current to best
	}

	fun currentStreakStart(daily: Map<LocalDate, Long>, through: LocalDate, minimumMillis: Long): LocalDate? {
		val active = daily.filterValues { it >= minimumMillis }.keys
		var cursor = if (through in active) through else through.minusDays(1)
		if (cursor !in active) return null
		while (cursor.minusDays(1) in active) cursor = cursor.minusDays(1)
		return cursor
	}

	fun weeklyTotals(daily: Map<LocalDate, Long>): Map<LocalDate, Long> = daily.keys
		.map { it.minusDays((it.dayOfWeek.value - 1).toLong()) }
		.distinct()
		.associateWith { monday -> daily.filterKeys { !it.isBefore(monday) && it.isBefore(monday.plusWeeks(1)) }.values.sum() }

	fun crossesThreshold(before: Long, after: Long, target: Long): Boolean = target > 0L && before < target && after >= target

	fun streakMilestonesCrossed(before: Int, after: Int): List<Int> =
		listOf(3, 7, 14, 30, 60, 100, 365).filter { it > before && it <= after }

	private fun AchievementContentScope.accepts(contentType: String): Boolean = when (this) {
		AchievementContentScope.ALL -> true
		AchievementContentScope.EPUB -> contentType == "EPUB"
		AchievementContentScope.MANGA -> contentType != "EPUB"
	}
}
