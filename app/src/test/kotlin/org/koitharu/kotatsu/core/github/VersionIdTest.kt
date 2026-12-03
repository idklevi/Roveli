package org.koitharu.kotatsu.core.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.BuildConfig

class VersionIdTest {

	@Test
	fun testVersionIdParse() {
		val version = VersionId("2.0")
		assertEquals(version.major, 2)
		assertEquals(version.minor, 0)
		assertEquals(version.build, 0)
		assertEquals(version.variantType, "")
		assertEquals(version.variantNumber, 0)
	}

	@Test
	fun testVersionIdVariantParse() {
		val version = VersionId("2.0.1-b1")
		assertEquals(version.major, 2)
		assertEquals(version.minor, 0)
		assertEquals(version.build, 1)
		assertEquals(version.variantType, "b")
		assertEquals(version.variantNumber, 1)
		val version2 = VersionId("2.0.1-beta1")
		assertTrue(version < version2)
	}

	@Test
	fun testVersionIdCompare() {
		val version1 = VersionId("1.99.99")
		val version2 = VersionId("2.0.0")
		assertTrue(version1 < version2)
	}
	
	@Test
	fun testVersionIdVariantCompare() {
		val version1 = VersionId("2.0.1-a2")
		val version2 = VersionId("2.0.1-b1")
		assertTrue(version1 < version2)
	}

	@Test
	fun equalStableVersionsDoNotOfferAnUpdate() {
		val current = VersionId("1.0.0")
		val release = ReleaseVersion("1.0.0", VersionId("1.0.0"), isPrerelease = false)
		assertEquals(0, release.versionId.compareTo(current))
		assertNull(selectNewestRelease(listOf(release), current, allowUnstable = false))
	}

	@Test
	fun testCurrentVersion() {
		val expected = if (BuildConfig.VERSION_NAME == "1.0.0-preview.1") {
			VersionId(1, 0, 0, "preview", 1, listOf("preview", "1"))
		} else {
			VersionId("1.0.0")
		}
		assertEquals(expected, parseReleaseVersion(BuildConfig.VERSION_NAME))
	}
}
