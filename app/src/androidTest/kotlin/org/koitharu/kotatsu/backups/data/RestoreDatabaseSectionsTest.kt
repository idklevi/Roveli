package org.koitharu.kotatsu.backups.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.backups.data.model.CategoryBackup
import org.koitharu.kotatsu.backups.data.model.HistoryBackup
import org.koitharu.kotatsu.backups.data.model.MangaBackup
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.filter.data.SavedFiltersRepository
import org.koitharu.kotatsu.reader.data.TapGridSettings
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class RestoreDatabaseSectionsTest {
	@get:Rule var hiltRule = HiltAndroidRule(this)
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var tapGrid: TapGridSettings
	@Inject lateinit var sources: MangaSourcesRepository
	@Inject lateinit var filters: SavedFiltersRepository

	@Before fun setUp() = hiltRule.inject()

	@Test fun malformedSelectedMetadataFailsPreflightWithoutDatabaseWrites() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val repository = BackupRepository(database, settings, tapGrid, sources, filters)
			val archive = ByteArrayOutputStream().also { output ->
				ZipOutputStream(output).use { zip ->
					zip.putNextEntry(ZipEntry(BackupSection.HISTORY.entryName))
					zip.write("[{malformed".toByteArray())
					zip.closeEntry()
				}
			}.toByteArray()
			try {
				ZipInputStream(ByteArrayInputStream(archive)).use { repository.validateRestoreSections(it, setOf(BackupSection.HISTORY)) }
				throw AssertionError("Malformed metadata passed preflight")
			} catch (_: kotlinx.serialization.SerializationException) { }
			assertEquals(0, count(database, "SELECT COUNT(*) FROM history"))
		} finally { database.close() }
	}

	@Test fun earlyFailureRollsBackMultipleSelectedSectionsAndMarker() = runTest {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val database = Room.inMemoryDatabaseBuilder(context, MangaDatabase::class.java).build()
		try {
			val repository = BackupRepository(database, settings, tapGrid, sources, filters)
			val manga = MangaBackup(id = 200, title = "Fixture", url = "fixture", publicUrl = "fixture", coverUrl = "cover", source = "LOCAL")
			val history = HistoryBackup(mangaId = 200, createdAt = 1, updatedAt = 2, chapterId = 3, page = 4, scroll = 0f, manga = manga)
			val category = CategoryBackup(categoryId = 300, createdAt = 1, sortKey = 0, title = "Fixture category")
			val archive = ByteArrayOutputStream().also { output ->
				ZipOutputStream(output).use { zip ->
					zip.putNextEntry(ZipEntry(BackupSection.HISTORY.entryName))
					zip.write(Json.encodeToString(listOf(history)).toByteArray())
					zip.closeEntry()
					zip.putNextEntry(ZipEntry(BackupSection.CATEGORIES.entryName))
					zip.write(Json.encodeToString(listOf(category)).toByteArray())
					zip.closeEntry()
				}
			}.toByteArray()
			val selected = setOf(BackupSection.HISTORY, BackupSection.CATEGORIES)
			try {
				ZipInputStream(ByteArrayInputStream(archive)).use { repository.restoreDatabaseSections(it, selected, "failed-operation") { error("Injected failure") } }
				throw AssertionError("Restore failure was swallowed")
			} catch (_: IllegalStateException) { }
			assertEquals(0, count(database, "SELECT COUNT(*) FROM history WHERE manga_id = 200"))
			assertEquals(0, count(database, "SELECT COUNT(*) FROM favourite_categories WHERE category_id = 300"))
			assertNull(database.getRestoreCommitDao().find("failed-operation"))
			ZipInputStream(ByteArrayInputStream(archive)).use { repository.restoreDatabaseSections(it, selected, "successful-operation") }
			assertEquals(1, count(database, "SELECT COUNT(*) FROM history WHERE manga_id = 200"))
			assertEquals(1, count(database, "SELECT COUNT(*) FROM favourite_categories WHERE category_id = 300"))
			assertNotNull(database.getRestoreCommitDao().find("successful-operation"))
		} finally { database.close() }
	}

	private fun count(database: MangaDatabase, sql: String): Int = database.openHelper.readableDatabase.query(sql).use { cursor ->
		cursor.moveToFirst()
		cursor.getInt(0)
	}
}
