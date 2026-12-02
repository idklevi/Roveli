package org.koitharu.kotatsu.novels.catalog

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class EbookHttpTest {
	@Test fun returnsSuccessfulResponseBody() = runBlocking {
		val client = fakeClient(200, "catalog")
		val request = Request.Builder().url("https://catalog.example/search").build()

		assertEquals("catalog", client.executeEbookRequest(request, "Test source"))
	}

	@Test fun reportsProviderAndHttpStatusForRejectedResponse() = runBlocking {
		val client = fakeClient(503, "unavailable")
		val request = Request.Builder().url("https://catalog.example/search").build()

		val error = assertThrows(IOException::class.java) {
			runBlocking { client.executeEbookRequest(request, "Test source") }
		}
		assertEquals("Test source search failed (HTTP 503)", error.message)
	}

	@Test fun followsRedirectOnlyWhenItStaysOnAuthorizedProvider() {
		var calls = 0
		val client = OkHttpClient.Builder().addInterceptor { chain ->
			calls++
			if (calls == 1) {
				Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("Found")
					.header("Location", "https://www.gutenberg.org/cache/book.epub").body("".toResponseBody()).build()
			} else {
				Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
					.body("epub".toResponseBody()).build()
			}
		}.build()
		val request = Request.Builder().url("https://www.gutenberg.org/ebooks/84.epub.images").build()

		client.executeAuthorizedEbookDownload(request, GutenbergCatalog.ID).use { assertEquals(200, it.code) }
		assertEquals(2, calls)
	}

	@Test fun rejectsRedirectOutsideAuthorizedProvider() {
		var calls = 0
		val client = OkHttpClient.Builder().addInterceptor { chain ->
			calls++
			Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(302).message("Found")
				.header("Location", "https://downloads.example/book.epub").body("".toResponseBody()).build()
		}.build()
		val request = Request.Builder().url("https://www.gutenberg.org/ebooks/84.epub.images").build()

		val error = assertThrows(IOException::class.java) {
			client.executeAuthorizedEbookDownload(request, GutenbergCatalog.ID)
		}
		assertEquals("Ebook download redirect left the authorized provider", error.message)
		assertEquals(1, calls)
	}

	@Test fun rejectsNonHttpsAndUnapprovedDownloadUrls() {
		assertTrue("https://www.gutenberg.org/ebooks/84.epub".isAuthorizedEbookUrl(GutenbergCatalog.ID))
		assertFalse("http://www.gutenberg.org/ebooks/84.epub".isAuthorizedEbookUrl(GutenbergCatalog.ID))
		assertFalse("https://downloads.example/84.epub".isAuthorizedEbookUrl(GutenbergCatalog.ID))
		assertFalse("https://www.gutenberg.org:444/84.epub".isAuthorizedEbookUrl(GutenbergCatalog.ID))
	}

	private fun fakeClient(status: Int, body: String) = OkHttpClient.Builder()
		.addInterceptor { chain ->
			Response.Builder()
				.request(chain.request())
				.protocol(Protocol.HTTP_1_1)
				.code(status)
				.message(if (status in 200..299) "OK" else "Service Unavailable")
				.body(body.toResponseBody("text/plain".toMediaType()))
				.build()
		}
		.build()
}
