package org.koitharu.kotatsu.stats.domain

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ReadingDashboardCalculatorTest {

	private val zone = ZoneId.of("UTC")
	private val today = LocalDate.of(2026, 11, 25)

	@Test
	fun weeklyTotalsCountUniqueTitlesAndZeroDaysInAverage() {
		val sessions = listOf(
			session(1, "2026-11-23T10:00:00Z", 60_000),
			session(1, "2026-11-23T11:00:00Z", 30_000),
			session(2, "2026-11-25T10:00:00Z", 30_000),
		)

		val result = ReadingDashboardCalculator.calculate(sessions, StatsPeriod.WEEK, DashboardContentType.ALL, today, zone)

		assertEquals(120_000L, result.totalDuration)
		assertEquals(40_000L, result.dailyAverage)
		assertEquals(2, result.titleCount)
		assertEquals(2, result.readingDays)
		assertEquals(3, result.elapsedDays)
		assertEquals(30_000L, result.dayDurations[LocalDate.of(2026, 11, 25)])
		assertEquals(90_000L, result.titleDurations[1L])
	}

	@Test
	fun sessionCrossingMidnightIsSplitForConsistencyAndStreak() {
		val sessions = listOf(session(4, "2026-11-24T23:59:00Z", 120_000))

		val result = ReadingDashboardCalculator.calculate(sessions, StatsPeriod.WEEK, DashboardContentType.ALL, today, zone)

		assertEquals(120_000L, result.totalDuration)
		assertEquals(2, result.readingDays)
		assertEquals(2, result.currentStreak)
		assertEquals(2, result.bestStreak)
		assertEquals(60_000L, result.dayDurations[LocalDate.of(2026, 11, 24)])
		assertEquals(60_000L, result.dayDurations[LocalDate.of(2026, 11, 25)])
	}

	@Test
	fun shortReadingSessionsRemainVisibleInActivityBins() {
		val result = ReadingDashboardCalculator.calculate(
			listOf(session(9, "2026-11-25T10:00:00Z", 1_500)),
			StatsPeriod.DAY,
			DashboardContentType.EPUB,
			today,
			zone,
		)

		assertEquals(1_500L, result.totalDuration)
		assertEquals(1_500L, result.bins.single { it.duration > 0L }.duration)
	}

	@Test
	fun contentTypeFilterAlsoAppliesToCompleteHistoryStreak() {
		val sessions = listOf(
			session(8, "2026-11-23T10:00:00Z", 60_000, DashboardContentType.MANGA),
			session(7, "2026-11-24T10:00:00Z", 60_000, DashboardContentType.EPUB),
			session(7, "2026-11-25T10:00:00Z", 60_000, DashboardContentType.EPUB),
		)

		val result = ReadingDashboardCalculator.calculate(sessions, StatsPeriod.DAY, DashboardContentType.EPUB, today, zone)

		assertEquals(60_000L, result.totalDuration)
		assertEquals(1, result.titleCount)
		assertEquals(2, result.currentStreak)
		assertEquals(2, result.bestStreak)
		assertEquals(mapOf(DashboardContentType.EPUB to 60_000L), result.contentDurations)
	}

	@Test
	fun allTimeUsesEarliestFilteredActivityAndTodayWithoutFabricatedStreak() {
		val result = ReadingDashboardCalculator.calculate(
			listOf(session(5, "2026-11-20T10:00:00Z", 20_000, DashboardContentType.MANGA)),
			StatsPeriod.ALL,
			DashboardContentType.EPUB,
			today,
			zone,
		)

		assertEquals(0L, result.totalDuration)
		assertEquals(0, result.titleCount)
		assertEquals(0, result.currentStreak)
		assertEquals(0, result.bestStreak)
		assertEquals(1, result.elapsedDays)
		assertEquals(emptyList<DashboardActivityBin>(), result.bins.filter { it.duration > 0 })
	}

	private fun session(
		id: Long,
		startedAt: String,
		duration: Long,
		type: DashboardContentType = DashboardContentType.EPUB,
	) = DashboardSession(id, java.time.Instant.parse(startedAt).toEpochMilli(), duration, type)
}
