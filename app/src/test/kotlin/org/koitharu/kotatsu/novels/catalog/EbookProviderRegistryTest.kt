package org.koitharu.kotatsu.novels.catalog

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.inject.Provider

class EbookProviderRegistryTest {
	@Test fun listsAllReferenceSourcesAndExposesOnlyWorkingAdaptersToSearch() {
		val clientProvider = Provider { OkHttpClient() }
		val gutenberg = GutenbergCatalog(clientProvider)
		val standard = StandardEbooksCatalog(clientProvider)
		val archive = InternetArchiveCatalog(clientProvider)
		val registry = EbookProviderRegistry(gutenberg, standard, archive)

		assertEquals(setOf(GutenbergCatalog.ID, InternetArchiveCatalog.ID, StandardEbooksCatalog.ID), registry.profiles.map { it.id }.toSet())
		assertEquals(3, registry.providers.size)
		assertEquals(ProviderMode.SEARCH_AND_DOWNLOAD, registry.profile(GutenbergCatalog.ID)?.mode)
		assertEquals(ProviderMode.SEARCH_AND_DOWNLOAD, registry.profile(StandardEbooksCatalog.ID)?.mode)
		assertEquals(ProviderMode.SEARCH_ONLY, registry.profile(InternetArchiveCatalog.ID)?.mode)
		assertNull(registry.get("annas-archive"))
		assertNull(registry.profile("annas-archive"))
		assertTrue(registry.get(InternetArchiveCatalog.ID)?.capabilities?.contains(EbookCapability.OFFICIAL_ACCESS) == true)
	}
}
