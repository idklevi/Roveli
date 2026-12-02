package org.koitharu.kotatsu.backups.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class RestoreStagingTest {
	@Test
	fun installsNewFileThenRollbackRemovesOnlyItsBytes() {
		val root = testRoot("new")
		try {
			val target = File(root, "books/book.epub")
			val bytes = "valid epub fixture".toByteArray()
			val stage = fileStage(root)
			val state = ZipInputStream(ByteArrayInputStream(archive(bytes))).use { stage.prepare(it, listOf(asset(bytes))) }
			assertFalse(target.exists())
			stage.install(state)
			assertEquals("valid epub fixture", target.readText())
			fileStage(root).rollbackUncommitted(state)
			assertFalse(target.exists())
			fileStage(root).rollbackUncommitted(state)
			fileStage(root).cleanup(state)
		} finally { root.deleteRecursively() }
	}

	@Test
	fun identicalFileIsReusedAndConflictPreservesOriginal() {
		val root = testRoot("existing")
		try {
			val target = File(root, "books/book.epub")
			target.parentFile!!.mkdirs()
			val bytes = "existing book".toByteArray()
			target.writeBytes(bytes)
			val stage = fileStage(root)
			val same = ZipInputStream(ByteArrayInputStream(archive(bytes))).use { stage.prepare(it, listOf(asset(bytes))) }
			assertEquals("REUSED", same.files.single().disposition)
			stage.install(same)
			stage.rollbackUncommitted(same)
			assertEquals("existing book", target.readText())
			stage.cleanup(same)
			val different = "different book".toByteArray()
			val conflict = ZipInputStream(ByteArrayInputStream(archive(different))).use { stage.prepare(it, listOf(asset(different))) }
			assertEquals("CONFLICT", conflict.files.single().disposition)
			try { stage.install(conflict); throw AssertionError("Conflict installed") } catch (_: IllegalStateException) { }
			assertEquals("existing book", target.readText())
			stage.cleanup(conflict)
		} finally { root.deleteRecursively() }
	}

	@Test
	fun checksumMismatchNeverInstallsFile() {
		val root = testRoot("checksum")
		try {
			val bytes = "changed bytes".toByteArray()
			val wrong = asset("expected byte".toByteArray())
			try {
				ZipInputStream(ByteArrayInputStream(archive(bytes))).use { fileStage(root).prepare(it, listOf(wrong)) }
				throw AssertionError("Invalid checksum accepted")
			} catch (_: IllegalArgumentException) { }
			assertFalse(File(root, "books/book.epub").exists())
			assertEquals(null, RestoreJournal(File(root, "journal")).read())
		} finally { root.deleteRecursively() }
	}

	@Test
	fun preferenceSnapshotRestoresTypesAndAbsentKeys() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val root = testRoot("preferences")
		val prefs = context.getSharedPreferences("restore-stage-test", 0)
		prefs.edit().clear().putInt("size", 12).putString("unrelated", "keep").commit()
		try {
			val stage = RestorePreferencesStage(root, "operation")
			stage.prepare(prefs, mapOf("size" to 18, "newKey" to true))
			stage.apply(prefs)
			assertEquals(18, prefs.getInt("size", 0))
			assertTrue(prefs.getBoolean("newKey", false))
			RestorePreferencesStage(root, "operation").rollback(prefs)
			assertEquals(12, prefs.getInt("size", 0))
			assertFalse(prefs.contains("newKey"))
			assertEquals("keep", prefs.getString("unrelated", null))
			stage.cleanup()
		} finally { prefs.edit().clear().commit(); root.deleteRecursively() }
	}

	private fun testRoot(name: String): File = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "restore-stage-$name").also { it.deleteRecursively(); it.mkdirs() }
	private fun fileStage(root: File) = RestoreFileStage(File(root, "staging"), mapOf("epub" to File(root, "books")), RestoreJournal(File(root, "journal")))
	private fun asset(bytes: ByteArray) = FullBackupArchive.ValidatedAsset("files/book.epub", bytes.size.toLong(), hash(bytes), "epub", null, "epub:book.epub")
	private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
	private fun archive(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { output ->
		ZipOutputStream(output).use { zip -> zip.putNextEntry(ZipEntry("files/book.epub")); zip.write(bytes); zip.closeEntry() }
	}.toByteArray()
}
