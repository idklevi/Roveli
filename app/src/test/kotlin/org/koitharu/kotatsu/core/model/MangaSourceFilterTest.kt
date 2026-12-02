package org.koitharu.kotatsu.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class MangaSourceFilterTest {

	@Test
	fun localStorageSourceIsExcludedFromQuickFilterSources() {
		assertEquals(
			listOf(TestMangaSource),
			listOf(LocalMangaSource, TestMangaSource).withoutLocalStorageSource(),
		)
	}
}
