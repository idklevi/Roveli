package org.koitharu.kotatsu.readingcompanion

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.stats.data.ReadingPaceRepository

@RunWith(AndroidJUnit4::class)
class ReadingPaceRepositoryTest {

	@Test fun acceptsForwardEpubAndAdjacentMangaProgressOnly() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val repository = ReadingPaceRepository(context)
		val id = System.nanoTime()
		assertTrue(repository.epubWordsPerMinute(id).isEmpty())
		repository.recordEpubProgress(id, 0, 0, 100, 60_000)
		repository.recordEpubProgress(id, 0, 100, 200, 60_000)
		repository.recordEpubProgress(id, 0, 200, 300, 60_000)
		assertEquals(listOf(100L, 100L, 100L), repository.epubWordsPerMinute(id))
		repository.recordEpubProgress(id, 1, 0, 10_000, 20_000)
		assertEquals(3, repository.epubWordsPerMinute(id).size)

		repository.recordMangaPageTransition(id, 10, 1, 10, 2, 60_000)
		repository.recordMangaPageTransition(id, 10, 2, 10, 8, 20_000)
		repository.recordMangaPageTransition(id, 10, 2, 10, 1, 2_000)
		repository.recordMangaPageTransition(id, 10, 8, 11, 0, 60_000)
		assertEquals(listOf(60_000L), repository.mangaMillisPerPage(id))
	}
}
