package org.koitharu.kotatsu.readingcompanion

import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.db.MangaDatabase
import javax.inject.Inject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class ReadingAchievementAcknowledgementTest {
	@get:Rule val hiltRule = HiltAndroidRule(this)
	@Inject lateinit var database: MangaDatabase

	@Test fun completionAndSeriesDeliveryRemainIndependent(): Unit = runBlocking {
		hiltRule.inject()
		val dao = database.getReadingAchievementDao()
		val prefix = "disposable-ack:${System.nanoTime()}"
		val now = System.currentTimeMillis()
		val completion = ReadingAchievementEntity("$prefix:completed", "BOOK_COMPLETED", null, "Glass Horizon", "EPUB", null, 100, now, now + 60_000)
		val series = completion.copy(eventId = "$prefix:series", type = "SERIES_CONTINUATION")
		try {
			dao.insertIfNew(completion)
			dao.insertIfNew(series)
			assertEquals(1, dao.markDelivered(series.eventId, now))
			assertEquals(ReadingAchievementEntity.PENDING, dao.find(completion.eventId)?.deliveryState)
			assertEquals(0, dao.markDelivered(series.eventId, now + 1))
			assertEquals(1, dao.markDelivered(completion.eventId, now + 2))
			assertEquals(ReadingAchievementEntity.DELIVERED, dao.find(series.eventId)?.deliveryState)
			assertEquals(-1L, dao.insertIfNew(completion))
			assertEquals(-1L, dao.insertIfNew(series))
		} finally {
			database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE event_id IN (?, ?)", arrayOf(completion.eventId, series.eventId))
		}
	}
}
