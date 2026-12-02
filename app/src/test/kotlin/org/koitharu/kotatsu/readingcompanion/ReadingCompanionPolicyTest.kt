package org.koitharu.kotatsu.readingcompanion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class ReadingCompanionPolicyTest {

	@Test
	fun epubEstimateUsesMeasuredWordsPerMinuteAndRemainingWords() {
		val result = ReadingCompanionPolicy.estimateEpub(3_000, listOf(200, 210, 190), 30 * 60_000L)

		assertEquals(900_000L, result.remainingMillis)
		assertEquals(1, result.days)
	}

	@Test
	fun epubEstimateOmitsUnknownContentLengthOrInsufficientPaceData() {
		assertNull(ReadingCompanionPolicy.estimateEpub(null, listOf(200, 210, 190), 30 * 60_000L).remainingMillis)
		assertNull(ReadingCompanionPolicy.estimateEpub(3_000, listOf(200, 210), 30 * 60_000L).remainingMillis)
	}

	@Test
	fun pageEstimateRequiresKnownRemainingPagesAndUsablePace() {
		assertEquals(600_000L, ReadingCompanionPolicy.estimatePages(10, listOf(60_000L to 1, 70_000L to 1, 50_000L to 1), null).remainingMillis)
		assertNull(ReadingCompanionPolicy.estimatePages(null, emptyList(), null).remainingMillis)
	}

	@Test
	fun continueNotificationUsesMeasuredProgressAndEstimate() {
		val estimate = ReadingCompanionPolicy.estimateEpub(3_000, listOf(200, 210, 190), 30 * 60_000L)
		assertEquals("You’re 68% through Golden Son. About 15 minutes of reading remain. At your usual pace, you could finish within a day.",
			ReadingCompanionPolicy.continueReadingBody(.68f, "Golden Son", estimate))
	}

	@Test
	fun robustMeanRejectsExtremeSamplesAndRequiresThreeUsableSamples() {
		assertEquals(60_000L, ReadingCompanionPolicy.robustMean(listOf(60_000, 61_000, 59_000, 3_600_000)))
		assertNull(ReadingCompanionPolicy.robustMean(listOf(60_000, 61_000)))
	}

	@Test
	fun dailyGoalAndUnreadCountsHandleEmptyAndInvalidProgress() {
		assertTrue(ReadingCompanionPolicy.dailyGoalMet(600_000, 600_000))
		assertEquals(3, ReadingCompanionPolicy.unreadCount(listOf(null, 0f, Float.NaN, 0.25f)))
	}

	@Test
	fun reminderUsesLocalZoneAndSelectedDays() {
		val now = ZonedDateTime.of(2026, 11, 30, 18, 0, 0, 0, ZoneId.of("Asia/Kolkata"))
		val next = ReadingCompanionPolicy.nextReminder(now, LocalTime.of(19, 0), setOf(DayOfWeek.MONDAY))

		assertEquals(DayOfWeek.MONDAY, next?.dayOfWeek)
		assertEquals(now.zone, next?.zone)
		assertEquals(19, next?.hour)
	}

	@Test
	fun quietHoursCanCrossMidnight() {
		assertTrue(ReadingCompanionPolicy.inQuietHours(LocalTime.of(23, 30), LocalTime.of(22, 0), LocalTime.of(7, 0)))
		assertTrue(ReadingCompanionPolicy.inQuietHours(LocalTime.of(6, 59), LocalTime.of(22, 0), LocalTime.of(7, 0)))
		assertEquals(false, ReadingCompanionPolicy.inQuietHours(LocalTime.of(12, 0), LocalTime.of(22, 0), LocalTime.of(7, 0)))
	}

	@Test
	fun reminderTimeGateAcceptsBoundaryAndDelayedExecutionOnly() {
		assertFalse(ReadingCompanionPolicy.reminderTimeReached(LocalTime.of(18, 59, 59), LocalTime.of(19, 0)))
		assertTrue(ReadingCompanionPolicy.reminderTimeReached(LocalTime.of(19, 0), LocalTime.of(19, 0)))
		assertTrue(ReadingCompanionPolicy.reminderTimeReached(LocalTime.of(23, 0), LocalTime.of(19, 0)))
	}

	@Test
	fun weeklyRecapUsesConfiguredLocalPeriodAndAllowsShortDeliveryDelay() {
		val zone = ZoneId.of("Asia/Kolkata")
		val delayedMonday = ZonedDateTime.of(2026, 11, 30, 19, 0, 0, 0, zone)

		assertEquals(
			java.time.LocalDate.of(2026, 11, 23),
			ReadingCompanionPolicy.dueWeeklyRecapPeriod(delayedMonday, DayOfWeek.SUNDAY, LocalTime.of(20, 0)),
		)
		assertNull(ReadingCompanionPolicy.dueWeeklyRecapPeriod(
			ZonedDateTime.of(2026, 12, 2, 20, 0, 0, 0, zone), DayOfWeek.SUNDAY, LocalTime.of(20, 0),
		))
	}

	@Test
	fun weeklyRecapDoesNotRunBeforeConfiguredTime() {
		val sundayBeforeTime = ZonedDateTime.of(2026, 11, 29, 19, 59, 0, 0, ZoneId.of("Asia/Kolkata"))

		assertNull(ReadingCompanionPolicy.dueWeeklyRecapPeriod(sundayBeforeTime, DayOfWeek.SUNDAY, LocalTime.of(20, 0)))
	}

	@Test
	fun snoozeHonorsBothRequestedDelayAndMinimumNotificationInterval() {
		val now = 10_000_000L
		assertEquals(TimeUnit.HOURS.toMillis(1), ReadingCompanionPolicy.snoozeDelayMillis(now, now, 30, 1))
		assertEquals(TimeUnit.MINUTES.toMillis(45), ReadingCompanionPolicy.snoozeDelayMillis(now, now - TimeUnit.HOURS.toMillis(2), 45, 1))
	}

	@Test
	fun notificationSelectionChoosesHighestPriorityDeterministically() {
		val selected = ReadingCompanionPolicy.select(listOf(
			CompanionCandidate(CompanionKind.GOAL, "goal", "", 30),
			CompanionCandidate(CompanionKind.CONTINUE, "continue", "", 50),
			CompanionCandidate(CompanionKind.INACTIVITY, "inactive", "", 80),
		))
		assertEquals(CompanionKind.INACTIVITY, selected?.kind)
	}

	@Test
	fun surpriseNeverUsesRoastWithoutExplicitOptIn() {
		repeat(30) {
			val rendered = TestCompanionTemplates.render(CompanionKind.CONTINUE, CompanionTone.SURPRISE, false, it)
			assertTrue(rendered != "Finish the damn book.")
		}
	}

	@Test
	fun templateRendersDynamicPlaceholders() {
		assertEquals("12 unread titles and 3 unfinished", TestCompanionTemplates.render(CompanionKind.BACKLOG, CompanionTone.MINIMAL, false, 0,
			mapOf("count" to "12", "unread" to "12", "unfinished" to "3")))
	}

	@Test
	fun nearCompletionTemplateUsesPrivacySafeTitleAndProgressValues() {
		assertEquals(
			"Nearly there: Current title",
			TestCompanionTemplates.render(CompanionKind.NEAR_COMPLETION, CompanionTone.MINIMAL, false, 0,
				mapOf("title" to "Current title", "percent" to "94")),
		)
		assertTrue(TestCompanionTemplates.render(CompanionKind.NEAR_COMPLETION, CompanionTone.ROAST, false, 0,
			mapOf("title" to "Current title", "percent" to "94")).contains("Current title"))
	}

	@Test
	fun templateRotationSkipsRecentlyUsedWording() {
		val first = TestCompanionTemplates.render(CompanionKind.CONTINUE, CompanionTone.WITTY, false, 0)
		val second = TestCompanionTemplates.render(CompanionKind.CONTINUE, CompanionTone.WITTY, false, 1, recent = setOf(first))
		assertTrue(first != second)
	}

	@Test
	fun localAvailabilityRequiresExistingReadableFileOrDirectory() {
		val file = kotlin.io.path.createTempFile("roveli-offline", ".epub").toFile()
		try {
			assertTrue(ReadingCompanionPolicy.isReadableLocalContent(file))
			assertTrue(ReadingCompanionPolicy.isReadableLocalContent(checkNotNull(file.parentFile)))
		} finally {
			file.delete()
		}
		assertFalse(ReadingCompanionPolicy.isReadableLocalContent(file))
	}

	@Test
	fun everyNotificationCategoryHasSafeTemplatesForEveryPersonality() {
		CompanionKind.entries.forEach { kind ->
			CompanionTone.entries.forEach { tone ->
				val safe = TestCompanionTemplates.render(kind, tone, false, 0, mapOf(
					"title" to "Current title", "series" to "Current series", "percent" to "90",
					"achievement" to "reading milestone", "unread" to "2", "unfinished" to "1",
				))
				assertTrue("$kind/$tone returns a message", safe.isNotBlank())
				assertFalse("$kind/$tone keeps explicit language opt-in", safe.contains("damn", ignoreCase = true) || safe.contains("ass", ignoreCase = true))
			}
		}
	}

	@Test
	fun allResourceVariantsSubstituteValuesAndKeepExplicitLanguageOptIn() {
		val values = mapOf("title" to "Glass Archive", "series" to "Glass Chronicles",
			"percent" to "73", "achievement" to "Daily goal complete", "unread" to "12", "unfinished" to "3")
		CompanionKind.entries.forEach { kind ->
			CompanionTone.entries.forEach { tone ->
				repeat(24) { seed ->
					val safe = TestCompanionTemplates.render(kind, tone, false, seed, values)
					assertFalse("Unresolved variable in $kind/$tone: $safe", safe.contains('{') || safe.contains('}'))
					assertFalse("Explicit copy without opt-in in $kind/$tone: $safe", Regex("\\b(damn|ass)\\b", RegexOption.IGNORE_CASE).containsMatchIn(safe))
					assertTrue(TestCompanionTemplates.render(kind, tone, true, seed, values).isNotBlank())
				}
			}
		}
	}
}
