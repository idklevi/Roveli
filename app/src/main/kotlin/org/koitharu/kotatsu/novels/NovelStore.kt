package org.koitharu.kotatsu.novels

import android.content.Context
import android.net.Uri
import android.graphics.BitmapFactory
import org.json.JSONObject
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.novels.LnReaderBackup.read
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.zip.ZipFile
import java.util.concurrent.ConcurrentHashMap

internal class NovelStore(context: Context) {

	data class LocalBook(val id: String, val book: EpubBook)

	private val context = context.applicationContext
	private val books = File(this.context.filesDir, "novel-epubs").apply { mkdirs() }
	private val metadata = ConcurrentHashMap<String, LocalBook>()
	val index = EpubIndex(File(this.context.cacheDir, "novel-index"), BuildConfig.VERSION_CODE)
	private val preferences = this.context.getSharedPreferences("novel-reading", Context.MODE_PRIVATE)

	fun file(id: String): File {
		require(id.matches(Regex("[0-9a-f]{64}")))
		return File(books, "$id.epub")
	}

	fun storageDirectory(): File = books

	fun storedBookCount(): Int = books.listFiles().orEmpty().count { it.isFile && it.extension == "epub" }

	fun storedBookBytes(): Long = books.listFiles().orEmpty()
		.filter { it.isFile && (it.extension == "epub" || it.extension == "cover") }
		.sumOf(File::length)

	fun temporaryBytes(): Long = books.listFiles().orEmpty()
		.filter { it.isFile && (it.name.startsWith("incoming-") || it.name.startsWith("restored-") ||
			it.name.startsWith("lnreader-files-") || it.name.startsWith("cover-")) }
		.sumOf(File::length)

	fun list(): List<LocalBook> = books.listFiles().orEmpty()
		.filter { it.extension == "epub" }
		.mapNotNull { runCatching { open(it.nameWithoutExtension) }.getOrNull() }
		.sortedWith(compareByDescending<LocalBook> { preferences.getLong("${it.id}.lastOpened", 0) }.thenBy { it.book.title })

	fun open(id: String): LocalBook {
		val archive = file(id)
		require(archive.isFile)
		return metadata[id] ?: LocalBook(
			id,
			index.book(id) ?: ZipFile(archive).use(EpubParser::parse).also { index.saveBook(id, it) },
		).also { metadata[id] = it }
	}

	fun import(uri: Uri): LocalBook {
		val temporary = copyToTemporary(uri, 512L * 1024 * 1024)
		return try { install(temporary) } finally { temporary.delete() }
	}

	fun importBackup(uri: Uri): Pair<Int, Int> {
		val data = copyToTemporary(uri, 2L * 1024 * 1024 * 1024)
		val nested = File.createTempFile("lnreader-files-", ".zip", books)
		try {
			return ZipFile(data).use { archive ->
				val manifest = requireNotNull(archive.getEntry("Version.json"))
				require(JSONObject(archive.read(manifest, 1_048_576).toString(Charsets.UTF_8)).optInt("formatVersion") == 2)
				val files = requireNotNull(archive.getEntry("novel-files.zip")) { "Backup has no novel files" }
				archive.getInputStream(files).use { input ->
					nested.outputStream().use { input.copyBounded(it, 2L * 1024 * 1024 * 1024) }
				}
				var imported = 0
				var skipped = 0
				ZipFile(nested).use { chapters ->
					val entries = archive.entries().asSequence().filter { it.name.matches(Regex("NovelAndChapters/[0-9]+[.]json")) }
					for (entry in entries) {
						val result = runCatching {
							val metadata = JSONObject(archive.read(entry, 8_388_608).toString(Charsets.UTF_8))
							val book = requireNotNull(LnReaderBackup.localBook(metadata))
							val generated = File.createTempFile("restored-", ".tmp", books)
							try {
								LnReaderBackup.writeEpub(chapters, book, generated)
								val item = install(generated)
								restoreProgress(item.id, book)
							} finally {
								generated.delete()
							}
						}
						if (result.isSuccess) imported++ else skipped++
					}
				}
				imported to skipped
			}
		} finally {
			data.delete()
			nested.delete()
		}
	}

	private fun restoreProgress(id: String, book: LnReaderBackup.Book) {
		if (preferences.contains("$id.chapter")) return
		val latest = book.chapters.indices.maxByOrNull { book.chapters[it].readTime } ?: 0
		preferences.edit().apply {
			putInt("$id.chapter", latest)
			putLong("$id.readingMillis", book.chapters.sumOf { it.timeSpent })
			for ((index, chapter) in book.chapters.withIndex()) {
				putFloat("$id.$index.position", chapter.progress)
				putBoolean("$id.$index.bookmark", chapter.bookmark)
				putLong("$id.$index.readingMillis", chapter.timeSpent)
			}
		}.apply()
	}

