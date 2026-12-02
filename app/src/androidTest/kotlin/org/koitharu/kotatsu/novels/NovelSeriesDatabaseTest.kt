package org.koitharu.kotatsu.novels

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NovelSeriesDatabaseTest {
	@Test fun assignmentsAndVolumeOrderRoundTripAndRestoresAreIdempotent() {
		val context = ApplicationProvider.getApplicationContext<Context>()
		val first = book('a', 1.0)
		val second = book('b', 2.0)
		val database = NovelSeriesDatabase(context)
		database.use {
			val books = listOf(first, second)
			val auto = it.synchronize(books).single { group -> group.name == "Instrumentation fixture" }
			it.cover(auto.id, second.id)
			it.reorder(auto.id, listOf(second.id, first.id))
			it.createAndAssign("  instrumentation   Fixture  ", second.id, 2.5)
			assertEquals(1, it.synchronize(books).count { group -> group.name.equals(auto.name, ignoreCase = true) })
			assertEquals(listOf(2.5, 1.0), it.synchronize(books).single { group -> group.id == auto.id }.books.map { row -> row.number })
			val snapshot = it.backup().filter { row -> row.name == auto.name }
			it.delete(auto.id)
			it.writableDatabase.delete("membership", "book IN (?, ?)", arrayOf(first.id, second.id))
			it.restore(snapshot)
			it.restore(snapshot)
			val restored = it.synchronize(books).single { group -> group.name == auto.name }
			assertEquals(second.id, restored.cover)
			assertEquals(listOf(second.id, first.id), restored.books.map { row -> row.book.id })
			it.createAndAssign("Manual instrumentation fixture", first.id, 4.5)
			val manual = it.synchronize(books).single { group -> group.name == "Manual instrumentation fixture" }
			assertEquals(4.5, manual.books.single().number)
			it.assign(first.id, null, null)
			assertNull(it.synchronize(books).firstOrNull { group -> group.books.any { row -> row.book == first } })
			it.delete(manual.id)
			it.delete(restored.id)
			it.writableDatabase.delete("membership", "book IN (?, ?)", arrayOf(first.id, second.id))
		}
	}

	@Test fun metadataAndCustomSeriesSurviveMissingLocalBook() {
		val context = ApplicationProvider.getApplicationContext<Context>()
		val id = java.security.MessageDigest.getInstance("SHA-256").digest("historical-series".toByteArray())
			.joinToString("") { "%02x".format(it) }
		val metadataBook = EpubBook("Historical title", "Historical author", listOf(EpubChapter("c.xhtml", "Chapter")),
			description = "Historical description", language = "en", publisher = "Publisher", publicationDate = "2026-11-20", isbn = "9781234567890")
		val database = NovelSeriesDatabase(context)
		val customSeries = database.create("Custom historical series")
		try {
			database.record(id, metadataBook)
			database.assign(id, customSeries, 7.0)
			assertTrue(database.synchronize(emptyList()).any { it.id == customSeries && it.books.isEmpty() })
			val record = database.metadata(id)
			assertEquals("Historical title", record?.title)
			assertEquals("Historical author", record?.author)
			assertEquals("Historical description", record?.description)
			assertEquals("Custom historical series", record?.series)
			assertEquals(7.0, record?.volume ?: -1.0, 0.0)
			assertEquals("EPUB", record?.originalFormat)
		} finally {
			database.deleteRecord(id)
			database.delete(customSeries)
			database.close()
		}
	}

	@Test fun versionOneDatabaseMigratesWithoutLosingSeriesMembership() {
		val context = ApplicationProvider.getApplicationContext<Context>()
		val name = "novel-series-v1-${System.nanoTime()}.db"
		val id = "a".repeat(64)
		context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
			db.execSQL("CREATE TABLE series (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, name_key TEXT NOT NULL UNIQUE, cover TEXT)")
			db.execSQL("CREATE TABLE membership (book TEXT PRIMARY KEY NOT NULL, series INTEGER REFERENCES series(id), volume REAL, position INTEGER)")
			db.execSQL("INSERT INTO series(id,name,name_key,cover) VALUES (1,'Legacy series','legacy series',NULL)")
			db.execSQL("INSERT INTO membership(book,series,volume,position) VALUES ('$id',1,3.0,0)")
			db.version = 1
		}
		NovelSeriesDatabase(context, name).use { db ->
			db.record(id, EpubBook("Legacy book", null, listOf(EpubChapter("chapter.xhtml", "Chapter"))))
			assertEquals("Legacy series", db.metadata(id)?.series)
			assertEquals(3.0, db.metadata(id)?.volume ?: -1.0, 0.0)
		}
		context.deleteDatabase(name)
	}

	private fun book(letter: Char, volume: Double) = NovelStore.LocalBook(
		letter.toString().repeat(64),
		EpubBook("Book $volume", null, listOf(EpubChapter("chapter.xhtml", "Chapter")),
			series = EpubSeries("Instrumentation fixture", volume)),
	)
}
