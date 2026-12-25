package org.koitharu.kotatsu.novels

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class EpubTextTest {

	private fun paragraphs(html: String) = EpubText.paragraphs(Jsoup.parse(html).body())

	@Test
	fun nestedBlocksAreReadOnce() {
		assertEquals(
			listOf("Before", "First quote.", "Second quote.", "After"),
			paragraphs("<p>Before</p><blockquote><p>First quote.</p><p>Second <i>quote</i>.</p></blockquote><p>After</p>"),
		)
	}

	@Test
	fun repeatedLinesAndLooseTextAreKept() {
		assertEquals(
			listOf("Yes.", "Yes.", "Loose bold text", "Inner"),
			paragraphs("<p>Yes.</p><p>Yes.</p><div>Loose <b>bold</b><br/>text<p>Inner</p></div>"),
		)
	}

	@Test
	fun scriptsAndBlankBlocksAreSkipped() {
		assertEquals(listOf("Text"), paragraphs("<script>var a</script><style>p{}</style><p> \n </p><p>Text</p>"))
	}

	@Test
	fun searchCountsMatchesPerChapterIgnoringCaseAndMarkup() {
		val file = File.createTempFile("search", ".epub")
		try {
			ZipOutputStream(file.outputStream()).use { zip ->
				zip.putNextEntry(ZipEntry("unused")); zip.closeEntry()
			}
			val pages = mapOf(
				"a" to "<p>The <i>Har</i>bor slept. A harbor wakes.</p><p>HARBOR</p>",
				"b" to "<p>Nothing here</p>",
				"c" to "<p>${"word ".repeat(40)}harbor ${"tail ".repeat(40)}</p>",
			)
			val book = EpubBook("T", null, pages.keys.map { EpubChapter(it, it) })
			ZipFile(file).use { archive ->
				val hits = EpubText.search(archive, book, " harbor ", { _, path -> pages.getValue(path) })
				assertEquals(listOf(0 to 3, 2 to 1), hits.map { it.chapter to it.matches })
				assertEquals("The Harbor slept. A harbor wakes.", hits[0].snippet)
				assertTrue(hits[1].snippet.startsWith("…word") && hits[1].snippet.endsWith("tail…") && "harbor" in hits[1].snippet)
				assertTrue(EpubText.search(archive, book, "  ", { _, path -> pages.getValue(path) }).isEmpty())
			}
		} finally {
			file.delete()
		}
	}
}
