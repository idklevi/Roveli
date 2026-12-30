package org.koitharu.kotatsu.novels

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.nio.charset.Charset

class EpubMarkupTest {

	private fun textOf(html: String) = Jsoup.parse(EpubMarkup.decode(html.toByteArray())).body().text()

	@Test
	fun emptyXhtmlElementsDoNotSwallowTheChapter() {
		for (head in listOf("<title/>", "<title />", "<script src=\"a.js\"/>", "<style type='text/css'/>")) {
			assertEquals(head, "Story", textOf("<html><head>$head</head><body><p>Story</p></body></html>"))
		}
		val anchored = Jsoup.parse(EpubMarkup.expandEmptyElements("<body><a id=\"p1\"/><p>Story</p></body>"))
		assertEquals("", anchored.selectFirst("a")!!.text())
	}

	@Test
	fun otherMarkupStaysAsItIs() {
		val same = "<p title='a/>b'>1 < 2 <br/><img src=\"x/\"/><hr /></p><!-- <a/> --><![CDATA[<b/>]]>"
		assertEquals(same, EpubMarkup.expandEmptyElements(same))
		val plain = "<p>nothing to do</p>"
		assertSame(plain, EpubMarkup.expandEmptyElements(plain))
		assertEquals("<p>it's</p><i></i> <q", EpubMarkup.expandEmptyElements("<p>it's</p><i/> <q"))
	}

	@Test
	fun textIsReadInItsOwnEncoding() {
		val body = "<html><body>café “naïve”</body></html>"
		fun read(text: String, charset: Charset) = Jsoup.parse(EpubMarkup.decode(text.toByteArray(charset))).body().text()
		assertEquals("café “naïve”", read(body, Charsets.UTF_8))
		assertEquals("café “naïve”", read("\uFEFF$body", Charsets.UTF_8))
		assertEquals("café “naïve”", read(body, Charsets.UTF_16))
		assertEquals("café “naïve”", read(body, Charsets.UTF_16LE))
		assertEquals("café “naïve”", read(body, Charset.forName("windows-1252")))
		val cyrillic = "<?xml version=\"1.0\" encoding=\"windows-1251\"?><html><body>Привет</body></html>"
		assertEquals("Привет", read(cyrillic, Charset.forName("windows-1251")))
	}

	@Test
	fun aLargePageIsHandledQuickly() {
		val page = "<p>line <a id='x'/> of text</p>".repeat(200_000)
		val started = System.nanoTime()
		EpubMarkup.decode(page.toByteArray())
		assert(System.nanoTime() - started < 5_000_000_000L)
	}
}
