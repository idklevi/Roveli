package org.koitharu.kotatsu.novels

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.list.domain.ListSortOrder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class NovelFavouriteIsolationTest {

	@get:Rule var hiltRule = HiltAndroidRule(this)

	@Inject lateinit var novels: NovelLibraryRepository
	@Inject lateinit var favourites: FavouritesRepository
	@Inject lateinit var database: MangaDatabase

	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

	@Before fun setUp() {
		hiltRule.inject()
		database.clearAllTables()
	}

	@Test fun importReadingAndReindexingNeverFavouriteButManualChoicePersists() = runBlocking {
		val fixture = File(context.cacheDir, "favourite-isolation-${System.nanoTime()}.epub")
		var importedId: String? = null
		try {
			val title = "Favourite Isolation ${System.nanoTime()}"
			writeFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			var book = novels.localBooks().single { it.manga.title == title }.manga
			assertFalse(favourites.isFavorite(book.id))

			val local = novels.store.list().single { it.book.title == title }
			importedId = local.id
			novels.store.saveChapterPosition(local.id, 0, .42f)
			novels.recordHistory(local, 0, .42f)
			val expectedProgress = novels.progressModel(local).fraction(0, .42f)
			assertEquals(expectedProgress, novels.history(local)?.percent ?: 0f, .001f)
			assertFalse(favourites.isFavorite(book.id))

			val category = favourites.observeCategories().first().firstOrNull()
				?: favourites.createCategory("Explicit test choice", ListSortOrder.NEWEST, false, true)
			favourites.addToCategory(category.id, listOf(book))
			assertTrue(favourites.isFavorite(book.id))
			favourites.removeFromFavourites(listOf(book.id))
			assertFalse(favourites.isFavorite(book.id))

			novels.migrate()
			book = novels.localBooks().single().manga
			assertFalse(favourites.isFavorite(book.id))
			assertEquals(1, novels.localBooks().size)
			assertEquals(expectedProgress, novels.history(local)?.percent ?: 0f, .001f)
			assertEquals(.42f, novels.store.lastPosition(local.id, 0), .001f)
		} finally {
			importedId?.let(novels.store::delete)
			fixture.delete()
		}
	}

	private fun writeFixture(file: File, title: String) {
		ZipOutputStream(file.outputStream()).use { zip ->
			fun entry(path: String, content: String) {
				zip.putNextEntry(ZipEntry(path))
				zip.write(content.toByteArray())
				zip.closeEntry()
			}
			entry("mimetype", "application/epub+zip")
			entry("META-INF/container.xml", """<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/book.opf"/></rootfiles></container>""")
			entry("OEBPS/book.opf", """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">test</dc:identifier><dc:title>$title</dc:title></metadata><manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/><item id="two" href="two.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="one"/><itemref idref="two"/></spine></package>""")
			entry("OEBPS/one.xhtml", "<html><body><h1>Opening</h1><p>Readable text.</p></body></html>")
			entry("OEBPS/two.xhtml", "<html><body><h1>Ending</h1><p>More text.</p></body></html>")
		}
	}
}
