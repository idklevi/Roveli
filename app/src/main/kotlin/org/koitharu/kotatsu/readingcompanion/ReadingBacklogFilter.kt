package org.koitharu.kotatsu.readingcompanion

import org.koitharu.kotatsu.history.data.LibraryRow

internal object ReadingBacklogFilter {
	fun filter(
		rows: List<LibraryRow>,
		enabledTypes: Set<String>,
		selectedCategories: Set<Int>,
		memberships: Map<Long, Set<Int>>,
		isAvailableOffline: (LibraryRow) -> Boolean = { true },
	): List<LibraryRow> = rows.distinctBy { it.id }.filter { row ->
			isAvailableOffline(row) && classify(row) in enabledTypes &&
				(selectedCategories.isEmpty() || memberships[row.id].orEmpty().any(selectedCategories::contains))
	}

	fun classify(row: LibraryRow): String {
		if (row.url.contains("/novel-epubs/", ignoreCase = true)) return "EPUB"
		val tags = row.tags.orEmpty().split('|').map { it.trim().lowercase() }
		return when {
			tags.any { it in setOf("manhwa", "webtoon", "korean comic") } -> "MANHWA"
			tags.any { it in setOf("manhua", "chinese comic") } -> "MANHUA"
			tags.any { it in setOf("comics", "comic", "western comic") } -> "COMICS"
			else -> "MANGA"
		}
	}
}
