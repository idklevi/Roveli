package org.koitharu.kotatsu.novels.catalog

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.koitharu.kotatsu.core.network.MangaHttpClient
import org.koitharu.kotatsu.BuildConfig
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

@Singleton
class GutenbergCatalog @Inject constructor(
	@MangaHttpClient private val clientProvider: Provider<OkHttpClient>,
) : EbookProvider {
	override val id = ID
	override val displayName = PROVIDER
	override val capabilities = setOf(
		EbookCapability.SEARCH, EbookCapability.TITLE, EbookCapability.AUTHOR,
		EbookCapability.LANGUAGE, EbookCapability.METADATA,
		EbookCapability.COVER, EbookCapability.EPUB_DOWNLOAD,
	)

	override suspend fun search(query: String, language: String?): List<EbookRecord> {
		val url = "https://gutendex.com/books/".toHttpUrl().newBuilder()
			.addQueryParameter("search", query.trim())
			.apply { language?.takeIf(String::isNotBlank)?.let { addQueryParameter("languages", it) } }
			.build()
		val request = Request.Builder().url(url)
			.header("User-Agent", "Roveli/${BuildConfig.VERSION_NAME} (ebook catalog)").build()
		val body = clientProvider.get().executeEbookRequest(request, PROVIDER)
		val root = JSONObject(body)
		val results = root.getJSONArray("results")
		return buildList {
			for (i in 0 until results.length()) {
				val book = results.getJSONObject(i)
				val formats = book.getJSONObject("formats")
				val epub = formats.optString("application/epub+zip")
					.takeIf { it.startsWith("https://www.gutenberg.org/") || it.startsWith("https://gutenberg.org/") }
					?: continue
				val author = book.optJSONArray("authors")?.optJSONObject(0)?.optString("name")
					.orEmpty().ifBlank { "Unknown author" }
				add(EbookRecord(
					id = book.getInt("id"), title = book.getString("title"), author = author,
					language = book.optJSONArray("languages")?.optString(0).orEmpty(),
					coverUrl = formats.optString("image/jpeg").takeIf(String::isNotBlank),
					epubUrl = epub, providerId = id, providerName = displayName,
					officialUrl = "https://www.gutenberg.org/ebooks/${book.getInt("id")}",
					description = book.optString("description").takeIf(String::isNotBlank),
				))
		}
	}
	}

	companion object {
		const val ID = "project-gutenberg"
		const val PROVIDER = "Project Gutenberg"
	}
}
