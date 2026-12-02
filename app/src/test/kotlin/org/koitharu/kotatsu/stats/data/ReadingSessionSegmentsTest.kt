package org.koitharu.kotatsu.stats.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class ReadingSessionSegmentsTest {

	@Test fun sessionAcrossLocalMidnightSplitsDurationWithoutLoss() {
		val zone = ZoneId.of("America/Los_Angeles")
		val startedAt = Instant.parse("2026-11-26T07:30:00Z").toEpochMilli()
		val segments = splitAtLocalMidnight(startedAt, 2 * 60 * 60 * 1_000L, zone)

		assertEquals(listOf(30 * 60 * 1_000L, 90 * 60 * 1_000L), segments.map { it.second })
		assertEquals(2 * 60 * 60 * 1_000L, segments.sumOf { it.second })
		assertEquals(25, Instant.ofEpochMilli(segments[0].first).atZone(zone).dayOfMonth)
		assertEquals(26, Instant.ofEpochMilli(segments[1].first).atZone(zone).dayOfMonth)
	}

	@Test fun nonPositiveDurationCreatesNoSessionRows() {
		assertEquals(emptyList<Pair<Long, Long>>(), splitAtLocalMidnight(1_000L, 0L, ZoneId.of("UTC")))
		assertEquals(emptyList<Pair<Long, Long>>(), splitAtLocalMidnight(1_000L, -1L, ZoneId.of("UTC")))
	}
}
