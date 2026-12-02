package org.koitharu.kotatsu.novels

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class LnReaderBackupTest {

	@get:Rule val folder = TemporaryFolder()

	@Test fun convertsLocalChaptersAndKeepsProgressUnitsAndResourceLinks() {
		val book = requireNotNull(LnReaderBackup.localBook(JSONObject("""
			{"id":9,"pluginId":"local","name":"Test & Novel","chapters":[
				{"id":27,"name":"Second","position":2},
				{"id":44,"name":"First","position":1,"progress":42,"bookmark":true,
				"readTime":"2026-11-23 10:45:00","timeSpent":32500}
			]}
		""".trimIndent())))
		assertEquals(listOf(44L, 27L), book.chapters.map { it.id })
		assertEquals(0.42f, book.chapters.first().progress)
		assertEquals(32500L, book.chapters.first().timeSpent)
		assertTrue(book.chapters.first().bookmark)
		val sources = folder.newFile("novel-files.zip")
		ZipOutputStream(sources.outputStream()).use { zip ->
			mapOf(
				"local/9/44/index.html" to """<p>Beginning <img src="file:///data/app/Novels/local/9/a.png"></p>""",
				"local/9/27/index.html" to "<p>Ending</p>",
				"local/9/a.png" to "test image bytes",
			).forEach { (path, content) ->
				zip.putNextEntry(ZipEntry(path))
				zip.write(content.toByteArray())
				zip.closeEntry()
			}
		}
		val exported = folder.newFile("result.epub")
		ZipFile(sources).use { LnReaderBackup.writeEpub(it, book, exported) }
		ZipFile(exported).use { epub ->
			val result = EpubParser.parse(epub)
			assertEquals(book.title, result.title)
			assertEquals(listOf("First", "Second"), result.chapters.map { it.title })
			assertNotNull(epub.getEntry("OEBPS/a.png"))
			val html = epub.getInputStream(epub.getEntry(result.chapters.first().path)).bufferedReader().use { it.readText() }
			assertTrue(html.contains("src=\"a.png\""))
		}
	}

	@Test fun declinesRemoteRecords() {
		assertNull(LnReaderBackup.localBook(JSONObject("""{"id":10,"pluginId":"remote"}""")))
	}
}
