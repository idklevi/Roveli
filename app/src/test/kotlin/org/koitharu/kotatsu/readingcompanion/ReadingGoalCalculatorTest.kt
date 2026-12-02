package org.koitharu.kotatsu.readingcompanion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.history.data.LibraryRow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class ReadingGoalCalculatorTest {
	@Test fun sessionSplitsAtLocalMidnightAndMondayWeekBoundary() {
		val zone = ZoneId.of("America/Los_Angeles")
		val start = LocalDate.parse("2026-05-03").atTime(23, 30).atZone(zone).toInstant().toEpochMilli()
		val sessions = listOf(AchievementSession(1, start, 2 * 60 * 60_000L, "EPUB"))
		val days = ReadingGoalCalculator.dailyTotals(sessions, zone)
		assertEquals(30 * 60_000L, days[LocalDate.parse("2026-05-03")])
		assertEquals(90 * 60_000L, days[LocalDate.parse("2026-05-04")])
		assertEquals(90 * 60_000L, ReadingGoalCalculator.weekMillis(days, LocalDate.parse("2026-05-04")))
	}

	@Test fun sessionsUseCurrentLocalZoneAcrossSpringDstChange() {
		val zone = ZoneId.of("America/Los_Angeles")
		val start = Instant.parse("2026-03-08T09:30:00Z").toEpochMilli()
		val days = ReadingGoalCalculator.dailyTotals(listOf(AchievementSession(1, start, 2 * 60 * 60_000L, "EPUB")), zone)
		assertEquals(2 * 60 * 60_000L, days[LocalDate.parse("2026-03-08")])
	}

	@Test fun streakUsesMinimumAndAllowsCurrentDayGrace() {
		val days = mapOf(
			LocalDate.parse("2026-04-01") to 10L,
			LocalDate.parse("2026-04-02") to 10L,
			LocalDate.parse("2026-04-03") to 10L,
		)
		assertEquals(3 to 3, ReadingGoalCalculator.streaks(days, LocalDate.parse("2026-04-04"), 10L))
		assertEquals(0 to 0, ReadingGoalCalculator.streaks(days, LocalDate.parse("2026-04-04"), 11L))
		assertEquals(listOf(3, 7), ReadingGoalCalculator.streakMilestonesCrossed(2, 8))
		assertEquals(LocalDate.parse("2026-04-01"), ReadingGoalCalculator.currentStreakStart(days, LocalDate.parse("2026-04-04"), 10L))
		assertEquals(null, ReadingGoalCalculator.currentStreakStart(days, LocalDate.parse("2026-04-04"), 11L))
	}

	@Test fun contentScopeAndThresholdsAreExplicit() {
		val sessions = listOf(
			AchievementSession(1, 0, 20, "EPUB"),
			AchievementSession(2, 0, 30, "MANGA"),
		)
		val zone = ZoneId.of("UTC")
		assertEquals(20L, ReadingGoalCalculator.dailyTotals(sessions, zone, AchievementContentScope.EPUB).values.sum())
		assertEquals(30L, ReadingGoalCalculator.dailyTotals(sessions, zone, AchievementContentScope.MANGA).values.sum())
		assertTrue(ReadingGoalCalculator.crossesThreshold(9, 10, 10))
		assertFalse(ReadingGoalCalculator.crossesThreshold(10, 11, 10))
	}

	@Test fun backwardProgressDoesNotCrossAndLargeJumpsKeepHighestMilestone() {
		assertEquals(75, ReadingAchievementRepository.crossedMilestone(.5f, .8f))
		assertEquals(null, ReadingAchievementRepository.crossedMilestone(.8f, .6f))
		assertEquals(null, ReadingAchievementRepository.crossedMilestone(.25f, .25f))
	}

	@Test fun weeklyTotalsUseMondayAndCustomGoalCrossingIsOneWay() {
		val days = mapOf(
			LocalDate.parse("2026-06-01") to 30L,
			LocalDate.parse("2026-06-07") to 40L,
			LocalDate.parse("2026-06-08") to 50L,
		)
		assertEquals(mapOf(LocalDate.parse("2026-06-01") to 70L, LocalDate.parse("2026-06-08") to 50L), ReadingGoalCalculator.weeklyTotals(days))
		assertTrue(ReadingGoalCalculator.crossesThreshold(0, 120, 90))
		assertFalse(ReadingGoalCalculator.crossesThreshold(120, 150, 90))
	}

	@Test fun backlogProgressBucketsDoNotDuplicateTitleRows() {
		assertEquals(BacklogCounts(2, 2, 1, 1), ReadingCompanionPolicy.backlogCounts(listOf(null, 0f, .3f, .95f, 1f)))
	}

	@Test fun backlogFilterAppliesContentTypesCategoriesAndDeduplicatesRows() {
		val epub = LibraryRow(1, "Book", null, "Local", "file:///files/novel-epubs/1.epub", .3f, 0L, 1, null)
		val manhwa = LibraryRow(2, "Comic", null, "Source", "https://example/2", .5f, 0L, 10, "Action|Manhwa")
		val rows = listOf(epub, epub, manhwa)
		assertEquals(listOf(epub), ReadingBacklogFilter.filter(rows, setOf("EPUB", "MANHWA"), setOf(4), mapOf(1L to setOf(4), 2L to setOf(5))))
		assertEquals(listOf(manhwa), ReadingBacklogFilter.filter(rows, setOf("MANHWA"), emptySet(), emptyMap()))
		assertEquals(listOf(manhwa), ReadingBacklogFilter.filter(rows, setOf("EPUB", "MANHWA"), emptySet(), emptyMap()) { it.id == manhwa.id })
	}

	@Test fun achievementsRotateTemplatesAndSurpriseRespectsExplicitOptIn() {
		assertTrue("Missing alternatives: ${TestCompanionTemplates.tonesMissingAlternatives()}", TestCompanionTemplates.hasMultipleOptionsForEveryTone())
		val body = TestCompanionTemplates.render(CompanionKind.ACHIEVEMENT, CompanionTone.WITTY, false, 0,
			mapOf("title" to "Golden Son", "percent" to "50", "achievement" to "progress"))
		assertTrue(body.contains("Golden Son") || body.contains("50%"))
		repeat(20) {
			assertFalse(TestCompanionTemplates.render(CompanionKind.ACHIEVEMENT, CompanionTone.SURPRISE, false, it,
				mapOf("title" to "book", "percent" to "50", "achievement" to "progress")).contains("damn"))
		}
	}
}
