package org.koitharu.kotatsu.novels.catalog

import org.junit.Assert.assertEquals
import org.junit.Test

class EbookBatchListTest {
	@Test fun acceptsDeduplicatedGutenbergIdsAndTrustedDirectEpubsOnly() {
		val items = EbookBatchList.parse("""
			# list
			gutenberg:84
			https://www.gutenberg.org/ebooks/84
			https://standardebooks.org/ebooks/jane-austen/pride-and-prejudice/downloads/pride-and-prejudice.epub
			https://example.invalid/book.epub
			http://www.gutenberg.org/ebooks/3.epub
		""".trimIndent())
		assertEquals(2, items.size)
		assertEquals(GutenbergCatalog.ID, items[0].providerId)
		assertEquals(84, items[0].id)
		assertEquals(StandardEbooksCatalog.ID, items[1].providerId)
	}
}
