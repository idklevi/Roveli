package org.koitharu.kotatsu.novels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class EpubBookTest {

	@get:Rule val folder = TemporaryFolder()

	@Test fun countsReadableWordsWithoutNavigationOrHiddenMarkup() {
		val file = folder.newFile()
		ZipOutputStream(file.outputStream()).use { zip ->
			zip.putNextEntry(ZipEntry("OPS/short.xhtml"))
			zip.write("<html><head><title>not counted</title><style>not counted</style></head><body><nav>menu links</nav><p>Four readable words.</p><script>not counted</script><span hidden>hidden words</span><span epub:type='pagebreak'>page 12</span></body></html>".toByteArray())
			zip.closeEntry()
			zip.putNextEntry(ZipEntry("OPS/long.xhtml"))
			zip.write("<html><body><p>One two three four five six seven.</p></body></html>".toByteArray())
			zip.closeEntry()
		}
		ZipFile(file).use { zip ->
			assertEquals(3L, EpubParser.readableWordCount(zip, "OPS/short.xhtml"))
			assertEquals(7L, EpubParser.readableWordCount(zip, "OPS/long.xhtml"))
		}
	}

	@Test fun readsSpineOrderAndKeepsStoryContainingAnEmbeddedLandmark() {
		val book = parse(
			"""
			<manifest>
				<item id="a" href="Text/chapter%202.xhtml" media-type="application/xhtml+xml"/>
				<item id="b" href="Text/chapter1.xhtml" media-type="application/xhtml+xml"/>
				<item id="cover" href="Text/cover.xhtml" media-type="application/xhtml+xml"/>
				<item id="nav" href="Nav/book.xhtml" properties="nav" media-type="application/xhtml+xml"/>
			</manifest>
			<spine><itemref idref="cover"/><itemref idref="a"/><itemref idref="b"/><itemref idref="a"/></spine>
			""".trimIndent(),
			mapOf(
				"Text/chapter 2.xhtml" to "<html><head><title>fallback</title></head><body><p id='rights'>Story</p></body></html>",
				"Text/chapter1.xhtml" to "<html><body><h1>Second</h1></body></html>",
				"Text/cover.xhtml" to "<html/>",
				"Nav/book.xhtml" to """
					<html xmlns:epub="http://www.idpf.org/2007/ops"><body>
						<nav epub:type="toc"><a href="../Text/chapter%202.xhtml#start">First</a></nav>
						<nav epub:type="landmarks">
							<a epub:type="cover" href="../Text/cover.xhtml">Cover</a>
							<a epub:type="copyright-page" href="../Text/chapter%202.xhtml#rights">Rights</a>
						</nav>
					</body></html>
				""".trimIndent(),
			),
		)
		assertEquals("Read & Test", book.title)
		assertEquals(listOf("OPS/Text/chapter 2.xhtml", "OPS/Text/chapter1.xhtml"), book.chapters.map { it.path })
		assertEquals(listOf("First", "Second"), book.chapters.map { it.title })
	}

	@Test fun readsEpubTwoNcxTitles() {
		val book = parse(
			"""
			<manifest>
				<item id="page" href="story.xhtml" media-type="application/xhtml+xml"/>
				<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
			</manifest>
			<spine toc="ncx"><itemref idref="page"/></spine>
			""".trimIndent(),
			mapOf(
				"story.xhtml" to "<html/>",
				"toc.ncx" to """<ncx><navMap><navPoint><navLabel><text>Named chapter</text></navLabel>
					<content src="story.xhtml#part"/></navPoint></navMap></ncx>""",
			),
		)
		assertEquals("Named chapter", book.chapters.single().title)
	}

	@Test fun resolvesAnEpubThreeCoverRelativeToTheManifest() {
		val book = parse(
			"""<manifest>
				<item id="chapter" href="Text/story.xhtml" media-type="application/xhtml+xml"/>
				<item id="image" href="Images/Front%20Cover.png" properties="cover-image" media-type="image/png"/>
			</manifest><spine><itemref idref="chapter"/></spine>""",
			mapOf("Text/story.xhtml" to "<html/>", "Images/Front Cover.png" to "image fixture"),
		)
		assertEquals("OPS/Images/Front Cover.png", book.coverPath)
	}

	@Test fun findsAnEpubTwoCoverThroughTheGuideDocument() {
		val book = parse(
			"""<manifest>
				<item id="chapter" href="Text/story.xhtml" media-type="application/xhtml+xml"/>
				<item id="cover" href="Text/cover.xhtml" media-type="application/xhtml+xml"/>
				<item id="image" href="Images/cover.jpg" media-type="image/jpeg"/>
			</manifest><spine><itemref idref="cover"/><itemref idref="chapter"/></spine>
			<guide><reference type="cover" href="Text/cover.xhtml"/></guide>""",
			mapOf(
				"Text/story.xhtml" to "<html/>",
				"Text/cover.xhtml" to """<html xmlns:xlink="http://www.w3.org/1999/xlink">
					<svg><image xlink:href="../Images/cover.jpg"/></svg></html>""",
				"Images/cover.jpg" to "image fixture",
			),
		)
		assertEquals("OPS/Images/cover.jpg", book.coverPath)
		assertEquals(listOf("OPS/Text/story.xhtml"), book.chapters.map { it.path })
	}

	@Test fun rejectsExternalAndTraversalPaths() {
		assertNull(EpubParser.resolve("OPS/package.opf", "../../elsewhere.xhtml"))
		assertNull(EpubParser.resolve("OPS/package.opf", "https://example.org/story.xhtml"))
		assertEquals("OPS/a b.xhtml", EpubParser.resolve("OPS/Text/book.xhtml", "../a%20b.xhtml#start"))
	}

	@Test fun readsCalibreSeriesWithFractionalVolume() {
		val book = parseSeries(
			"""<meta name="calibre:series" content="  The   Complete Series  "/>
				<meta name="calibre:series_index" content="2.5"/>""",
		)
		assertEquals(EpubSeries("The Complete Series", 2.5), book.series)
	}

	@Test fun prefersEpubThreeSeriesAndIgnoresAnUnrelatedCollection() {
		val book = parseSeries(
			"""<meta id="collection" property="belongs-to-collection">An anthology</meta>
				<meta refines="#collection" property="collection-type">set</meta>
				<meta id="series" property="belongs-to-collection">A series</meta>
				<meta refines="#series" property="collection-type">series</meta>
				<meta refines="#series" property="group-position">3</meta>
				<meta name="calibre:series" content="Legacy"/>""",
		)
		assertEquals(EpubSeries("A series", 3.0), book.series)
	}

	@Test fun acceptsADeclaredSeriesWithoutAValidVolume() {
		assertEquals(EpubSeries("Undated", null), parseSeries(
			"""<meta name="calibre:series" content="Undated"/><meta name="calibre:series_index" content="NaN"/>""",
		).series)
		assertNull(parseSeries("""<meta id="s" property="belongs-to-collection">A collection</meta>""").series)
	}

	private fun parseSeries(metadata: String) = parse(
		"""<manifest><item id="chapter" href="story.xhtml" media-type="application/xhtml+xml"/></manifest>
			<spine><itemref idref="chapter"/></spine>""",
		mapOf("story.xhtml" to "<html/>"),
		metadata,
	)

	private fun parse(packageBody: String, entries: Map<String, String>, metadata: String = ""): EpubBook {
		val file = folder.newFile()
		ZipOutputStream(file.outputStream()).use { zip ->
			fun write(path: String, content: String) {
				zip.putNextEntry(ZipEntry(path))
				zip.write(content.toByteArray())
				zip.closeEntry()
			}
			write("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OPS/package.opf"/></rootfiles></container>""")
			write("OPS/package.opf", """<package xmlns:dc="http://purl.org/dc/elements/1.1/">
				<metadata><dc:title>Read &amp; Test</dc:title>$metadata</metadata>$packageBody</package>""")
			entries.forEach { (path, value) -> write("OPS/$path", value) }
		}
		return ZipFile(file).use(EpubParser::parse)
	}
}
