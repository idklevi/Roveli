package org.koitharu.kotatsu.novels

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.Normalizer
import kotlinx.serialization.Serializable
import java.util.Locale

internal class NovelSeriesDatabase(context: Context, name: String = "novel-series.db") : SQLiteOpenHelper(
	context.applicationContext, name, null, 3,
) {
	private val appContext = context.applicationContext
	data class Series(val id: Long, val name: String, val cover: String?, val books: List<Volume>)
	data class Volume(val book: NovelStore.LocalBook, val number: Double?, val position: Int?)
	@Serializable data class RecoverySeries(val id: Long, val name: String, val cover: String?, val created: Boolean)
	@Serializable data class RecoveryPlan(
		val operationId: String,
		val series: List<RecoverySeries>,
		val metadata: List<BackupRecord>,
		val membership: List<BackupRecord>,
	)
	data class HistoricalMetadata(
		val id: String, val title: String, val author: String?, val description: String?, val language: String?,
		val publisher: String?, val publicationDate: String?, val isbn: String?, val coverPath: String?,
		val series: String?, val volume: Double?, val originalFormat: String?, val providerId: String?, val sourceUrl: String?,
	)

	@Serializable
	data class BackupRecord(
		val name: String? = null,
		val cover: String? = null,
		val book: String? = null,
		val volume: Double? = null,
		val position: Int? = null,
		val title: String? = null,
		val author: String? = null,
		val description: String? = null,
		val language: String? = null,
		val publisher: String? = null,
		val publicationDate: String? = null,
		val isbn: String? = null,
		val coverData: String? = null,
		val preferences: Map<String, String>? = null,
		val originalFormat: String? = null,
		val providerId: String? = null,
		val sourceUrl: String? = null,
	)

	fun backup(): List<BackupRecord> = readableDatabase.transaction {
		val db = readableDatabase
		buildList {
			db.rawQuery("SELECT name, cover FROM series", null).use { rows ->
				while (rows.moveToNext()) add(BackupRecord(name = rows.getString(0), cover = rows.getString(1)))
			}
			db.rawQuery("SELECT book,title,author,description,language,publisher,publication_date,isbn,original_format,provider_id,source_url FROM novel_metadata", null).use { rows ->
				while (rows.moveToNext()) add(BackupRecord(
					book = rows.getString(0), title = rows.getString(1), author = rows.getString(2), description = rows.getString(3),
					language = rows.getString(4), publisher = rows.getString(5), publicationDate = rows.getString(6), isbn = rows.getString(7),
					originalFormat = rows.getString(8), providerId = rows.getString(9), sourceUrl = rows.getString(10),
				))
			}
			db.rawQuery("SELECT s.name, m.book, m.volume, m.position FROM membership m LEFT JOIN series s ON m.series=s.id", null)
				.use { rows ->
					while (rows.moveToNext()) add(BackupRecord(
						name = rows.getString(0), book = rows.getString(1),
						volume = if (rows.isNull(2)) null else rows.getDouble(2),
						position = if (rows.isNull(3)) null else rows.getInt(3),
					))
				}
		}
	}

	fun restore(records: List<BackupRecord>) {
		val db = writableDatabase
		db.transaction {
			for (record in records) {
				val name = record.name?.takeIf { it.isNotBlank() }
				val book = record.book
				if (book != null && !isBookHash(book)) continue
				val series = name?.let { createOrFind(db, it) }
				if (book == null) {
					val cover = record.cover?.takeIf(::isBookHash)
					if (series != null && cover != null) {
						db.update("series", ContentValues().apply { put("cover", cover) },
							"id = ? AND cover IS NULL", arrayOf(series.toString()))
					}
				} else {
					if (record.title != null) db.insertWithOnConflict("novel_metadata", null, ContentValues().apply {
						put("book", book); put("title", record.title); put("author", record.author); put("description", record.description)
						put("language", record.language); put("publisher", record.publisher); put("publication_date", record.publicationDate); put("isbn", record.isbn)
						put("original_format", record.originalFormat ?: "EPUB"); put("provider_id", record.providerId); put("source_url", record.sourceUrl)
					}, SQLiteDatabase.CONFLICT_IGNORE)
					record.coverData?.let { encoded -> runCatching {
						val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
						if (bytes.size <= 16 * 1024 * 1024) java.io.File(appContext.filesDir, "novel-epubs/$book.cover").writeBytes(bytes)
					} }
					db.insertWithOnConflict("membership", null, ContentValues().apply {
						put("book", book)
						put("series", series)
						put("volume", record.volume?.takeIf { it.isFinite() && it >= 0 })
						put("position", record.position?.takeIf { it >= 0 })
					}, SQLiteDatabase.CONFLICT_IGNORE)
				}
			}
		}
	}

	/** A logical plan made under SQLite's transaction lock; no active database file is copied. */
	fun prepareRecovery(operationId: String, records: List<BackupRecord>): RecoveryPlan = writableDatabase.transaction {
		val db = writableDatabase
		val names = records.mapNotNull { it.name }.distinct()
		require(records.all { (it.book == null || isBookHash(it.book)) && (it.cover == null || isBookHash(it.cover)) &&
			(it.volume == null || it.volume.isFinite() && it.volume >= 0) && (it.position == null || it.position >= 0) })
		val metadata = records.filter { it.book != null && it.title != null }
		val membership = records.filter { it.book != null && it.title == null }
		require(metadata.map { it.book }.distinct().size == metadata.size && membership.map { it.book }.distinct().size == membership.size)
		require(records.none { it.coverData != null || it.preferences != null }) { "Assets require separate restore stages" }
		var nextId = db.rawQuery("SELECT COALESCE(MAX(id), 0) FROM series", null).use { it.moveToFirst(); it.getLong(0) }
		val series = names.map { name ->
			val normalized = seriesName(name)
			val existing = db.rawQuery("SELECT id, cover FROM series WHERE name_key = ?", arrayOf(normalized.getAsString("name_key"))).use {
				if (it.moveToFirst()) it.getLong(0) to it.getString(1) else null
			}
			val incomingCover = records.firstOrNull { it.name == name && it.book == null }?.cover
			if (existing != null) {
				check(incomingCover == null || incomingCover == existing.second) { "Conflicting series cover" }
				RecoverySeries(existing.first, normalized.getAsString("name"), existing.second, false)
			} else RecoverySeries(++nextId, normalized.getAsString("name"), incomingCover, true)
		}
		require(series.map { seriesName(it.name).getAsString("name_key") }.distinct().size == series.size) { "Duplicate series identity" }
		(metadata + membership).forEach { record ->
			val table = if (record.title != null) "novel_metadata" else "membership"
			check(db.rawQuery("SELECT 1 FROM $table WHERE book = ?", arrayOf(record.book)).use { !it.moveToFirst() }) {
				"Conflicting existing novel record"
			}
		}
		RecoveryPlan(operationId, series, metadata, membership)
	}

	fun applyRecovery(plan: RecoveryPlan) {
		val db = writableDatabase
		db.transaction {
			plan.series.filterNot { it.created }.forEach { row ->
				check(db.rawQuery("SELECT name,cover FROM series WHERE id = ?", arrayOf(row.id.toString())).use {
					it.moveToFirst() && it.getString(0) == row.name && it.getString(1) == row.cover
				}) { "Existing series changed before restore" }
			}
			plan.series.filter { it.created }.forEach { row ->
				val values = seriesName(row.name).apply { put("id", row.id); put("cover", row.cover) }
				val inserted = db.insertWithOnConflict("series", null, values, SQLiteDatabase.CONFLICT_IGNORE)
				if (inserted < 0) check(db.rawQuery("SELECT name, cover FROM series WHERE id = ?", arrayOf(row.id.toString())).use {
					it.moveToFirst() && it.getString(0) == row.name && it.getString(1) == row.cover
				}) { "Conflicting series identifier" }
			}
			plan.metadata.forEach { row ->
				val values = ContentValues().apply {
					put("book", row.book); put("title", row.title); put("author", row.author); put("description", row.description)
					put("language", row.language); put("publisher", row.publisher); put("publication_date", row.publicationDate)
					put("isbn", row.isbn); put("original_format", row.originalFormat ?: "EPUB")
					put("provider_id", row.providerId); put("source_url", row.sourceUrl)
				}
				check(db.insertWithOnConflict("novel_metadata", null, values, SQLiteDatabase.CONFLICT_IGNORE) >= 0 ||
					db.rawQuery("SELECT title,author,description,language,publisher,publication_date,isbn,original_format,provider_id,source_url FROM novel_metadata WHERE book = ?", arrayOf(row.book)).use {
						it.moveToFirst() && listOf(it.getString(0), it.getString(1), it.getString(2), it.getString(3),
							it.getString(4), it.getString(5), it.getString(6), it.getString(7), it.getString(8), it.getString(9)) ==
							listOf(row.title, row.author, row.description, row.language, row.publisher, row.publicationDate,
								row.isbn, row.originalFormat ?: "EPUB", row.providerId, row.sourceUrl)
					}) { "Conflicting novel metadata" }
			}
			plan.membership.forEach { row ->
				val seriesId = row.name?.let { name -> plan.series.single { seriesName(it.name).getAsString("name_key") == seriesName(name).getAsString("name_key") }.id }
				val values = ContentValues().apply {
					put("book", row.book); put("series", seriesId); put("volume", row.volume); put("position", row.position)
				}
				check(db.insertWithOnConflict("membership", null, values, SQLiteDatabase.CONFLICT_IGNORE) >= 0 ||
					db.rawQuery("SELECT series,volume,position FROM membership WHERE book = ?", arrayOf(row.book)).use {
						it.moveToFirst() && (if (it.isNull(0)) null else it.getLong(0)) == seriesId &&
							(if (it.isNull(1)) null else it.getDouble(1)) == row.volume &&
							(if (it.isNull(2)) null else it.getInt(2)) == row.position
					}) { "Conflicting novel membership" }
			}
		}
	}

	fun rollbackRecovery(plan: RecoveryPlan) {
		val db = writableDatabase
		db.transaction {
			plan.membership.forEach { row ->
				val expectedSeries = row.name?.let { name -> plan.series.single { seriesName(it.name).getAsString("name_key") == seriesName(name).getAsString("name_key") }.id }
				db.rawQuery("SELECT series,volume,position FROM membership WHERE book = ?", arrayOf(row.book)).use { cursor ->
					if (cursor.moveToFirst()) {
						check((if (cursor.isNull(0)) null else cursor.getLong(0)) == expectedSeries &&
							(if (cursor.isNull(1)) null else cursor.getDouble(1)) == row.volume &&
							(if (cursor.isNull(2)) null else cursor.getInt(2)) == row.position) { "Novel membership changed since restore" }
						db.delete("membership", "book = ?", arrayOf(row.book))
					}
				}
			}
			plan.metadata.forEach { row ->
				db.rawQuery("SELECT title,author,description,language,publisher,publication_date,isbn,original_format,provider_id,source_url FROM novel_metadata WHERE book = ?", arrayOf(row.book)).use { cursor ->
					if (cursor.moveToFirst()) {
						check(listOf(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getString(3),
							cursor.getString(4), cursor.getString(5), cursor.getString(6), cursor.getString(7), cursor.getString(8), cursor.getString(9)) ==
							listOf(row.title, row.author, row.description, row.language, row.publisher, row.publicationDate,
								row.isbn, row.originalFormat ?: "EPUB", row.providerId, row.sourceUrl)) { "Novel metadata changed since restore" }
						db.delete("novel_metadata", "book = ?", arrayOf(row.book))
					}
				}
			}
			plan.series.filter { it.created }.forEach { row ->
				db.rawQuery("SELECT name,cover FROM series WHERE id = ?", arrayOf(row.id.toString())).use { cursor ->
					if (cursor.moveToFirst()) {
						check(cursor.getString(0) == row.name && cursor.getString(1) == row.cover) { "Series identifier changed since restore" }
						db.delete("series", "id = ?", arrayOf(row.id.toString()))
					}
				}
			}
		}
	}

	fun createAndAssign(name: String, book: String, volume: Double?) {
		val db = writableDatabase
		db.transaction { assignInsideTransaction(db, book, createOrFind(db, name), volume) }
	}

	private fun isBookHash(value: String) = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

	override fun onConfigure(db: SQLiteDatabase) {
		db.setForeignKeyConstraintsEnabled(true)
	}

	override fun onCreate(db: SQLiteDatabase) {
		db.execSQL("CREATE TABLE series (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, name_key TEXT NOT NULL UNIQUE, cover TEXT)")
		db.execSQL("CREATE TABLE membership (book TEXT PRIMARY KEY NOT NULL, series INTEGER REFERENCES series(id), volume REAL, position INTEGER)")
		createMetadataTable(db)
	}

	override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
		if (oldVersion < 2) createMetadataTable(db)
		else if (oldVersion < 3) {
			db.execSQL("ALTER TABLE novel_metadata ADD COLUMN original_format TEXT NOT NULL DEFAULT 'EPUB'")
			db.execSQL("ALTER TABLE novel_metadata ADD COLUMN provider_id TEXT")
			db.execSQL("ALTER TABLE novel_metadata ADD COLUMN source_url TEXT")
		}
	}

	private fun createMetadataTable(db: SQLiteDatabase) {
		db.execSQL("CREATE TABLE novel_metadata (book TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, author TEXT, description TEXT, language TEXT, publisher TEXT, publication_date TEXT, isbn TEXT, original_format TEXT NOT NULL DEFAULT 'EPUB', provider_id TEXT, source_url TEXT)")
	}

	fun record(id: String, book: EpubBook) {
		writableDatabase.insertWithOnConflict("novel_metadata", null, ContentValues().apply {
			put("book", id); put("title", book.title); put("author", book.author); put("description", book.description)
			put("language", book.language); put("publisher", book.publisher); put("publication_date", book.publicationDate); put("isbn", book.isbn)
			put("original_format", book.originalFormat)
		}, SQLiteDatabase.CONFLICT_IGNORE)
	}

	fun recordAll(books: List<NovelStore.LocalBook>) = writableDatabase.transaction { books.forEach { record(it.id, it.book) } }

	fun provenance(id: String, providerId: String?, sourceUrl: String?) {
		writableDatabase.execSQL("UPDATE novel_metadata SET provider_id = COALESCE(?,provider_id), source_url = COALESCE(?,source_url) WHERE book = ?", arrayOf(providerId, sourceUrl, id))
	}

	fun backupRecords(store: NovelStore): List<BackupRecord> = backup().map { record ->
		val id = record.book ?: return@map record
		record.copy(coverData = store.backupCover(id), preferences = store.backupPreferences(id))
	}

	fun restoreAssets(records: List<BackupRecord>, store: NovelStore) {
		records.forEach { record ->
			val id = record.book ?: return@forEach
			record.coverData?.let { store.restoreCover(id, it) }
		record.preferences?.let { store.restorePreferences(id, it) }
		}
	}

	fun metadata(id: String): HistoricalMetadata? = readableDatabase.rawQuery(
		"SELECT m.title,m.author,m.description,m.language,m.publisher,m.publication_date,m.isbn,s.name,mm.volume,m.original_format,m.provider_id,m.source_url FROM novel_metadata m LEFT JOIN membership mm ON mm.book=m.book LEFT JOIN series s ON s.id=mm.series WHERE m.book = ?", arrayOf(id),
	).use { rows -> if (!rows.moveToFirst()) null else HistoricalMetadata(id, rows.getString(0), rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4), rows.getString(5), rows.getString(6), "$id.cover", rows.getString(7), if (rows.isNull(8)) null else rows.getDouble(8), rows.getString(9), rows.getString(10), rows.getString(11)) }

	fun deleteRecord(id: String) { writableDatabase.delete("novel_metadata", "book = ?", arrayOf(id)); writableDatabase.delete("membership", "book = ?", arrayOf(id)) }

	fun synchronize(books: List<NovelStore.LocalBook>): List<Series> {
		val db = writableDatabase
		return db.transaction {
			books.forEach { record(it.id, it.book) }
			val known = mutableSetOf<String>()
			db.rawQuery("SELECT book FROM membership", null).use { while (it.moveToNext()) known.add(it.getString(0)) }
			for (book in books) {
				val metadata = book.book.series ?: continue
				if (book.id in known) continue
				val id = createOrFind(db, metadata.name)
				updateMembership(db, book.id, id, metadata.volume)
			}
			val local = books.associateBy { it.id }
			val members = mutableMapOf<Long, MutableList<Volume>>()
			db.rawQuery("SELECT series, book, volume, position FROM membership WHERE series IS NOT NULL", null).use { cursor ->
				while (cursor.moveToNext()) {
					val book = local[cursor.getString(1)] ?: continue
					members.getOrPut(cursor.getLong(0), ::mutableListOf).add(
						Volume(book, if (cursor.isNull(2)) null else cursor.getDouble(2),
							if (cursor.isNull(3)) null else cursor.getInt(3)),
					)
				}
			}
			db.rawQuery("SELECT id, name, cover FROM series ORDER BY name COLLATE NOCASE", null).use { cursor ->
				buildList {
					while (cursor.moveToNext()) {
						val id = cursor.getLong(0)
						val volumes = members[id].orEmpty().sortedWith(
							compareBy<Volume> { it.position ?: Int.MAX_VALUE }
								.thenBy { it.number ?: Double.POSITIVE_INFINITY }
								.thenBy { it.book.book.title.lowercase(Locale.ROOT) }
								.thenBy { it.book.id },
						)
						add(Series(id, cursor.getString(1), cursor.getString(2), volumes))
					}
				}
			}
		}
	}

	fun create(name: String) = writableDatabase.let { db -> db.transaction { createOrFind(db, name) } }

	fun rename(id: Long, name: String) {
		writableDatabase.update("series", seriesName(name), "id = ?", arrayOf(id.toString()))
	}

	fun cover(id: Long, book: String?) {
		writableDatabase.update("series", ContentValues().apply { put("cover", book) }, "id = ?", arrayOf(id.toString()))
	}

	fun assign(book: String, series: Long?, volume: Double?) {
		val db = writableDatabase
		db.transaction { assignInsideTransaction(db, book, series, volume) }
	}

	private fun assignInsideTransaction(db: SQLiteDatabase, book: String, series: Long?, volume: Double?) {
		val same = series != null && db.update("membership", ContentValues().apply { put("volume", volume) },
			"book = ? AND series = ?", arrayOf(book, series.toString())) > 0
		if (!same) updateMembership(db, book, series, volume)
	}

	fun reorder(series: Long, ordered: List<String>) {
		val db = writableDatabase
		db.transaction {
			ordered.forEachIndexed { index, id ->
				db.update("membership", ContentValues().apply { put("position", index) },
					"book = ? AND series = ?", arrayOf(id, series.toString()))
			}
		}
	}

	fun delete(id: Long) {
		val db = writableDatabase
		val args = arrayOf(id.toString())
		db.transaction {
			db.update("membership", ContentValues().apply { putNull("series"); putNull("volume"); putNull("position") },
				"series = ?", args)
			db.delete("series", "id = ?", args)
		}
	}

	private fun createOrFind(db: SQLiteDatabase, name: String): Long {
		val values = seriesName(name)
		val id = db.insertWithOnConflict("series", null, values, SQLiteDatabase.CONFLICT_IGNORE)
		if (id >= 0) return id
		return db.rawQuery("SELECT id FROM series WHERE name_key = ?", arrayOf(values.getAsString("name_key"))).use {
			check(it.moveToFirst())
			it.getLong(0)
		}
	}

	private fun seriesName(input: String): ContentValues {
		val name = input.trim().replace(Regex("\\s+"), " ")
		require(name.isNotBlank())
		return ContentValues().apply {
			put("name", name)
			put("name_key", Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT))
		}
	}

	private fun updateMembership(db: SQLiteDatabase, book: String, series: Long?, volume: Double?) {
		val values = ContentValues().apply {
			put("book", book)
			put("series", series)
			put("volume", volume)
			putNull("position")
		}
		db.insertWithOnConflict("membership", null, values, SQLiteDatabase.CONFLICT_REPLACE)
			.also { check(it >= 0) }
	}

	private inline fun <T> SQLiteDatabase.transaction(block: () -> T): T {
		beginTransaction()
		try {
			val result = block()
			setTransactionSuccessful()
			return result
		} finally {
			endTransaction()
		}
	}
}
