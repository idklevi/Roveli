package org.koitharu.kotatsu.novels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubHighlightTest {

	private fun mark(id: Long, text: String = "text $id", note: String = "") =
		EpubHighlight(id, "c1.xhtml", id.toInt(), id.toInt() + 5, text, note = note)

	@Test
	fun survivesSavingWithQuotesAndNewLines() {
		val marks = listOf(mark(1, "He said \"no\" — 日本", "line one\nline two"))
		assertEquals(marks, EpubHighlight.decode(EpubHighlight.encode(marks)))
		assertTrue(EpubHighlight.decode("damaged").isEmpty())
		assertTrue(EpubHighlight.decode(null).isEmpty())
	}

	@Test
	fun restoringABackupKeepsNewerNotesOnTheDevice() {
		val merged = EpubHighlight.merge(listOf(mark(1, note = "edited"), mark(3)), listOf(mark(1, note = "old"), mark(2)))
		assertEquals(listOf(1L, 2L, 3L), merged.map { it.id })
		assertEquals("edited", merged.first().note)
	}

	@Test
	fun longSpeechIsSplitWithoutLosingOrBreakingWords() {
		val text = (1..400).joinToString(" ") { if (it % 9 == 0) "word$it." else "word$it" }
		val parts = splitForSpeech(text, 200)
		assertTrue(parts.all { it.length <= 200 })
		assertEquals(text, parts.joinToString(" "))
		assertEquals("a".repeat(450), splitForSpeech("a".repeat(450), 200).joinToString(""))
		assertEquals("😀".repeat(50), splitForSpeech("😀".repeat(50), 33).joinToString(""))
	}
}
