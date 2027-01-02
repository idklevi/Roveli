package org.koitharu.kotatsu.novels

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NovelStoreRetentionTest {
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

	@Test fun removingArchiveKeepsCoverAndReadingStateAndExactReimportKeepsIdentity() {
		val store = NovelStore(context)
		val temporary = File(store.storageDirectory(), "incoming-${System.nanoTime()}.tmp").apply { writeBytes(byteArrayOf(4, 5, 6, 7)) }
		assertEquals(temporary.length(), store.temporaryBytes())
		temporary.delete()
		val incoming = File(context.cacheDir, "retention-${System.nanoTime()}.epub")
		writeEpub(incoming)
		val item = store.import(Uri.fromFile(incoming))
		val cover = File(store.storageDirectory(), "${item.id}.cover").apply { writeBytes(byteArrayOf(1, 2, 3)) }
		val prefs = store.settings()
		prefs.edit().putInt("${item.id}.chapter", 2).putFloat("${item.id}.0.position", .7f)
			.putBoolean("${item.id}.0.bookmark", true).putLong("${item.id}.readingMillis", 42_000L).commit()
		val archiveBytes = store.file(item.id).length()
		val totalBeforeRemoval = store.storedBookBytes()
		assertTrue(store.delete(item.id))
		assertFalse(store.file(item.id).exists())
		assertTrue(cover.isFile)
		assertEquals(totalBeforeRemoval - archiveBytes, store.storedBookBytes())
		assertEquals(2, prefs.getInt("${item.id}.chapter", -1))
		assertEquals(.7f, prefs.getFloat("${item.id}.0.position", 0f))
		assertTrue(prefs.getBoolean("${item.id}.0.bookmark", false))
		assertEquals(42_000L, prefs.getLong("${item.id}.readingMillis", 0L))
		val restored = store.import(Uri.fromFile(incoming))
		assertEquals(item.id, restored.id)
		assertTrue(store.file(item.id).isFile)
		assertTrue(cover.isFile)
		incoming.delete()
		store.file(item.id).delete()
		cover.delete()
	}

	@Test fun aSavedIndexMatchesReadingTheBookAgainAndGoesWithTheBook() {
		val incoming = File(context.cacheDir, "index-${System.nanoTime()}.epub")
		writeEpub(incoming)
		val first = NovelStore(context)
		val item = first.import(Uri.fromFile(incoming))
		assertEquals(item.book, first.index.book(item.id))
		assertEquals(item.book, NovelStore(context).open(item.id).book)
		// Android may clear the cache at any time.
		File(context.cacheDir, "novel-index").deleteRecursively()
		val fresh = NovelStore(context).open(item.id)
		assertEquals(item.book, fresh.book)
		assertEquals(listOf(2L), first.readableWordCounts(item))
		assertEquals(listOf(2L), NovelStore(context).readableWordCounts(fresh))
		assertTrue(first.delete(item.id))
		assertEquals(null, first.index.book(item.id))
		first.clearReadingState(item.id)
		incoming.delete()
	}

	private fun writeEpub(file: File) {
		ZipOutputStream(file.outputStream()).use { zip ->
			fun entry(path: String, content: String) {
				zip.putNextEntry(ZipEntry(path)); zip.write(content.toByteArray()); zip.closeEntry()
			}
			entry("mimetype", "application/epub+zip")
			entry("META-INF/container.xml", "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"book.opf\"/></rootfiles></container>")
			entry("book.opf", "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>Retention test</dc:title></metadata><manifest><item id=\"chapter\" href=\"chapter.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"chapter\"/></spine></package>")
			entry("chapter.xhtml", "<html><body><p>Retention test.</p></body></html>")
		}
	}
}
