package org.koitharu.kotatsu.novels

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** A passage the reader marked. [start] and [end] count the chapter's visible text, not its markup. */
@Serializable
internal data class EpubHighlight(
	val id: Long,
	val path: String,
	val start: Int,
	val end: Int,
	val text: String,
	val color: String = COLORS.first(),
	val note: String = "",
) {

	companion object {

		val COLORS = listOf("yellow", "green", "blue", "pink")

		private val json = Json { ignoreUnknownKeys = true }
		private val serializer = ListSerializer(serializer())

		fun encode(items: List<EpubHighlight>): String = json.encodeToString(serializer, items)

		fun decode(value: String?): List<EpubHighlight> =
			if (value.isNullOrEmpty()) emptyList() else runCatching { json.decodeFromString(serializer, value) }.getOrDefault(emptyList())

		/** Adds a backup's highlights without dropping or overwriting the ones already on this device. */
		fun merge(current: List<EpubHighlight>, restored: List<EpubHighlight>): List<EpubHighlight> =
			(current + restored).distinctBy { it.id }.sortedBy { it.id }

		/** Plain text for sharing, in reading order. */
		fun export(book: EpubBook, items: List<EpubHighlight>): String = buildString {
			append(book.title)
			book.author?.takeIf(String::isNotBlank)?.let { append("\n").append(it) }
			for (chapter in book.chapters) {
				val marks = items.filter { it.path == chapter.path }.sortedBy { it.start }
				if (marks.isEmpty()) continue
				append("\n\n").append(chapter.title)
				for (mark in marks) {
					append("\n\n“").append(mark.text).append("”")
					if (mark.note.isNotBlank()) append("\n").append(mark.note)
				}
			}
		}
	}
}
