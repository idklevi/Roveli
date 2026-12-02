package org.koitharu.kotatsu.backups.data

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class FullBackupArchiveTest {
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

	@Test fun acceptsManagedEpubCoverTarget() {
		assertTrue(FullBackupArchive.isSafeTarget("epub_cover:0123456789abcdef.cover"))
	}

	@Test fun streamsAndRestoresAssetWithChecksum() = runBlocking {
		val directory = File(context.cacheDir, "full-backup-${System.nanoTime()}").apply { mkdirs() }
		try {
			val source = File(directory, "source.epub").apply { writeBytes(ByteArray(256 * 1024) { (it % 251).toByte() }) }
			val archive = File(directory, "backup.zip")
			val asset = FullBackupArchive.Asset(source, "files/epub/test.epub", "epub", "test", "epub:test.epub")
			ZipOutputStream(archive.outputStream()).use { output ->
				output.putNextEntry(ZipEntry(FullBackupArchive.MANIFEST_ENTRY))
				output.write(FullBackupArchive.manifest(listOf(asset), "1.0.0", 1L))
				output.closeEntry()
				output.putNextEntry(ZipEntry("history"))
				output.write("[]".toByteArray())
				output.closeEntry()
				FullBackupArchive.writeAssets(output, listOf(asset), null)
			}
			val specs = ZipInputStream(archive.inputStream()).use(FullBackupArchive::validate)
			assertEquals(1, specs.size)
			val root = File(directory, "restored")
			val summary = ZipInputStream(archive.inputStream()).use {
				FullBackupArchive.restoreAssets(it, mapOf("epub" to root))
			}
			assertEquals(1, summary.restored)
			assertEquals(0, summary.skipped)
			assertTrue(File(root, "test.epub").readBytes().contentEquals(source.readBytes()))
		} finally {
			directory.deleteRecursively()
		}
	}

	@Test fun rejectsTraversalAndChecksumMismatchBeforeRestore() = runBlocking {
		val traversal = """{"formatVersion":1,"assets":[{"path":"../escape","target":"epub:good.epub","size":0,"sha256":"${"0".repeat(64)}","category":"epub"}]}""".toByteArray()
		assertFalse(runCatching { FullBackupArchive.readManifest(traversal) }.isSuccess)

		val directory = File(context.cacheDir, "full-backup-bad-${System.nanoTime()}").apply { mkdirs() }
		try {
			val file = File(directory, "backup.zip")
			ZipOutputStream(file.outputStream()).use { output ->
				output.putNextEntry(ZipEntry(FullBackupArchive.MANIFEST_ENTRY))
				val asset = FullBackupArchive.Asset(File(directory, "source").apply { writeText("expected") }, "files/epub/test.epub", "epub", null, "epub:test.epub")
				output.write(FullBackupArchive.manifest(listOf(asset), "1.0.0", 1L))
				output.closeEntry()
				output.putNextEntry(ZipEntry(asset.path)); output.write("modified".toByteArray()); output.closeEntry()
			}
			assertFalse(runCatching { ZipInputStream(file.inputStream()).use(FullBackupArchive::validate) }.isSuccess)
			assertFalse(File(directory, "escape").exists())
		} finally {
			directory.deleteRecursively()
		}
	}

	@Test fun reusesIdenticalFilesAndSkipsDifferentPathConflicts() = runBlocking {
		val directory = File(context.cacheDir, "full-backup-conflicts-${System.nanoTime()}").apply { mkdirs() }
		try {
			val source = File(directory, "source.epub").apply { writeText("backup-content") }
			val archive = File(directory, "backup.zip")
			val asset = FullBackupArchive.Asset(source, "files/epub/book.epub", "epub", "book", "epub:book.epub")
			ZipOutputStream(archive.outputStream()).use { output ->
				output.putNextEntry(ZipEntry(FullBackupArchive.MANIFEST_ENTRY))
				output.write(FullBackupArchive.manifest(listOf(asset), "1.0.0", 1L))
				output.closeEntry()
				FullBackupArchive.writeAssets(output, listOf(asset), null)
			}
			val identicalRoot = File(directory, "identical").apply { mkdirs() }
			File(identicalRoot, "book.epub").writeBytes(source.readBytes())
			val identical = ZipInputStream(archive.inputStream()).use {
				FullBackupArchive.restoreAssets(it, mapOf("epub" to identicalRoot))
			}
			assertEquals(0, identical.restored)
			assertEquals(1, identical.reused)
			assertEquals(0, identical.skipped)

			val conflictRoot = File(directory, "conflict").apply { mkdirs() }
			val existing = File(conflictRoot, "book.epub").apply { writeText("keep-this") }
			val conflict = ZipInputStream(archive.inputStream()).use {
				FullBackupArchive.restoreAssets(it, mapOf("epub" to conflictRoot))
			}
			assertEquals(0, conflict.restored)
			assertEquals(0, conflict.reused)
			assertEquals(1, conflict.skipped)
			assertEquals("keep-this", existing.readText())
		} finally {
			directory.deleteRecursively()
		}
	}
}
