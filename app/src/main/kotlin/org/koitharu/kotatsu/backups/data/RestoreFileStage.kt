package org.koitharu.kotatsu.backups.data

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Reversible file preparation for a validated full archive. Not wired to production restore. */
internal class RestoreFileStage(
	private val workRoot: File,
	private val roots: Map<String, File>,
	private val journal: RestoreJournal,
) {
	fun prepare(input: ZipInputStream, assets: List<FullBackupArchive.ValidatedAsset>): RestoreJournal.State {
		val state = journal.begin(emptyList())
		val work = File(workRoot, state.id)
		try {
			check(work.mkdirs()) { "Cannot create restore staging directory" }
			val expected = assets.associateBy { it.path }
			require(expected.size == assets.size) { "Duplicate backup paths" }
			val staged = HashMap<String, File>()
			var entry = input.nextEntry
			while (entry != null) {
				val asset = expected[entry.name]
				if (asset != null) {
					check(!entry.isDirectory && !staged.containsKey(asset.path)) { "Duplicate asset" }
					val file = File(work, "asset-${staged.size}")
					require(work.usableSpace >= asset.size) { "Insufficient staging space" }
					copyVerified(input, file, asset)
					staged[asset.path] = file
				}
				input.closeEntry()
				entry = input.nextEntry
			}
			require(staged.size == assets.size) { "Missing backup asset" }
			val records = assets.map { asset ->
				val destination = destination(asset.target)
				val original = if (destination.exists()) hash(destination) else null
				RestoreJournal.Entry(
					destination = asset.target,
					sha256 = asset.sha256,
					stagedPath = requireNotNull(staged[asset.path]).canonicalPath,
					incomingSize = asset.size,
					originalSha256 = original,
					originalSize = if (original == null) null else destination.length(),
					disposition = when {
						original == null -> "NEW"
						original == asset.sha256 && destination.length() == asset.size -> "REUSED"
						else -> "CONFLICT"
					},
				)
			}
			return journal.recordFiles(state, records)
		} catch (error: Throwable) {
			// No live file was modified during preparation.
			work.deleteRecursively()
			journal.clear(state)
			throw error
		}
	}

	fun install(state: RestoreJournal.State) {
		val current = requireNotNull(journal.read())
		check(current.id == state.id && current.phase == RestoreJournal.Phase.STAGING)
		check(current.files.none { it.disposition == "CONFLICT" }) { "Conflicting existing reading file" }
		for (record in current.files) {
			val target = destination(record.destination)
			if (record.disposition == "REUSED") {
				check(target.isFile && target.length() == record.incomingSize && hash(target) == record.sha256) { "Reused file changed" }
				continue
			}
			check(record.disposition == "NEW")
			if (!record.installationStarted) journal.markInstallationStarted(current, record.destination)
			if (target.exists()) {
				// Retry after an interrupted rename is safe only if this operation installed these bytes.
				check(target.isFile && target.length() == record.incomingSize && hash(target) == record.sha256) { "Destination changed during restore" }
				continue
			}
			val source = File(requireNotNull(record.stagedPath)).canonicalFile
			check(source.path.startsWith(File(workRoot, state.id).canonicalPath + File.separator)) { "Staged file escaped operation directory" }
			check(source.isFile && source.length() == record.incomingSize && hash(source) == record.sha256) { "Staged file changed" }
			val parent = requireNotNull(target.parentFile)
			check(parent.isDirectory || parent.mkdirs())
			val temporary = File.createTempFile(".roveli-install-", ".tmp", parent)
			try {
				source.inputStream().buffered().use { read -> FileOutputStream(temporary).use { write -> read.copyTo(write); write.fd.sync() } }
				check(temporary.length() == record.incomingSize && hash(temporary) == record.sha256)
				check(!target.exists() && temporary.renameTo(target)) { "Cannot install reading file" }
			} finally {
				temporary.delete()
			}
		}
		journal.advance(current, RestoreJournal.Phase.FILES_INSTALLED)
	}

	fun rollbackUncommitted(state: RestoreJournal.State) {
		val current = requireNotNull(journal.read())
		check(current.id == state.id)
		for (record in current.files) {
			if (record.disposition != "NEW" || !record.installationStarted) continue
			val target = destination(record.destination)
			if (target.isFile && target.length() == record.incomingSize && hash(target) == record.sha256) {
				check(target.delete()) { "Cannot remove installed reading file" }
			}
		}
	}

	fun cleanup(state: RestoreJournal.State) {
		check(journal.read()?.id == state.id)
		val work = File(workRoot, state.id)
		check(!work.exists() || work.deleteRecursively())
		journal.clear(state)
	}

	private fun destination(target: String): File {
		require(FullBackupArchive.isSafeTarget(target))
		val root = requireNotNull(roots[target.substringBefore(':')]) { "Unavailable restore root" }.canonicalFile
		val file = File(root, target.substringAfter(':'))
		val canonical = file.canonicalFile
		require(canonical.path.startsWith(root.path + File.separator) && canonical.path == file.absolutePath) { "Unsafe restore destination" }
		return canonical
	}

	private fun copyVerified(input: ZipInputStream, file: File, asset: FullBackupArchive.ValidatedAsset) {
		val digest = MessageDigest.getInstance("SHA-256")
		var size = 0L
		FileOutputStream(file).use { output ->
			val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
			while (true) {
				val count = input.read(buffer)
				if (count < 0) break
				size += count
				require(size <= asset.size) { "Backup file exceeds declared size" }
				digest.update(buffer, 0, count)
				output.write(buffer, 0, count)
			}
			output.fd.sync()
		}
		require(size == asset.size && digest.digest().toHex() == asset.sha256) { "Backup checksum mismatch" }
	}

	private fun hash(file: File): String {
		require(file.isFile)
		val digest = MessageDigest.getInstance("SHA-256")
		file.inputStream().buffered().use { input ->
			val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
			while (true) {
				val count = input.read(buffer)
				if (count < 0) break
				digest.update(buffer, 0, count)
			}
		}
		return digest.digest().toHex()
	}

	private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
