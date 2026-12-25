package org.koitharu.kotatsu.settings.backup

import android.content.res.AssetManager
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.SampleData
import org.koitharu.kotatsu.backups.data.BackupRepository
import org.koitharu.kotatsu.backups.domain.AppBackupAgent
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toMangaTags
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.LibraryCoverCorners
import org.koitharu.kotatsu.core.prefs.LibraryCoverScale
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.history.data.HistoryRepository
import java.io.File
import java.util.zip.ZipInputStream
import javax.inject.Inject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class AppBackupAgentTest {

	@get:Rule
	var hiltRule = HiltAndroidRule(this)

	@Inject
	lateinit var historyRepository: HistoryRepository

	@Inject
	lateinit var favouritesRepository: FavouritesRepository

	@Inject
	lateinit var backupRepository: BackupRepository

	@Inject
	lateinit var database: MangaDatabase

	@Inject
	lateinit var settings: AppSettings

	@Before
	fun setUp() {
		hiltRule.inject()
		database.clearAllTables()
	}

	@Test
	fun backupAndRestore() = runTest {
		val category = favouritesRepository.createCategory(
			title = SampleData.favouriteCategory.title,
			sortOrder = SampleData.favouriteCategory.order,
			isTrackerEnabled = SampleData.favouriteCategory.isTrackingEnabled,
			isVisibleOnShelf = SampleData.favouriteCategory.isVisibleInLibrary,
		)
		favouritesRepository.addToCategory(categoryId = category.id, mangas = listOf(SampleData.manga))
		historyRepository.addOrUpdate(
			manga = SampleData.mangaDetails,
			chapterId = SampleData.mangaDetails.chapters!![2].id,
			page = 3,
			scroll = 40,
			percent = 0.2f,
			force = false,
		)
		val history = checkNotNull(historyRepository.getOne(SampleData.manga))

		val agent = AppBackupAgent()
		val backup = agent.createBackupFile(
			context = InstrumentationRegistry.getInstrumentation().targetContext,
			repository = backupRepository,
		)

		database.clearAllTables()
		assertTrue(favouritesRepository.getAllManga().isEmpty())
		assertNull(historyRepository.getLastOrNull())

		backup.inputStream().use {
			agent.restoreBackupFile(InstrumentationRegistry.getInstrumentation().targetContext, it.fd, backup.length(), backupRepository)
		}

		assertEquals(category, favouritesRepository.getCategory(category.id))
		assertEquals(history, historyRepository.getOne(SampleData.manga))
		assertEquals(listOf(SampleData.manga.id), favouritesRepository.getManga(category.id).map { it.id })

		val allTags = database.getTagsDao().findTags(SampleData.tag.source.name).toMangaTags()
		assertTrue(SampleData.tag in allTags)
	}

	@Test
	fun restoreOldBackup() {
		val agent = AppBackupAgent()
		val backup = File.createTempFile("backup_", ".tmp")
		InstrumentationRegistry.getInstrumentation().context.assets
			.open("kotatsu_test.bak", AssetManager.ACCESS_STREAMING)
			.use { input ->
				backup.outputStream().use { output ->
					input.copyTo(output)
				}
			}
		backup.inputStream().use {
			agent.restoreBackupFile(InstrumentationRegistry.getInstrumentation().targetContext, it.fd, backup.length(), backupRepository)
		}
		runTest {
			assertEquals(6, historyRepository.observeAll().first().size)
			assertEquals(2, favouritesRepository.observeCategories().first().size)
			assertEquals(15, favouritesRepository.getAllManga().size)
		}
	}

	@Test
	fun backupAndRestoreLibraryAppearancePreferences() = runTest {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val preferences = PreferenceManager.getDefaultSharedPreferences(context)
		val originalSettings = settings.getAllValues()
		try {
			preferences.edit()
				.putString(AppSettings.KEY_LIBRARY_COVER_SCALE, LibraryCoverScale.FIT.name)
				.putString(AppSettings.KEY_LIBRARY_COVER_CORNERS, LibraryCoverCorners.ROUND.name)
				.putBoolean(AppSettings.KEY_LIBRARY_GRID_TITLES, false)
				.apply()

			val agent = AppBackupAgent()
			val backup = agent.createBackupFile(context, backupRepository)
			preferences.edit()
				.putString(AppSettings.KEY_LIBRARY_COVER_SCALE, LibraryCoverScale.FILL.name)
				.putString(AppSettings.KEY_LIBRARY_COVER_CORNERS, LibraryCoverCorners.SQUARE.name)
				.putBoolean(AppSettings.KEY_LIBRARY_GRID_TITLES, true)
				.apply()
			ZipInputStream(backup.inputStream()).use {
				backupRepository.restoreBackup(it, setOf(BackupSection.SETTINGS), null)
			}

			assertEquals(LibraryCoverScale.FIT, settings.libraryCoverScale)
			assertEquals(LibraryCoverCorners.ROUND, settings.libraryCoverCorners)
			assertFalse(settings.showLibraryGridTitles)
		} finally {
			settings.upsertAll(originalSettings)
		}
	}
}
