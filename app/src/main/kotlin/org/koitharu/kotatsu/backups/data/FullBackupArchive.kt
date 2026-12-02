package org.koitharu.kotatsu.backups.data

import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.backups.domain.BackupSection
import java.io.File
import java.io.InputStream
import java.io.FileOutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.FlowCollector
import org.koitharu.kotatsu.core.util.progress.Progress

/** Versioned file payload shared by full-backup creation and validation. */
object FullBackupArchive {
	const val MANIFEST_ENTRY = "roveli-manifest.json"
	const val FORMAT_VERSION = 1
	private const val MAX_ENTRY_BYTES = 2L * 1024 * 1024 * 1024
	private const val MAX_ARCHIVE_BYTES = 8L * 1024 * 1024 * 1024
	private const val MAX_METADATA_ENTRY_BYTES = 256L * 1024 * 1024
	private const val MAX_ASSETS = 100_000

	data class Asset(val file: File, val path: String, val category: String, val titleId: String?, val target: String)
	data class ValidatedAsset(val path: String, val size: Long, val sha256: String, val category: String, val titleId: String?, val target: String)

	suspend fun manifest(assets: List<Asset>, appVersion: String, createdAt: Long): ByteArray {
		val entries = JSONArray()
		assets.forEach { asset ->
			currentCoroutineContext().ensureActive()
			val digest = sha256(asset.file)
			entries.put(JSONObject()
				.put("path", asset.path)
				.put("category", asset.category)
				.put("titleId", asset.titleId)
				.put("target", asset.target)
				.put("size", asset.file.length())
				.put("sha256", digest))
		}
		return JSONObject()
			.put("formatVersion", FORMAT_VERSION)
			.put("appVersion", appVersion)
			.put("createdAt", createdAt)
			.put("assets", entries)
			.toString().toByteArray(Charsets.UTF_8)
	}

	suspend fun writeAssets(output: ZipOutputStream, assets: List<Asset>, progress: FlowCollector<Progress>?, copyBuffer: ByteArray = ByteArray(DEFAULT_BUFFER_SIZE)) {
		for ((index, asset) in assets.withIndex()) {
			require(isSafePath(asset.path))
			progress?.emit(Progress(index, assets.size))
			output.putNextEntry(ZipEntry(asset.path))
			asset.file.inputStream().buffered().use { input ->
				while (true) {
					currentCoroutineContext().ensureActive()
					val count = input.read(copyBuffer)
					if (count < 0) break
					output.write(copyBuffer, 0, count)
				}
			}
			output.closeEntry()
			progress?.emit(Progress(index + 1, assets.size))
		}
	}

	fun readManifest(bytes: ByteArray): List<ValidatedAsset> {
		val json = JSONObject(bytes.toString(Charsets.UTF_8))
		require(json.getInt("formatVersion") == FORMAT_VERSION) { "Unsupported full backup version" }
		val items = json.getJSONArray("assets")
		require(items.length() <= MAX_ASSETS) { "Backup contains too many files" }
		val paths = HashSet<String>(items.length())
		val targets = HashSet<String>(items.length())
		return List(items.length()) { i ->
			val item = items.getJSONObject(i)
			val path = item.getString("path")
			val size = item.getLong("size")
			val hash = item.getString("sha256")
			require(isSafePath(path) && paths.add(path)) { "Unsafe or duplicate backup path" }
			require(size in 0..MAX_ENTRY_BYTES) { "Backup file exceeds the allowed size" }
			require(hash.matches(Regex("[0-9a-f]{64}"))) { "Invalid backup checksum" }
			val target = item.getString("target")
			require(isSafeTarget(target) && targets.add(target)) { "Unsafe or duplicate restore mapping" }
			ValidatedAsset(path, size, hash, item.getString("category"), item.optString("titleId").takeIf(String::isNotEmpty), target)
		}
	}

	data class RestoreSummary(val restored: Int, val reused: Int, val skipped: Int)

