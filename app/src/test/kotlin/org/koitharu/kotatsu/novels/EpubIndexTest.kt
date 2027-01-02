package org.koitharu.kotatsu.novels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EpubIndexTest {

	@get:Rule
	val folder = TemporaryFolder()

	private val full = EpubBook(
		"The Glass “Tide”", "Iona", listOf(EpubChapter("a b/1.xhtml", "One\n"), EpubChapter("2.xhtml", "")), "cover.jpg",
		EpubSeries("Tidemark", 2.5), "About", "en", "Press", "2026", "978", "EPUB",
	)

	@Test
	fun `a book comes back exactly as it was saved`() {
		val index = EpubIndex(folder.root, 1)
		val bare = EpubBook("", null, listOf(EpubChapter("1.xhtml", "1")), series = EpubSeries("Alone", null))
		index.saveBook("full", full)
		index.saveBook("bare", bare)
		assertEquals(full, index.book("full"))
		assertEquals(bare, index.book("bare"))
	}

	@Test
	fun `another app version reads the book again`() {
		EpubIndex(folder.root, 1).apply { saveBook("a", full); saveChapterLengths("a", listOf(5, 9)) }
		assertNull(EpubIndex(folder.root, 2).book("a"))
		assertNull(EpubIndex(folder.root, 2).chapterLengths("a", 2))
	}

	@Test
	fun `damaged or mismatched entries are ignored`() {
		val index = EpubIndex(folder.root, 1)
		index.saveChapterLengths("a", listOf(5, 9))
		assertEquals(listOf(5, 9), index.chapterLengths("a", 2))
		assertNull(index.chapterLengths("a", 3))
		File(folder.root, "b.book").writeText("{\"version\":1,\"title\":")
		assertNull(index.book("b"))
		index.delete("a")
		assertNull(index.chapterLengths("a", 2))
	}
}
