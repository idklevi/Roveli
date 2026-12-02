package org.koitharu.kotatsu.stats.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

enum class DashboardContentType {
	ALL, EPUB, MANGA, MANHWA, MANHUA, COMICS, OTHER;

	fun accepts(type: DashboardContentType) = this == ALL || this == type
}

data class DashboardSession(
	val mangaId: Long,
	val startedAt: Long,
	val duration: Long,
	val type: DashboardContentType,
)

data class DashboardActivityBin(val label: String, val start: Long, val duration: Long)

data class ReadingDashboard(
	val from: LocalDate,
	val through: LocalDate,
	val totalDuration: Long,
	val dailyAverage: Long,
	val titleCount: Int,
	val currentStreak: Int,
	val bestStreak: Int,
	val readingDays: Int,
	val elapsedDays: Int,
	val dayDurations: Map<LocalDate, Long>,
	val bins: List<DashboardActivityBin>,
	val mostActiveDay: LocalDate?,	
	val titleDurations: Map<Long, Long>,
	val contentDurations: Map<DashboardContentType, Long>,
)

object ReadingDashboardCalculator {
	private data class Slice(val date: LocalDate, val start: Long, val duration: Long, val mangaId: Long, val type: DashboardContentType)
	fun calculate(
		sessions: List<DashboardSession>,
		period: StatsPeriod,
		contentType: DashboardContentType,
		today: LocalDate = LocalDate.now(),
		zone: ZoneId = ZoneId.systemDefault(),
	): ReadingDashboard {
		val allFiltered = sessions.asSequence().filter { it.duration > 0 && contentType.accepts(it.type) }
			.flatMap { splitByDay(it, zone).asSequence() }
			.toList()
		val from = period.startDate(today, allFiltered.minOfOrNull { it.date } ?: today)
		val inPeriod = allFiltered.filter { !it.date.isBefore(from) && !it.date.isAfter(today) }
		val dayDurations = inPeriod.groupingBy { it.date }.fold(0L) { total, item -> total + item.duration }
		val days = ChronoUnit.DAYS.between(from, today).toInt() + 1
		val activeDates = allFiltered.map { it.date }.distinct().sorted()
		val todaySet = activeDates.toHashSet()
		val current = streakEnding(todaySet, today)
		val best = bestStreak(activeDates)
		val bins = buildBins(inPeriod, period, from, today, zone)
		return ReadingDashboard(
			from = from,
			through = today,
			totalDuration = inPeriod.sumOf { it.duration },
			dailyAverage = inPeriod.sumOf { it.duration } / days,
			titleCount = inPeriod.asSequence().map { it.mangaId }.distinct().count(),
			currentStreak = current,
			bestStreak = best,
			readingDays = dayDurations.size,
			elapsedDays = days,
			dayDurations = dayDurations,
			bins = bins,
			mostActiveDay = dayDurations.entries.maxWithOrNull(compareBy<Map.Entry<LocalDate, Long>> { it.value }.thenByDescending { it.key })?.key,
			titleDurations = inPeriod.groupingBy { it.mangaId }.fold(0L) { total, item -> total + item.duration },
			contentDurations = inPeriod.groupingBy { it.type }.fold(0L) { total, item -> total + item.duration },
		)
	}

	private fun splitByDay(session: DashboardSession, zone: ZoneId): List<Slice> {
		var cursor = Instant.ofEpochMilli(session.startedAt).atZone(zone)
		var remaining = session.duration
		val result = ArrayList<Slice>()
		while (remaining > 0) {
			val next = cursor.toLocalDate().plusDays(1).atStartOfDay(zone)
			val span = minOf(remaining, next.toInstant().toEpochMilli() - cursor.toInstant().toEpochMilli())
			if (span <= 0) break
			result += Slice(cursor.toLocalDate(), cursor.toInstant().toEpochMilli(), span, session.mangaId, session.type)
			cursor = cursor.plusNanos(span * 1_000_000)
			remaining -= span
		}
		return result
	}