	/** Extract only to app-managed roots. Stages every selected file before committing any of them. */
	fun restoreAssets(input: ZipInputStream, roots: Map<String, File>): RestoreSummary {
		var manifest: List<ValidatedAsset>? = null
		val staged = ArrayList<Pair<File, File>>()
		var skipped = 0
		var reused = 0
		var expandedBytes = 0L
		try {
			var entry = input.nextEntry
			while (entry != null) {
				if (entry.name == MANIFEST_ENTRY && !entry.isDirectory) {
					manifest = readManifest(input.readBounded(4 * 1024 * 1024))
					for ((rootKey, assets) in manifest!!.groupBy { it.target.substringBefore(':') }) {
						val root = roots[rootKey] ?: continue
						val required = assets.filterNot { asset -> File(root, asset.target.substringAfter(':')).exists() }.sumOf { it.size }
						require(availableSpace(root) >= required) { "Not enough space to restore reading files" }
					}
				} else if (!entry.isDirectory && manifest != null) {
					val spec = manifest!!.singleOrNull { it.path == entry.name }
					if (spec == null) {
						require(BackupSection.entries.any { it.entryName == entry.name }) { "Unlisted file in full backup" }
						expandedBytes += input.skipBounded(MAX_METADATA_ENTRY_BYTES)
						require(expandedBytes <= MAX_ARCHIVE_BYTES) { "Backup exceeds the allowed expanded size" }
					} else {
					expandedBytes += spec.size
					require(expandedBytes <= MAX_ARCHIVE_BYTES) { "Backup exceeds the allowed expanded size" }
					val parts = spec.target.split(':', limit = 2)
					val root = roots[parts[0]]
					if (root == null) {
						input.skipBounded(MAX_ENTRY_BYTES)
						skipped++
					} else {
						val base = root.canonicalFile
						val destination = File(base, parts[1]).canonicalFile
						require(destination.path.startsWith(base.path + File.separator)) { "Restore path escapes managed storage" }
						if (destination.isFile) {
							val existingHash = sha256Existing(destination)
							if (destination.length() == spec.size && existingHash == spec.sha256) {
								input.skipBounded(spec.size)
								reused++
							} else {
								input.skipBounded(spec.size)
								skipped++
							}
						} else {
						val parent = destination.parentFile ?: throw IllegalArgumentException("Invalid restore path")
						require(parent.exists() || parent.mkdirs()) { "Cannot create restore directory" }
						val temporary = File.createTempFile(".roveli-restore-", ".tmp", parent)
						try {
							val digest = MessageDigest.getInstance("SHA-256")
							var count = 0L
							FileOutputStream(temporary).use { output ->
								val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
								while (true) {
									val n = input.read(buffer)
									if (n < 0) break
									count += n
									require(count <= spec.size && count <= MAX_ENTRY_BYTES) { "Backup file size mismatch" }
									digest.update(buffer, 0, n)
									output.write(buffer, 0, n)
								}
								output.fd.sync()
							}
							require(count == spec.size && digest.digest().toHex() == spec.sha256) { "Backup checksum mismatch" }
							staged += destination to temporary
						} catch (error: Throwable) {
							temporary.delete()
							throw error
						}
						}
					}
					}
				}
				input.closeEntry()
				entry = input.nextEntry
			}
			if (manifest != null) {
				// Missing target roots are intentionally reported as skipped; present roots were hash-checked above.
				require(staged.size + reused + skipped == manifest!!.size) { "Full backup is incomplete" }
			}
			val installed = ArrayList<File>()
			try {
				for ((destination, temporary) in staged) {
					require(!destination.exists() && temporary.renameTo(destination)) { "Cannot install restored file" }
					installed += destination
				}
			} catch (error: Throwable) {
				installed.forEach(File::delete)
				throw error
			}
			return RestoreSummary(installed.size, reused, skipped)
		} finally {
			staged.forEach { (_, temporary) -> temporary.delete() }
		}
	}

