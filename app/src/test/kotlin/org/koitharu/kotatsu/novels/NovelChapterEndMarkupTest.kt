package org.koitharu.kotatsu.novels

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelChapterEndMarkupTest {

	@Test fun namedChapterLinksToNextSpineChapterAndEscapesContent() {
		val markup = NovelChapterEndMarkup.render(
			finishedLabel = "Finished: Chapter <XX>",
			nextLabel = "Next: Epilogue & Notes",
			nextUrl = "https://novel.invalid/OEBPS/next.xhtml?x=1&y=2",
		)

		assertTrue(markup.contains("Finished: Chapter &lt;XX&gt;"))
		assertTrue(markup.contains("Next: Epilogue &amp; Notes"))
		assertTrue(markup.contains("href=\"https://novel.invalid/OEBPS/next.xhtml?x=1&amp;y=2\""))
	}

	@Test fun finalChapterShowsCompletionWithoutDeadNextLink() {
		val markup = NovelChapterEndMarkup.render("Book completed", null, null)

		assertTrue(markup.contains("Book completed"))
		assertFalse(markup.contains("kotatsu-next-chapter"))
	}
}