	private fun StatsPeriod.startDate(today: LocalDate, earliest: LocalDate): LocalDate = when (this) {
		StatsPeriod.DAY -> today
		StatsPeriod.WEEK -> today.minusDays((today.dayOfWeek.value - 1).toLong())
		StatsPeriod.MONTH -> today.withDayOfMonth(1)
		StatsPeriod.MONTHS_3 -> today.minusMonths(2).withDayOfMonth(1)
		StatsPeriod.YEAR -> today.withDayOfYear(1)
		StatsPeriod.ALL -> earliest
	}

	private fun streakEnding(active: Set<LocalDate>, today: LocalDate): Int {
		var date = if (today in active) today else today.minusDays(1)
		if (date !in active) return 0
		var count = 0
		while (date in active) { count++; date = date.minusDays(1) }
		return count
	}

	private fun bestStreak(dates: List<LocalDate>): Int {
		var best = 0
		var current = 0
		var previous: LocalDate? = null
		for (date in dates) {
			current = if (previous?.plusDays(1) == date) current + 1 else 1
			best = maxOf(best, current)
			previous = date
		}
		return best
	}

	private fun buildBins(
		items: List<Slice>,
		period: StatsPeriod,
		from: LocalDate,
		today: LocalDate,
		zone: ZoneId,
	): List<DashboardActivityBin> {
		val unit = when (period) {
			StatsPeriod.DAY -> "hour"
			StatsPeriod.YEAR -> "month"
			StatsPeriod.ALL -> if (ChronoUnit.MONTHS.between(from, today) > 18) "year" else "month"
			else -> "day"
		}
		val totals = LinkedHashMap<String, Pair<Long, Long>>()
		for (item in items) {
			if (unit == "hour") {
				var cursor = Instant.ofEpochMilli(item.start).atZone(zone)
				var remaining = item.duration
				while (remaining > 0) {
					val hourStart = cursor.withMinute(0).withSecond(0).withNano(0)
					val nextHour = hourStart.plusHours(1)
					val span = minOf(remaining, nextHour.toInstant().toEpochMilli() - cursor.toInstant().toEpochMilli())
					if (span <= 0) break
					val key = "%02d:00".format(cursor.hour)
					val old = totals[key]
					totals[key] = (old?.first ?: hourStart.toInstant().toEpochMilli()) to ((old?.second ?: 0L) + span)
					cursor = cursor.plusNanos(span * 1_000_000)
					remaining -= span
				}
				continue
			}
			val key = when (unit) {
				"month" -> item.date.toString().substring(0, 7)
				"year" -> item.date.year.toString()
				else -> item.date.toString()
			}
			val binStart = when (unit) {
				"month" -> item.date.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()
				"year" -> item.date.withDayOfYear(1).atStartOfDay(zone).toInstant().toEpochMilli()
				else -> item.date.atStartOfDay(zone).toInstant().toEpochMilli()
			}
			val old = totals[key]
			totals[key] = (old?.first ?: binStart) to ((old?.second ?: 0L) + item.duration)
		}
		val keys = when (unit) {
			"hour" -> (0..23).map { "%02d:00".format(it) }
			"month" -> generateSequence(from.withDayOfMonth(1)) { previous ->
				val next = previous.plusMonths(1)
				if (next.isAfter(today.withDayOfMonth(1))) null else next
			}.map { it.toString().substring(0, 7) }.toList()
			"year" -> generateSequence(from.withDayOfYear(1)) { previous ->
				val next = previous.plusYears(1)
				if (next.isAfter(today.withDayOfYear(1))) null else next
			}.map { it.year.toString() }.toList()
			else -> generateSequence(from) { previous ->
				val next = previous.plusDays(1)
				if (next.isAfter(today)) null else next
			}.map(LocalDate::toString).toList()
		}
		return keys.map { key ->
			val start = totals[key]?.first ?: when (unit) {
				"hour" -> today.atStartOfDay(zone).plusHours(key.substringBefore(':').toLong()).toInstant().toEpochMilli()
				"month" -> LocalDate.parse("$key-01").atStartOfDay(zone).toInstant().toEpochMilli()
				"year" -> LocalDate.parse("$key-01-01").atStartOfDay(zone).toInstant().toEpochMilli()
				else -> LocalDate.parse(key).atStartOfDay(zone).toInstant().toEpochMilli()
			}
			DashboardActivityBin(key, start, totals[key]?.second ?: 0L)
		}
	}
}
