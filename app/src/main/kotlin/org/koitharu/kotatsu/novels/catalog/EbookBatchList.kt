package org.koitharu.kotatsu.novels.catalog

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class EbookBatchItem(val providerId: String, val id: Int, val url: String)

/** Accepts Gutenberg IDs and HTTPS direct EPUB URLs from supported public-domain hosts. */
object EbookBatchList {
	private val gutenbergId = Regex("(?:gutenberg:|https://(?:www\\.)?gutenberg\\.org/ebooks/)(\\d+)(?:\\b|$)", RegexOption.IGNORE_CASE)

	fun parse(text: String, maxItems: Int = 100): List<EbookBatchItem> {
		val result = LinkedHashMap<String, EbookBatchItem>()
		for (raw in text.lineSequence().map(String::trim)) {
			if (raw.isEmpty() || raw.startsWith("#")) continue
			val match = gutenbergId.find(raw)
			val item = if (match != null) {
				val id = match.groupValues[1].toIntOrNull() ?: continue
				EbookBatchItem(GutenbergCatalog.ID, id, "https://www.gutenberg.org/ebooks/$id.epub.images")
			} else {
				val url = raw.toHttpUrlOrNull() ?: continue
				if (!url.isHttps || url.port != 443) continue
				val provider = when (url.host) {
					"gutenberg.org", "www.gutenberg.org" -> GutenbergCatalog.ID
					"standardebooks.org", "www.standardebooks.org" -> StandardEbooksCatalog.ID
					else -> continue
				}
				if (url.encodedPath.substringAfterLast('/').contains(".epub", true).not()) continue
				val id = raw.hashCode().and(Int.MAX_VALUE).coerceAtLeast(1)
				EbookBatchItem(provider, id, url.toString())
			}
			result.putIfAbsent("${item.providerId}:${item.id}", item)
			if (result.size >= maxItems) break
		}
		return result.values.toList()
	}
}
