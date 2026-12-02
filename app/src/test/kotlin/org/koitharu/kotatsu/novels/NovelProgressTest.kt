package org.koitharu.kotatsu.novels

import org.junit.Assert.assertEquals
import org.junit.Test
import org.koitharu.kotatsu.list.domain.ReadingProgress

class NovelProgressTest {
	@Test fun weightsUnequalSpineDocumentsAndKeepsChapterBoundaryContinuous() {
		val model = NovelProgress(listOf(600, 100, 300))
		assertEquals(0f, model.fraction(0, 0f), 0f)
		assertEquals(.30f, model.fraction(0, .5f), .00001f)
		assertEquals(.60f, model.fraction(0, 1f), .00001f)
		assertEquals(model.fraction(0, 1f), model.fraction(1, 0f), 0f)
		assertEquals(.85f, model.fraction(2, .5f), .00001f)
	}

	@Test fun storedLocationReturnsTheSamePercentage() {
		val model = NovelProgress(listOf(1234, 8765))
		val position = .781439f
		val restored = NovelProgress.encodePosition(position) / 10_000f
		assertEquals(model.fraction(1, position), model.fraction(1, restored), 0f)
	}

	@Test fun roundsDisplayWithoutMarkingAnUnfinishedBookComplete() {
		val model = NovelProgress(listOf(100_000, 1))
		assertEquals("80", ReadingProgress.percentToString(.796f, true))
		assertEquals("99", ReadingProgress.percentToString(model.fraction(1, .99999f), true))
		assertEquals("100", ReadingProgress.percentToString(model.fraction(1, 1f), true))
	}
}
