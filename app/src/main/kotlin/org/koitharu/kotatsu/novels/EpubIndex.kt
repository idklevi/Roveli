package org.koitharu.kotatsu.novels

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Remembers what reading a whole EPUB found out, so the next launch does not read it again.
 *
 * A book is named after the hash of its file, so an entry can only go out of date when the app starts reading
 * EPUBs differently. [version] covers that. Entries live in the cache directory: losing one only costs time.
 */
internal class EpubIndex(private val directory: File, private val version: Int) {

	fun book(id: String): EpubBook? = read(id, BOOK)?.let { json -> runCatching { decode(json) }.getOrNull() }

	fun saveBook(id: String, book: EpubBook) = write(id, BOOK, encode(book))

	fun chapterLengths(id: String, chapters: Int): List<Int>? = read(id, LENGTHS)?.optJSONArray("lengths")
		?.takeIf { it.length() == chapters }
		?.let { values -> List(values.length()) { values.optInt(it, 1) } }

	fun saveChapterLengths(id: String, lengths: List<Int>) = write(id, LENGTHS, JSONObject().put("lengths", JSONArray(lengths)))

	fun delete(id: String) {
		for (kind in listOf(BOOK, LENGTHS)) File(directory, "$id.$kind").delete()
	}

	private fun read(id: String, kind: String): JSONObject? = runCatching {
		File(directory, "$id.$kind").takeIf(File::isFile)?.readText()?.let(::JSONObject)?.takeIf { it.optInt("version") == version }
	}.getOrNull()

	private fun write(id: String, kind: String, content: JSONObject) {
		runCatching {
			directory.mkdirs()
			val temporary = File.createTempFile("entry-", ".tmp", directory)
			try {
				temporary.writeText(content.put("version", version).toString())
				temporary.renameTo(File(directory, "$id.$kind"))
			} finally {
				temporary.delete()
			}
		}
	}

	private fun encode(book: EpubBook) = JSONObject()
		.put("title", book.title)
		.putOpt("author", book.author)
		.putOpt("coverPath", book.coverPath)
		.putOpt("series", book.series?.name)
		.putOpt("volume", book.series?.volume)
		.putOpt("description", book.description)
		.putOpt("language", book.language)
		.putOpt("publisher", book.publisher)
		.putOpt("publicationDate", book.publicationDate)
		.putOpt("isbn", book.isbn)
		.put("originalFormat", book.originalFormat)
		.put("paths", JSONArray(book.chapters.map { it.path }))
		.put("titles", JSONArray(book.chapters.map { it.title }))

	private fun decode(json: JSONObject): EpubBook {
		fun text(name: String) = if (json.has(name)) json.getString(name) else null
		val paths = json.getJSONArray("paths")
		val titles = json.getJSONArray("titles")
		require(paths.length() > 0 && paths.length() == titles.length())
		return EpubBook(
			title = json.getString("title"),
			author = text("author"),
			chapters = List(paths.length()) { EpubChapter(paths.getString(it), titles.getString(it)) },
			coverPath = text("coverPath"),
			series = text("series")?.let { EpubSeries(it, if (json.has("volume")) json.getDouble("volume") else null) },
			description = text("description"),
			language = text("language"),
			publisher = text("publisher"),
			publicationDate = text("publicationDate"),
			isbn = text("isbn"),
			originalFormat = json.getString("originalFormat"),
		)
	}

	private companion object {
		const val BOOK = "book"
		const val LENGTHS = "lengths"
	}
}
