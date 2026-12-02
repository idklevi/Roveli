package org.koitharu.kotatsu.novels.catalog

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
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class StandardEbooksCatalogTest {

	@Test fun parsesPublicAtomMetadataCoverAndOfficialEpub() = runBlocking {
		val feed = """<?xml version="1.0" encoding="utf-8"?>
			<feed xmlns="http://www.w3.org/2005/Atom">
			  <entry>
			    <title>Pride and Prejudice</title>
			    <id>https://standardebooks.org/ebooks/jane-austen/pride-and-prejudice</id>
			    <author><name>Jane Austen</name></author>
			    <link rel="alternate" type="text/html" href="https://standardebooks.org/ebooks/jane-austen/pride-and-prejudice/" />
			    <link rel="http://opds-spec.org/acquisition/open-access" type="application/epub+zip" href="https://standardebooks.org/ebooks/jane-austen/pride-and-prejudice/downloads/pride-and-prejudice.epub" />
			    <link rel="http://opds-spec.org/image/thumbnail" type="image/jpeg" href="https://standardebooks.org/ebooks/jane-austen/pride-and-prejudice/downloads/cover.jpg" />
			  </entry>
			</feed>""".trimIndent()
		val client = OkHttpClient.Builder().addInterceptor { chain ->
			Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
				.body(feed.toResponseBody("application/atom+xml".toMediaType())).build()
		}.build()
		val provider = StandardEbooksCatalog(Provider { client })

		val book = provider.search("Jane Austen", "en").single()

		assertEquals("Pride and Prejudice", book.title)
		assertEquals("Jane Austen", book.author)
		assertEquals("en", book.language)
		assertEquals("https://standardebooks.org/ebooks/jane-austen/pride-and-prejudice/downloads/cover.jpg", book.coverUrl)
		assertTrue(book.downloadAuthorized)
		assertEquals("https://standardebooks.org/ebooks/jane-austen/pride-and-prejudice/", book.officialUrl)
		assertTrue(requireNotNull(book.epubUrl).endsWith("pride-and-prejudice.epub"))
		assertEquals("Standard Ebooks search covers only its 15 newest public releases.", provider.searchScopeNote)
	}
}