	/** Checks the whole archive before any restore writes. ZIP names are never used as filesystem paths. */
	fun validate(input: ZipInputStream): List<ValidatedAsset> {
		var manifest: List<ValidatedAsset>? = null
		val seen = HashSet<String>()
		var expandedBytes = 0L
		var entryCount = 0
		val seenSections = HashSet<BackupSection>()
		var entry = input.nextEntry
		while (entry != null) {
			if (!entry.isDirectory) {
				entryCount++
				require(entryCount <= MAX_ASSETS + 1024) { "Backup contains too many entries" }
				if (entry.name == MANIFEST_ENTRY) {
					require(manifest == null) { "Duplicate full backup manifest" }
					val bytes = input.readBounded(4 * 1024 * 1024)
					expandedBytes += bytes.size
					require(expandedBytes <= MAX_ARCHIVE_BYTES) { "Backup exceeds the allowed expanded size" }
					manifest = readManifest(bytes)
				} else {
					val expected = manifest?.singleOrNull { it.path == entry.name }
					val section = BackupSection.of(entry)
					if (manifest != null && expected == null) requireNotNull(section) { "Unlisted file in full backup" }
					if (expected != null) {
						val digest = MessageDigest.getInstance("SHA-256")
						var count = 0L
						val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
						while (true) {
							val n = input.read(buffer)
							if (n < 0) break
							count += n
							require(count <= expected.size && count <= MAX_ENTRY_BYTES) { "Backup file size mismatch" }
							digest.update(buffer, 0, n)
						}
						require(count == expected.size && digest.digest().toHex() == expected.sha256) { "Backup checksum mismatch" }
						expandedBytes += count
						require(expandedBytes <= MAX_ARCHIVE_BYTES) { "Backup exceeds the allowed expanded size" }
						require(seen.add(entry.name)) { "Duplicate file in full backup" }
					} else {
						if (section != null) require(seenSections.add(section)) { "Duplicate backup section" }
						val count = input.skipBounded(MAX_METADATA_ENTRY_BYTES)
						expandedBytes += count
						require(expandedBytes <= MAX_ARCHIVE_BYTES) { "Backup exceeds the allowed expanded size" }
					}
				}
			}
			input.closeEntry()
			entry = input.nextEntry
		}
		manifest?.let { require(seen == it.mapTo(HashSet()) { asset -> asset.path }) { "Full backup is incomplete" } }
		return manifest.orEmpty()
	}

	fun isSafePath(path: String): Boolean = path.isNotBlank() &&
		!path.startsWith('/') && !path.startsWith('\\') && !path.contains('\\') &&
		path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && !it.contains(':') }

	fun isSafeTarget(target: String): Boolean {
		val parts = target.split(':', limit = 2)
		return parts.size == 2 && (parts[0] in setOf("epub", "epub_cover", "covers", "manga_internal") || parts[0].matches(Regex("manga_external[0-9]+"))) && isSafePath(parts[1])
	}

	private fun availableSpace(directory: File): Long {
		var candidate: File? = directory
		while (candidate != null && !candidate.exists()) candidate = candidate.parentFile
		return candidate?.usableSpace ?: 0L
	}

	private suspend fun sha256(file: File): String {
		val digest = MessageDigest.getInstance("SHA-256")
		DigestInputStream(file.inputStream().buffered(), digest).use { input ->
			val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
			while (true) {
				currentCoroutineContext().ensureActive()
				if (input.read(buffer) < 0) break
			}
		}
		return digest.digest().toHex()
	}

	private fun sha256Existing(file: File): String {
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

	private fun InputStream.readBounded(limit: Int): ByteArray {
		val out = java.io.ByteArrayOutputStream()
		val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
		var total = 0
		while (true) {
			val n = read(buffer)
			if (n < 0) break
			total += n
			require(total <= limit) { "Backup manifest exceeds the allowed size" }
			out.write(buffer, 0, n)
		}
		return out.toByteArray()
	}

	private fun InputStream.skipBounded(limit: Long): Long {
		val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
		var total = 0L
		while (true) {
			val n = read(buffer)
			if (n < 0) break
			total += n
			require(total <= limit) { "Backup entry exceeds the allowed size" }
		}
		return total
	}
}
