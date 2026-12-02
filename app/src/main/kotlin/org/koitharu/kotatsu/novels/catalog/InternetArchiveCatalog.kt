package org.koitharu.kotatsu.novels.catalog

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.core.network.MangaHttpClient
import org.koitharu.kotatsu.BuildConfig
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** Internet Archive discovery links only; borrowing/download rights vary per item. */
@Singleton
class InternetArchiveCatalog @Inject constructor(
	@MangaHttpClient private val clientProvider: Provider<OkHttpClient>,
) : EbookProvider {
	override val id = ID
	override val displayName = "Internet Archive"
	override val capabilities = setOf(EbookCapability.SEARCH, EbookCapability.TITLE, EbookCapability.AUTHOR, EbookCapability.ISBN, EbookCapability.LANGUAGE, EbookCapability.METADATA, EbookCapability.COVER, EbookCapability.OFFICIAL_ACCESS)

	override suspend fun search(query: String, language: String?): List<EbookRecord> {
		val term = query.trim().replace("\"", "")
		val q = if (term.isBlank()) "mediatype:texts" else "mediatype:texts AND (title:($term) OR creator:($term) OR identifier:($term))"
		val url = ENDPOINT.toHttpUrl().newBuilder()
			.addQueryParameter("q", q)
			.addQueryParameter("fl[]", "identifier").addQueryParameter("fl[]", "title")
			.addQueryParameter("fl[]", "creator").addQueryParameter("fl[]", "language")
			.addQueryParameter("fl[]", "date").addQueryParameter("fl[]", "description")
			.addQueryParameter("fl[]", "format").addQueryParameter("fl[]", "isbn")
			.addQueryParameter("output", "json").addQueryParameter("rows", "30").addQueryParameter("page", "1").build()
		val request = Request.Builder().url(url).header("User-Agent", "Roveli/${BuildConfig.VERSION_NAME}").build()
		val root = JSONObject(clientProvider.get().executeEbookRequest(request, displayName))
		val docs = root.getJSONObject("response").getJSONArray("docs")
		return buildList {
			for (i in 0 until docs.length()) {
				val doc = docs.getJSONObject(i)
				val id = doc.optString("identifier").takeIf(String::isNotBlank) ?: continue
				val languages = values(doc.opt("language"))
				if (language != null && languages.none { it.equals(language, true) || it.startsWith("$language-", true) }) continue
				val formats = values(doc.opt("format")).filter { it.contains("epub", true) || it.contains("pdf", true) || it.contains("text", true) }.toSet()
				val author = values(doc.opt("creator")).firstOrNull().orEmpty().ifBlank { "Unknown author" }
				val year = Regex("\\b(1[5-9]\\d{2}|20\\d{2})\\b").find(doc.optString("date"))?.value?.toIntOrNull()
				add(EbookRecord(id.hashCode().and(Int.MAX_VALUE).coerceAtLeast(1), doc.optString("title", id), author,
					languages.firstOrNull().orEmpty(), "https://archive.org/services/img/$id", null, ID, displayName,
					"https://archive.org/details/$id", doc.optString("description").takeIf(String::isNotBlank), year,
					formats = formats, downloadAuthorized = false))
			}
		}
	}

	private fun values(value: Any?): List<String> = when (value) {
		is JSONArray -> (0 until value.length()).mapNotNull { value.optString(it).takeIf(String::isNotBlank) }
		is String -> listOf(value).filter(String::isNotBlank)
		else -> emptyList()
	}

	companion object {
		const val ID = "internet-archive"
		const val ENDPOINT = "https://archive.org/advancedsearch.php"
	}
}
