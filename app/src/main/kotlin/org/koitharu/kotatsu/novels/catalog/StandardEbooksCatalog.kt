package org.koitharu.kotatsu.novels.catalog

import android.util.Xml
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koitharu.kotatsu.core.network.MangaHttpClient
import org.koitharu.kotatsu.BuildConfig
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** Public new-release feed only. The complete OPDS catalog may require membership. */
@Singleton
class StandardEbooksCatalog @Inject constructor(
	@MangaHttpClient private val clientProvider: Provider<OkHttpClient>,
) : EbookProvider {
	override val id = ID
	override val displayName = "Standard Ebooks"
	override val searchScopeNote = "Standard Ebooks search covers only its 15 newest public releases."
	override val capabilities = setOf(EbookCapability.SEARCH, EbookCapability.TITLE, EbookCapability.AUTHOR, EbookCapability.METADATA, EbookCapability.COVER, EbookCapability.EPUB_DOWNLOAD, EbookCapability.OFFICIAL_ACCESS)

	override suspend fun search(query: String, language: String?): List<EbookRecord> {
		val request = Request.Builder().url(FEED).header("User-Agent", "Roveli/${BuildConfig.VERSION_NAME}").build()
		val xml = clientProvider.get().executeEbookRequest(request, displayName)
		val parser = Xml.newPullParser().apply { setInput(StringReader(xml)) }
		val term = query.trim()
		val entries = ArrayList<EbookRecord>()
		var event = parser.eventType
		var inside = false
		var title = ""
		var author = ""
		var id = ""
		var official: String? = null
		var epub: String? = null
		var cover: String? = null
		while (event != XmlPullParser.END_DOCUMENT) {
			when (event) {
				XmlPullParser.START_TAG -> when (parser.name.substringAfter(':')) {
					"entry" -> { inside = true; title = ""; author = ""; id = ""; official = null; epub = null; cover = null }
					"title" -> if (inside) title = parser.nextText()
					"name" -> if (inside && author.isBlank()) author = parser.nextText()
					"id" -> if (inside) id = parser.nextText()
					"link" -> if (inside) {
						val href = parser.getAttributeValue(null, "href")
						val rel = parser.getAttributeValue(null, "rel").orEmpty()
						val type = parser.getAttributeValue(null, "type").orEmpty()
						if (href != null && trusted(href)) {
							if (type.contains("epub", true)) epub = href
							if (rel.contains("cover", true) || rel.contains("opds-spec.org/image", true)) cover = href
						if (rel == "alternate" || official == null) official = href
						}
					}
				}
				XmlPullParser.END_TAG -> if (parser.name.substringAfter(':') == "entry" && inside) {
					inside = false
					if (id.isNotBlank() && title.isNotBlank() &&
						(term.isEmpty() || title.contains(term, true) || author.contains(term, true)) && (language == null || language == "en")) {
						val bookId = id.hashCode().and(Int.MAX_VALUE).coerceAtLeast(1)
						entries += EbookRecord(bookId, title, author.ifBlank { "Unknown author" }, "en", cover, epub, ID, displayName, official ?: id, formats = if (epub == null) emptySet() else setOf("EPUB"), downloadAuthorized = epub != null)
					}
				}
			}
			event = parser.next()
		}
		return entries
	}

	private fun trusted(url: String): Boolean = runCatching {
		val parsed = url.toHttpUrlOrNull()
		parsed?.isHttps == true && parsed.host in setOf("standardebooks.org", "www.standardebooks.org")
	}.getOrDefault(false)

	companion object {
		const val ID = "standard-ebooks"
		const val FEED = "https://standardebooks.org/feeds/atom/new-releases"
	}
}
