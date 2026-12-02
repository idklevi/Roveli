package org.koitharu.kotatsu.backups.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.backups.data.model.HiddenImageBackup
import org.koitharu.kotatsu.novels.NovelSeriesDatabase
import org.koitharu.kotatsu.reader.data.erase.HiddenImagesDatabase
import java.io.File

@RunWith(AndroidJUnit4::class)
class RestoreDatabaseAdaptersTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun novelSeriesReopensAndRollsBackWithoutChangingUnrelatedSeries() {
        val dbName = "restore-novel-adapter-test.db"
        val root = File(context.cacheDir, "restore-novel-adapter-test").also { it.deleteRecursively() }
        context.deleteDatabase(dbName)
        val bookA = "a".repeat(64)
        val bookB = "b".repeat(64)
        var db = NovelSeriesDatabase(context, dbName)
        try {
            val unrelated = db.create("Unrelated")
            val records = listOf(
                NovelSeriesDatabase.BackupRecord(name = "First", cover = bookA),
                NovelSeriesDatabase.BackupRecord(name = "Second", cover = bookB),
                NovelSeriesDatabase.BackupRecord(book = bookA, title = "Book A", author = "Author A", description = "Description"),
                NovelSeriesDatabase.BackupRecord(book = bookB, title = "Book B", author = "Author B"),
                NovelSeriesDatabase.BackupRecord(name = "First", book = bookA, volume = 2.0, position = 1),
                NovelSeriesDatabase.BackupRecord(name = "Second", book = bookB, volume = 1.0, position = 0),
            )
            val stage = RestoreNovelSeriesStage(db, root, "novel-operation")
            stage.prepare(records)
            stage.apply()
            stage.apply()
            stage.verifyApplied()
            assertEquals(1, db.backup().count { it.name == "First" && it.book == bookA && it.position == 1 })
            db.close()
            db = NovelSeriesDatabase(context, dbName)
            val reopened = RestoreNovelSeriesStage(db, root, "novel-operation")
            reopened.rollback()
            reopened.rollback()
            assertFalse(db.backup().any { it.book == bookA || it.book == bookB })
            assertTrue(db.backup().any { it.name == "Unrelated" })
            assertEquals(unrelated, db.create("Unrelated"))
            reopened.cleanup()
        } finally {
            db.close()
            context.deleteDatabase(dbName)
            root.deleteRecursively()
        }
    }

    @Test fun novelIdentifierConflictLeavesExistingRows() {
        val dbName = "restore-novel-conflict-test.db"
        val root = File(context.cacheDir, "restore-novel-conflict-test").also { it.deleteRecursively() }
        context.deleteDatabase(dbName)
        val db = NovelSeriesDatabase(context, dbName)
        try {
            db.create("Existing")
            val stage = RestoreNovelSeriesStage(db, root, "novel-conflict")
            stage.prepare(listOf(NovelSeriesDatabase.BackupRecord(name = "Incoming")))
            db.create("Intervening")
            try { stage.apply(); throw AssertionError("Identifier conflict was accepted") } catch (_: IllegalStateException) { }
            assertFalse(db.backup().any { it.name == "Incoming" })
            assertTrue(db.backup().any { it.name == "Existing" })
            assertTrue(db.backup().any { it.name == "Intervening" })
        } finally {
            db.close()
            context.deleteDatabase(dbName)
            root.deleteRecursively()
        }
    }

    @Test fun hiddenImagesReopenAndRollback() = runBlocking {
        val dbName = "restore-hidden-adapter-test.db"
        val root = File(context.cacheDir, "restore-hidden-adapter-test").also { it.deleteRecursively() }
        context.deleteDatabase(dbName)
        fun open() = Room.databaseBuilder(context, HiddenImagesDatabase::class.java, dbName).build()
        var db = open()
        val original = HiddenImageBackup(1, 2, 3, 1f, 0f, 1f, 10)
        val incoming = HiddenImageBackup(4, 5, 6, 1f, 0f, 1f, 11)
        try {
            db.getDao().insert(original.toEntity())
            val stage = RestoreHiddenImagesStage(db, root, "hidden-operation")
            stage.prepare(listOf(original, incoming))
            stage.apply()
            stage.apply()
            stage.verifyApplied()
            assertEquals(1, db.getDao().findSame(4, 5, null).size)
            db.close()
            db = open()
            val reopened = RestoreHiddenImagesStage(db, root, "hidden-operation")
            reopened.rollback()
            reopened.rollback()
            assertTrue(db.getDao().findSame(4, 5, null).isEmpty())
            assertEquals(1, db.getDao().findSame(1, 2, null).size)
            reopened.cleanup()
        } finally {
            db.close()
            context.deleteDatabase(dbName)
            root.deleteRecursively()
        }
    }

    @Test fun hiddenImagesTransactionRejectsInterveningConflict() = runBlocking {
        val dbName = "restore-hidden-conflict-test.db"
        val root = File(context.cacheDir, "restore-hidden-conflict-test").also { it.deleteRecursively() }
        context.deleteDatabase(dbName)
        val db = Room.databaseBuilder(context, HiddenImagesDatabase::class.java, dbName).build()
        try {
            val first = HiddenImageBackup(11, 12, 1, 1f, 0f, 1f, 10)
            val second = HiddenImageBackup(21, 22, 1, 1f, 0f, 1f, 10)
            val stage = RestoreHiddenImagesStage(db, root, "hidden-conflict")
            stage.prepare(listOf(first, second))
            db.getDao().insert(HiddenImageBackup(21, 22, 9, 1f, 0f, 1f, 10).toEntity())
            try { stage.apply(); throw AssertionError("Conflicting hidden image was accepted") } catch (_: IllegalStateException) { }
            assertTrue(db.getDao().findSame(11, 12, null).isEmpty())
            assertEquals(9, db.getDao().findSame(21, 22, null).single().mean)
        } finally {
            db.close()
            context.deleteDatabase(dbName)
            root.deleteRecursively()
        }
    }
}
