package org.koitharu.kotatsu.novels.catalog

import javax.inject.Inject
import javax.inject.Singleton

enum class EbookCapability { SEARCH, TITLE, AUTHOR, ISBN, LANGUAGE, PAGINATION, METADATA, COVER, EPUB_DOWNLOAD, OFFICIAL_ACCESS }

enum class ProviderMode { SEARCH_AND_DOWNLOAD, SEARCH_ONLY, AUTHENTICATED_EXTERNAL, EXTERNAL_DISCOVERY, TEMPORARILY_UNAVAILABLE, UNAVAILABLE }

data class EbookProviderProfile(
	val id: String,
	val displayName: String,
	val mode: ProviderMode,
	val homepage: String?,
	val explanation: String,
)

data class EbookRecord(
	val id: Int,
	val title: String,
	val author: String,
	val language: String,
	val coverUrl: String?,
	val epubUrl: String?,
	val providerId: String = GutenbergCatalog.ID,
	val providerName: String = GutenbergCatalog.PROVIDER,
	val officialUrl: String? = epubUrl,
	val description: String? = null,
	val publicationYear: Int? = null,
	val fileSize: Long? = null,
	val formats: Set<String> = setOf("EPUB"),
	val downloadAuthorized: Boolean = epubUrl != null,
)

interface EbookProvider {
	val id: String
	val displayName: String
	val capabilities: Set<EbookCapability>
	val searchScopeNote: String? get() = null
	suspend fun search(query: String, language: String? = null): List<EbookRecord>
}

@Singleton
class EbookProviderRegistry @Inject constructor(
	gutenberg: GutenbergCatalog,
	standardEbooks: StandardEbooksCatalog,
	internetArchive: InternetArchiveCatalog,
) {
	val providers: List<EbookProvider> = listOf(gutenberg, standardEbooks, internetArchive)
	private val providersById = providers.associateBy(EbookProvider::id)
	val profiles: List<EbookProviderProfile> = listOf(
		EbookProviderProfile(GutenbergCatalog.ID, GutenbergCatalog.PROVIDER, ProviderMode.SEARCH_AND_DOWNLOAD, "https://www.gutenberg.org/", "Gutendex search and public-domain EPUB download are enabled."),
		EbookProviderProfile(StandardEbooksCatalog.ID, standardEbooks.displayName, ProviderMode.SEARCH_AND_DOWNLOAD, "https://standardebooks.org/", "Search uses the public new-release feed; direct public-domain EPUBs download."),
		EbookProviderProfile(InternetArchiveCatalog.ID, internetArchive.displayName, ProviderMode.SEARCH_ONLY, "https://archive.org/", "Metadata and official item links only. Borrowing and download rights vary by item."),
	)

	fun get(id: String): EbookProvider? = providersById[id]
	fun profile(id: String): EbookProviderProfile? = profiles.firstOrNull { it.id == id }
}
