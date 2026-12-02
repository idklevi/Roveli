package org.koitharu.kotatsu.stats.data

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

internal fun splitAtLocalMidnight(startedAt: Long, duration: Long, zone: ZoneId): List<Pair<Long, Long>> {
	if (duration <= 0L) return emptyList()
	var cursor = Instant.ofEpochMilli(startedAt)
	val end = cursor.plusMillis(duration)
	val result = ArrayList<Pair<Long, Long>>()
	while (cursor < end) {
		val nextDay = cursor.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()
		val segmentEnd = minOf(end, nextDay)
		val segment = Duration.between(cursor, segmentEnd).toMillis()
		if (segment > 0L) result += cursor.toEpochMilli() to segment
		cursor = segmentEnd
	}
	return result
}
