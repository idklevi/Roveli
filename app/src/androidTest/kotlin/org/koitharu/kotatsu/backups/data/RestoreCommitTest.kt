package org.koitharu.kotatsu.backups.data

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.RestoreCommitEntity

@RunWith(AndroidJUnit4::class)
class RestoreCommitTest {
	@Test
	fun markerAndRecordsCommitOrRollBackTogether() = runBlocking {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		context.deleteDatabase("restore-commit-test")
		val database = Room.databaseBuilder(context, MangaDatabase::class.java, "restore-commit-test").build()
		try {
			try {
				database.withTransaction {
					database.openHelper.writableDatabase.execSQL("INSERT INTO manga (manga_id, title, url, public_url, rating, nsfw, cover_url, source) VALUES (101, 'Rolled back', 'url', 'public', 0, 0, 'cover', 'source')")
					database.getRestoreCommitDao().insert(RestoreCommitEntity("failed", 1))
					error("Injected restore failure")
				}
			} catch (_: IllegalStateException) {
				// The transaction must roll back both writes.
			}
			assertNull(database.getRestoreCommitDao().find("failed"))
			database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM manga WHERE manga_id = 101").use { cursor ->
				cursor.moveToFirst()
				assertEquals(0, cursor.getInt(0))
			}
			database.withTransaction {
				database.openHelper.writableDatabase.execSQL("INSERT INTO manga (manga_id, title, url, public_url, rating, nsfw, cover_url, source) VALUES (102, 'Committed', 'url', 'public', 0, 0, 'cover', 'source')")
				database.getRestoreCommitDao().insert(RestoreCommitEntity("complete", 2))
			}
			assertNotNull(database.getRestoreCommitDao().find("complete"))
			database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM manga WHERE manga_id = 102").use { cursor ->
				cursor.moveToFirst()
				assertEquals(1, cursor.getInt(0))
			}
			database.close()
			val reopened = Room.databaseBuilder(context, MangaDatabase::class.java, "restore-commit-test").build()
			try {
				assertNotNull(reopened.getRestoreCommitDao().find("complete"))
				assertNull(reopened.getRestoreCommitDao().find("failed"))
			} finally {
				reopened.close()
			}
		} finally {
			database.close()
			context.deleteDatabase("restore-commit-test")
		}
	}
}
