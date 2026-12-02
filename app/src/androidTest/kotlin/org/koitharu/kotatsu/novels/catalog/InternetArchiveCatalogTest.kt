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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InternetArchiveCatalogTest {

	@Test fun returnsMetadataAndOfficialItemLinkWithoutDownloadAuthorization() = runBlocking {
		var requestedQuery: String? = null
		val json = """{"response":{"docs":[{"identifier":"pride-and-prejudice","title":"Pride and Prejudice","creator":["Jane Austen"],"language":["eng"],"date":"1813","description":"A novel","format":["EPUB","PDF"]}]}}"""
		val client = OkHttpClient.Builder().addInterceptor { chain ->
			requestedQuery = chain.request().url.queryParameter("q")
			Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
				.body(json.toResponseBody("application/json".toMediaType())).build()
		}.build()
		val provider = InternetArchiveCatalog(Provider { client })

		val book = provider.search("Pride", "eng").single()

		assertTrue(requireNotNull(requestedQuery).contains("title:(Pride)"))
		assertEquals("Pride and Prejudice", book.title)
		assertEquals("Jane Austen", book.author)
		assertEquals("eng", book.language)
		assertEquals("https://archive.org/services/img/pride-and-prejudice", book.coverUrl)
		assertEquals("https://archive.org/details/pride-and-prejudice", book.officialUrl)
		assertEquals(setOf("EPUB", "PDF"), book.formats)
		assertFalse(book.downloadAuthorized)
		assertNull(book.epubUrl)
	}
}
