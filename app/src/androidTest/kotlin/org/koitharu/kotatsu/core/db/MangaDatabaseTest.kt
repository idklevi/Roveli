package org.koitharu.kotatsu.core.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.koitharu.kotatsu.core.db.migrations.Migration28To29
import org.koitharu.kotatsu.core.db.migrations.Migration29To30
import org.koitharu.kotatsu.core.db.migrations.Migration30To31
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MangaDatabaseTest {

	@get:Rule
	val helper: MigrationTestHelper = MigrationTestHelper(
		InstrumentationRegistry.getInstrumentation(),
		MangaDatabase::class.java,
	)

	private val migrations = getDatabaseMigrations(InstrumentationRegistry.getInstrumentation().targetContext)

	@Test
	fun versions() {
		assertEquals(1, migrations.first().startVersion)
		repeat(migrations.size) { i ->
			assertEquals(i + 1, migrations[i].startVersion)
			assertEquals(i + 2, migrations[i].endVersion)
		}
		assertEquals(DATABASE_VERSION, migrations.last().endVersion)
	}

	/** Starts at version 28: Room schemas for older versions were never exported, so they cannot be recreated here. */
	@Test
	fun migrateFromOldestExportedSchema() {
		helper.createDatabase(TEST_DB, OLDEST_SCHEMA).close()
		for (migration in migrations.filter { it.startVersion >= OLDEST_SCHEMA }) {
			helper.runMigrationsAndValidate(
				TEST_DB,
				migration.endVersion,
				true,
				migration,
			).close()
		}
	}

	@Test
	fun migrate30To31AddsAchievementsWithoutChangingLibraryRows() {
		helper.createDatabase(TEST_DB, 30).use { db ->
			db.execSQL("INSERT INTO manga (manga_id, title, url, public_url, rating, nsfw, cover_url, source) VALUES (71, 'Preserved title', 'url', 'public', 0, 0, 'cover', 'source')")
			db.execSQL("INSERT INTO history (manga_id, created_at, updated_at, percent, chapter_id, page, scroll, chapters, deleted_at) VALUES (71, 1, 2, 0.25, 1, 1, 0, 1, 0)")
		}
		helper.runMigrationsAndValidate(TEST_DB, 31, true, Migration30To31()).use { db ->
			db.query("SELECT title FROM manga WHERE manga_id = 71").use { cursor ->
				check(cursor.moveToFirst())
				assertEquals("Preserved title", cursor.getString(0))
			}
			db.query("SELECT percent FROM history WHERE manga_id = 71").use { cursor ->
				check(cursor.moveToFirst())
				assertEquals(0.25, cursor.getDouble(0), .00001)
			}
			db.execSQL("INSERT INTO reading_achievements (event_id, achievement_type, title_id, title_snapshot, content_type, period_key, progress_percent, created_at, expires_at, delivery_state, delivered_at) VALUES ('stable', 'PROGRESS', 71, 'Preserved title', 'EPUB', NULL, 50, 10, 20, 'PENDING', NULL)")
			db.query("SELECT count(*) FROM reading_achievements WHERE event_id = 'stable'").use { cursor ->
				check(cursor.moveToFirst())
				assertEquals(1, cursor.getInt(0))
			}
		}
	}

	@Test
	fun migrate29To30PreservesExistingManga() {
		helper.createDatabase(TEST_DB, 29).use { db ->
			db.execSQL("INSERT INTO manga (manga_id, title, url, public_url, rating, nsfw, cover_url, source) VALUES (17, 'Kept title', 'url', 'public', 0, 0, 'cover', 'source')")
		}
		helper.runMigrationsAndValidate(TEST_DB, 30, true, Migration29To30()).use { db ->
			db.query("SELECT title FROM manga WHERE manga_id = 17").use { cursor ->
				check(cursor.moveToFirst())
				assertEquals("Kept title", cursor.getString(0))
			}
			db.execSQL("INSERT INTO restore_commits (operationId, committedAt) VALUES ('operation', 1)")
		}
	}

	@Test
	fun migrate28To29PreservesExistingOverrides() {
		helper.createDatabase(TEST_DB, 28).use { db ->
			db.execSQL(
				"""INSERT INTO manga (
					manga_id, title, url, public_url, rating, nsfw, cover_url, source
				) VALUES (1, 'Original title', 'url', 'public', 0, 0, 'cover.jpg', 'source')""",
			)
			db.execSQL(
				"""INSERT INTO preferences (
					manga_id, mode, cf_brightness, cf_contrast, cf_invert, cf_grayscale, cf_book,
					title_override, cover_override, content_rating_override
				) VALUES (1, -1, 0, 0, 0, 0, 0, 'Custom title', 'cover.jpg', NULL)""",
			)
		}
		helper.runMigrationsAndValidate(TEST_DB, 29, true, Migration28To29()).use { db ->
			db.query("SELECT title_override, cover_override, author_override, description_override FROM preferences WHERE manga_id = 1").use { cursor ->
				check(cursor.moveToFirst())
				assertEquals("Custom title", cursor.getString(0))
				assertEquals("cover.jpg", cursor.getString(1))
				assertEquals(null, cursor.getString(2))
				assertEquals(null, cursor.getString(3))
			}
		}
	}

	@Test
	fun prePopulate() {
		val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
		helper.createDatabase(TEST_DB, DATABASE_VERSION).use {
			DatabasePrePopulateCallback(resources).onCreate(it)
		}
	}

	private companion object {

		const val TEST_DB = "test-db"
		const val OLDEST_SCHEMA = 28
	}
}
