package org.koitharu.kotatsu.novels

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import javax.inject.Inject

@Serializable
data class NovelBackupRecord(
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

class NovelBackupState @Inject constructor(@ApplicationContext context: Context) {
	private val series = NovelSeriesDatabase(context)
	private val store = NovelStore(context)

	fun backup(): List<NovelBackupRecord> = series.backupRecords(store).map { it.toPublic() }

	fun restore(records: List<NovelBackupRecord>) {
		val internal = records.map { it.toInternal() }
		series.restore(internal)
		series.restoreAssets(internal, store)
	}

	private fun NovelSeriesDatabase.BackupRecord.toPublic() = NovelBackupRecord(
		name, cover, book, volume, position, title, author, description, language, publisher, publicationDate, isbn, coverData, preferences,
		originalFormat, providerId, sourceUrl,
	)

	private fun NovelBackupRecord.toInternal() = NovelSeriesDatabase.BackupRecord(
		name, cover, book, volume, position, title, author, description, language, publisher, publicationDate, isbn, coverData, preferences,
		originalFormat, providerId, sourceUrl,
	)
}
