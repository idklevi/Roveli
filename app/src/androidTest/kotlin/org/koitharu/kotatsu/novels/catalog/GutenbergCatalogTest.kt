package org.koitharu.kotatsu.novels.catalog

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import javax.inject.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GutenbergCatalogTest {

	@Test fun searchesTitleAuthorAndReturnsOnlyDirectEpubFormats() = runBlocking {
		var requestedQuery: String? = null
		val client = OkHttpClient.Builder().addInterceptor { chain ->
			requestedQuery = chain.request().url.queryParameter("search")
			val json = """{"count":2,"results":[
				{"id":84,"title":"Frankenstein","authors":[{"name":"Shelley, Mary Wollstonecraft"}],"languages":["en"],"formats":{"application/epub+zip":"https://www.gutenberg.org/ebooks/84.epub.images","image/jpeg":"https://www.gutenberg.org/cache/cover/84.jpg"}},
				{"id":999,"title":"No EPUB","authors":[],"languages":["en"],"formats":{"text/html":"https://www.gutenberg.org/ebooks/999.html"}}
			]}""".trimIndent()
			Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
				.body(json.toResponseBody("application/json".toMediaType())).build()
		}.build()

		val provider = GutenbergCatalog(Provider { client })
		val books = provider.search("Frankenstein Mary Shelley")

		assertEquals("Frankenstein Mary Shelley", requestedQuery)
		assertEquals(1, books.size)
		assertEquals(84, books.single().id)
		assertEquals("Shelley, Mary Wollstonecraft", books.single().author)
		assertTrue(requireNotNull(books.single().epubUrl).endsWith("84.epub.images"))
		assertEquals("https://www.gutenberg.org/cache/cover/84.jpg", books.single().coverUrl)
		assertEquals(setOf(EbookCapability.SEARCH, EbookCapability.TITLE, EbookCapability.AUTHOR, EbookCapability.LANGUAGE, EbookCapability.METADATA, EbookCapability.EPUB_DOWNLOAD, EbookCapability.COVER), provider.capabilities)
	}
}
