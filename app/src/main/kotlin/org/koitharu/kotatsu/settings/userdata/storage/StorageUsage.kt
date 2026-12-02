package org.koitharu.kotatsu.settings.userdata.storage

data class StorageUsage(
	val savedManga: Item,
	val ebooks: Item,
	val pagesCache: Item,
	val otherCache: Item,
	val appData: Item,
	val available: Item,
	val totalUsed: Long,
	val storedBookCount: Int,
) {
	data class Item(
		val bytes: Long,
		val percent: Float,
	)
}