	private fun copyToTemporary(uri: Uri, limit: Long): File {
		val temporary = File.createTempFile("incoming-", ".tmp", books)
		try {
			requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
				temporary.outputStream().use { input.copyBounded(it, limit) }
			}
			return temporary
		} catch (error: Exception) {
			temporary.delete()
			throw error
		}
	}

	private fun install(temporary: File): LocalBook {
		val hash = MessageDigest.getInstance("SHA-256")
		DigestInputStream(temporary.inputStream().buffered(), hash).use { input ->
			val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
			while (input.read(buffer) >= 0) Unit
		}
		val book = ZipFile(temporary).use(EpubParser::parse)
		val id = hash.digest().joinToString("") { "%02x".format(it) }
		val destination = file(id)
		check(destination.exists() || temporary.renameTo(destination))
		index.saveBook(id, book)
		return LocalBook(id, book).also {
			metadata[id] = it
		}
	}

	fun cover(item: LocalBook): File? {
		val path = item.book.coverPath ?: return null
		val output = File(books, "${item.id}.cover")
		synchronized(coverLock) {
			if (output.isFile && output.length() <= MAX_COVER_THUMB_BYTES) return output
			val temporary = File.createTempFile("cover-", ".tmp", books)
			val thumbnail = File.createTempFile("cover-thumb-", ".tmp", books)
			try {
				ZipFile(file(item.id)).use { zip ->
					val entry = zip.getEntry(path) ?: return null
					if (entry.size !in 1..MAX_COVER_BYTES) return null
					zip.getInputStream(entry).use { input ->
						temporary.outputStream().use { input.copyBounded(it, MAX_COVER_BYTES) }
					}
				}
				val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
				BitmapFactory.decodeFile(temporary.path, bounds)
				if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
					bounds.outWidth.toLong() * bounds.outHeight > 36_000_000) return null
				var sample = 1
				while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 768) sample *= 2
				val bitmap = BitmapFactory.decodeFile(temporary.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
				try {
					thumbnail.outputStream().use { stream ->
						check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, stream))
					}
				} finally {
					bitmap.recycle()
				}
				if (output.exists()) output.delete()
				return output.takeIf { thumbnail.renameTo(it) }
			} catch (_: Exception) {
				return null
			} finally {
				temporary.delete()
				thumbnail.delete()
			}
		}
	}

	fun historicalCover(id: String): File? = File(books, "$id.cover").takeIf(File::isFile)

	fun delete(id: String): Boolean {
		val archive = file(id)
		if (archive.exists() && !archive.delete()) return false
		metadata.remove(id)
		index.delete(id)
		// Keep the historical cover, progress, and bookmarks for the stable file hash.
		return true
	}

	fun deleteHistoricalAssets(id: String) {
		File(books, "$id.cover").delete()
		clearReadingState(id)
		metadata.remove(id)
	}

	fun clearReadingState(id: String) {
		preferences.edit().apply { preferences.all.keys.filter { it.startsWith("$id.") }.forEach(::remove) }.apply()
	}

	private companion object {
		val coverLock = Any()
		const val HIGHLIGHTS = "highlights"
		const val MAX_COVER_BYTES = 16L * 1024 * 1024
		const val MAX_COVER_THUMB_BYTES = 512L * 1024
	}

	fun export(id: String, destination: Uri) {
		requireNotNull(context.contentResolver.openOutputStream(destination, "wt")).use { output ->
			file(id).inputStream().use { it.copyTo(output) }
		}
	}

	fun chapter(id: String) = preferences.getInt("$id.chapter", 0)

	fun readableWordCounts(item: LocalBook): List<Long> {
		val keys = item.book.chapters.indices.map { "${item.id}.$it.readingWords" }
		val saved = keys.map { preferences.getLong(it, -1L) }
		if (saved.all { it >= 0L }) return saved
		// One write for the whole book. Every write saves the complete reading state again.
		val edit = preferences.edit()
		return ZipFile(file(item.id)).use { archive ->
			item.book.chapters.mapIndexed { index, chapter ->
				saved[index].takeIf { it >= 0L } ?: EpubParser.readableWordCount(archive, chapter.path).also { edit.putLong(keys[index], it) }
			}
		}.also { edit.apply() }
	}

	fun remainingReadableWords(item: LocalBook, chapterIndex: Int, position: Float): Long {
		val counts = readableWordCounts(item)
		if (counts.isEmpty()) return 0L
		val index = chapterIndex.coerceIn(counts.indices)
		val currentRemaining = (counts[index] * (1f - position.coerceIn(0f, 1f))).toLong()
		return currentRemaining + counts.drop(index + 1).sum()
	}

	fun readableWordsBefore(item: LocalBook, chapterIndex: Int, position: Float): Long {
		val counts = readableWordCounts(item)
		if (counts.isEmpty()) return 0L
		val index = chapterIndex.coerceIn(counts.indices)
		return counts.take(index).sum() + (counts[index] * position.coerceIn(0f, 1f)).toLong()
	}

	fun lastPosition(id: String, chapter: Int) = preferences.getFloat("$id.$chapter.position", 0f)
	fun resumeChapter(id: String): Int? = when {
		preferences.contains("$id.resume.chapter") -> preferences.getInt("$id.resume.chapter", 0)
		preferences.contains("$id.chapter") -> chapter(id)
		else -> null
	}

	fun readingLocator(id: String, chapter: Int, path: String): String? {
		val key = "$id.resume.$chapter"
		return preferences.getString("$key.locator", null)?.takeIf { preferences.getString("$key.path", null) == path }
	}

	fun lineGuideLocator(id: String, chapter: Int, path: String): Int? {
		val key = "$id.$chapter.lineGuide"
		return preferences.getInt(key, -1).takeIf { it >= 0 && preferences.getString("$key.path", null) == path }
	}

	fun saveLineGuideLocator(id: String, chapter: Int, path: String, offset: Int) {
		val key = "$id.$chapter.lineGuide"
		preferences.edit().putInt(key, offset.coerceAtLeast(0)).putString("$key.path", path).apply()
	}

	fun isBookmarked(id: String, chapter: Int) = preferences.getBoolean("$id.$chapter.bookmark", false)
	fun readingMillis(id: String) = preferences.getLong("$id.readingMillis", 0L)
	fun settings() = preferences

	fun backupCover(id: String): String? = File(books, "$id.cover").takeIf(File::isFile)
		?.takeIf { it.length() <= MAX_COVER_BYTES }?.readBytes()?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }

	fun backupPreferences(id: String): Map<String, String> = preferences.all.mapNotNull { (key, value) ->
		if (!key.startsWith("$id.")) return@mapNotNull null
		val encoded = when (value) {
			is Boolean -> "b:$value"
			is Int -> "i:$value"
			is Long -> "l:$value"
			is Float -> "f:$value"
			is String -> "s:$value"
			else -> return@mapNotNull null
		}
		key.removePrefix("$id.") to encoded
	}.toMap()

	fun restoreCover(id: String, encoded: String) {
		runCatching {
			val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
			if (bytes.size <= MAX_COVER_BYTES) File(books, "$id.cover").writeBytes(bytes)
		}
	}

	fun restorePreferences(id: String, values: Map<String, String>) {
		val edit = preferences.edit()
		values.forEach { (key, value) ->
			val fullKey = "$id.$key"
			when (value.take(2)) {
				"b:" -> edit.putBoolean(fullKey, value.substring(2).toBoolean())
				"i:" -> value.substring(2).toIntOrNull()?.let { edit.putInt(fullKey, it) }
				"l:" -> value.substring(2).toLongOrNull()?.let { edit.putLong(fullKey, it) }
				"f:" -> value.substring(2).toFloatOrNull()?.let { edit.putFloat(fullKey, it) }
				"s:" -> edit.putString(
					fullKey,
					if (key != HIGHLIGHTS) value.substring(2)
					else EpubHighlight.encode(EpubHighlight.merge(highlights(id), EpubHighlight.decode(value.substring(2)))),
				)
			}
		}
		edit.apply()
	}

	// Kept with the book's other reading state, so backups and restores include it.
	fun highlights(id: String): List<EpubHighlight> = EpubHighlight.decode(preferences.getString("$id.$HIGHLIGHTS", null))

	fun saveHighlight(id: String, highlight: EpubHighlight) =
		saveHighlights(id, highlights(id).filter { it.id != highlight.id } + highlight)

	fun deleteHighlight(id: String, highlightId: Long) = saveHighlights(id, highlights(id).filter { it.id != highlightId })

	private fun saveHighlights(id: String, items: List<EpubHighlight>) =
		preferences.edit().putString("$id.$HIGHLIGHTS", EpubHighlight.encode(items.sortedBy { it.id })).apply()

	/** Saves the place reached by listening, when no page is on screen to measure a scroll position. */
	fun saveListeningPosition(id: String, chapter: Int, path: String, fraction: Float) {
		val key = "$id.resume.$chapter"
		preferences.edit()
			.putLong("$key.revision", preferences.getLong("$key.revision", 0L) + 1L)
			.putInt("$id.resume.chapter", chapter)
			.putFloat("$id.$chapter.position", fraction.coerceIn(0f, 1f))
			.putString("$key.fraction", fraction.coerceIn(0f, 1f).toDouble().toString())
			.putString("$key.path", path)
			.remove("$key.width").remove("$key.height").remove("$key.layout").remove("$key.locator")
			.putLong("$id.lastOpened", System.currentTimeMillis())
			.apply()
	}

	fun saveChapterPosition(id: String, chapter: Int, fraction: Float) {
		preferences.edit().putFloat("$id.$chapter.position", fraction.coerceIn(0f, 1f)).apply()
	}

	fun saveReadingPosition(
		id: String,
		chapter: Int,
		path: String,
		fraction: Float,
		scrollX: Int,
		scrollY: Int,
		width: Int,
		height: Int,
		layoutSignature: String,
	): Long {
		val now = System.currentTimeMillis()
		val key = "$id.resume.$chapter"
		val revision = preferences.getLong("$key.revision", 0L) + 1L
		preferences.edit()
			.putLong("$key.revision", revision)
			.putInt("$id.resume.chapter", chapter)
			.putFloat("$id.$chapter.position", fraction.coerceIn(0f, 1f))
			.putString("$key.fraction", fraction.coerceIn(0f, 1f).toDouble().toString())
			.putString("$key.path", path)
			.putInt("$key.scrollX", scrollX.coerceAtLeast(0))
			.putInt("$key.scrollY", scrollY.coerceAtLeast(0))
			.putInt("$key.width", width)
			.putInt("$key.height", height)
			.putString("$key.layout", layoutSignature)
			.remove("$key.locator")
			.putLong("$id.lastOpened", now)
			.apply()
		return revision
	}

	fun readingPositionRevision(id: String, chapter: Int): Long = preferences.getLong("$id.resume.$chapter.revision", 0L)

	fun saveReadingLocator(id: String, chapter: Int, path: String, locator: String, positionRevision: Long) {
		val key = "$id.resume.$chapter"
		if (preferences.getLong("$key.revision", 0L) == positionRevision &&
			preferences.getInt("$id.resume.chapter", -1) == chapter && preferences.getString("$key.path", null) == path) {
			preferences.edit().putString("$key.locator", locator).apply()
		}
	}

	fun resumePosition(id: String, chapter: Int): Float = preferences.getString("$id.resume.$chapter.fraction", null)
		?.toDoubleOrNull()?.toFloat()?.coerceIn(0f, 1f) ?: lastPosition(id, chapter)

	fun exactScrollOffset(id: String, chapter: Int, path: String, width: Int, height: Int, layoutSignature: String): Pair<Int, Int>? {
		val key = "$id.resume.$chapter"
		if (preferences.getString("$key.path", null) != path || preferences.getInt("$key.width", 0) != width ||
			preferences.getInt("$key.height", 0) != height || preferences.getString("$key.layout", null) != layoutSignature) return null
		return preferences.getInt("$key.scrollX", 0) to preferences.getInt("$key.scrollY", 0)
	}

	fun toggleBookmark(id: String, chapter: Int): Boolean {
		val bookmarked = !isBookmarked(id, chapter)
		preferences.edit().putBoolean("$id.$chapter.bookmark", bookmarked).apply()
		return bookmarked
	}

	fun activity(): List<Pair<String, Long>> = preferences.all.entries.mapNotNull { (key, value) ->
		if (key.startsWith("activity.") && value is Long) key.removePrefix("activity.") to value else null
	}.sortedByDescending { it.first }

	fun recordActiveTime(id: String, chapter: Int, milliseconds: Long) {
		val dayKey = "activity.${LocalDate.now()}"
		val chapterKey = "$id.$chapter.readingMillis"
		preferences.edit()
			.putLong("$id.readingMillis", readingMillis(id) + milliseconds)
			.putLong(dayKey, preferences.getLong(dayKey, 0) + milliseconds)
			.putLong(chapterKey, preferences.getLong(chapterKey, 0) + milliseconds)
			.apply()
	}
}
