package org.koitharu.kotatsu.core.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray

class RoveliReleasePolicyTest {

	@Test
	fun usesRoveliReleasesEndpointAndExactAssetName() {
		assertEquals("https://api.github.com/repos/idklevi/Roveli/releases", RoveliReleaseConfig.RELEASES_API_URL)
		val selected = selectRoveliApkAsset(
			listOf(
				ReleaseAsset("unrelated.apk", "application/vnd.android.package-archive", 10, "https://github.com/idklevi/Roveli/releases/download/v1.0.1/unrelated.apk", null),
				ReleaseAsset("Roveli.apk", "application/octet-stream", 0, "https://github.com/idklevi/Roveli/releases/download/v1.0.1/Roveli.apk", null),
				ReleaseAsset("Roveli.apk", "application/octet-stream", 100, "https://github.com/idklevi/Roveli/releases/download/v1.0.1/Roveli.apk", "a".repeat(64)),
				ReleaseAsset("Roveli.apk", "application/octet-stream", 100, "https://evil.example/Roveli.apk", null),
				ReleaseAsset("Roveli.apk", "application/octet-stream", 100, "https://github.com:444/idklevi/Roveli/releases/download/v1.0.1/Roveli.apk", null),
				ReleaseAsset("Roveli.apk", "application/octet-stream", 100, "https://evil.example@github.com/idklevi/Roveli/releases/download/v1.0.1/Roveli.apk", null),
			),
			"v1.0.1",
		)
		assertEquals("https://github.com/idklevi/Roveli/releases/download/v1.0.1/Roveli.apk", selected?.downloadUrl)
	}

	@Test
	fun prefersVersionedAssetAndRejectsAnotherTagsDownload() {
		val release = JSONArray(
			"""
			[{"tag_name":"v1.0.0","assets":[
			  {"name":"Roveli.apk","size":100,"browser_download_url":"https://github.com/idklevi/Roveli/releases/download/v1.0.0/Roveli.apk"},
			  {"name":"Roveli-v1.0.0.apk","size":99,"browser_download_url":"https://github.com/idklevi/Roveli/releases/download/v1.0.1/Roveli-v1.0.0.apk"},
			  {"name":"Roveli-v1.0.0.apk","size":101,"browser_download_url":"https://github.com/idklevi/Roveli/releases/download/v1.0.0/Roveli-v1.0.0.apk"}
			]}]
			""".trimIndent(),
		)
		val version = RoveliReleaseResponseParser.parse(release).single()
		assertEquals(101L, version.apkSize)
		assertTrue(version.apkUrl.endsWith("/v1.0.0/Roveli-v1.0.0.apk"))
	}

	@Test
	fun parsesMockedGitHubReleasesAndRejectsWrongAssetsDraftsAndMalformedTags() {
		assertTrue(RoveliReleaseResponseParser.parse(JSONArray("[]")).isEmpty())
		val response = JSONArray(
			"""
			[
			  {"id":1,"tag_name":"v1.2.0-rc.1","html_url":"https://github.com/idklevi/Roveli/releases/tag/v1.2.0-rc.1","draft":false,"prerelease":true,"body":"Preview","assets":[{"name":"Roveli.apk","content_type":"application/vnd.android.package-archive","size":120,"browser_download_url":"https://github.com/idklevi/Roveli/releases/download/v1.2.0-rc.1/Roveli.apk","digest":"sha256:${"a".repeat(64)}"}]},
			  {"id":2,"tag_name":"v1.1.0","html_url":"https://github.com/idklevi/Roveli/releases/tag/v1.1.0","draft":false,"prerelease":false,"body":"Stable","assets":[{"name":"Kotatsu.apk","content_type":"application/vnd.android.package-archive","size":120,"browser_download_url":"https://github.com/idklevi/Roveli/releases/download/v1.1.0/Kotatsu.apk"}]},
			  {"id":3,"tag_name":"v1.2.0","html_url":"https://github.com/idklevi/Roveli/releases/tag/v1.2.0","draft":true,"prerelease":false,"assets":[{"name":"Roveli.apk","size":200,"browser_download_url":"https://github.com/idklevi/Roveli/releases/download/v1.2.0/Roveli.apk"}]},
			  {"id":4,"tag_name":"not-a-version","draft":false,"prerelease":false,"assets":[{"name":"Roveli.apk","size":200,"browser_download_url":"https://github.com/idklevi/Roveli/releases/download/bad/Roveli.apk"}]}
			]
			""".trimIndent(),
		)

		val releases = RoveliReleaseResponseParser.parse(response)

		assertEquals(1, releases.size)
		assertEquals("1.2.0-rc.1", releases.single().name)
		assertEquals("https://github.com/idklevi/Roveli/releases/download/v1.2.0-rc.1/Roveli.apk", releases.single().apkUrl)
		assertEquals("Preview", releases.single().description)
		assertTrue(releases.single().isPrerelease)
		assertEquals("a".repeat(64), releases.single().apkSha256)
	}

	@Test
	fun semanticVersionsCompareNumericPartsAndPrereleases() {
		assertTrue(VersionId("1.0.1") > VersionId("1.0.0"))
		assertTrue(VersionId("1.10.0") > VersionId("1.9.0"))
		assertTrue(VersionId("2.0.0") > VersionId("1.9.9"))
		assertTrue(VersionId("1.0.0-rc.2") < VersionId("1.0.0-rc.10"))
		assertTrue(VersionId("1.0.0-rc.10") < VersionId("1.0.0"))
		assertEquals(VersionId("1.0.0+build.1"), VersionId("1.0.0+build.2"))
	}

	@Test
	fun invalidAndMalformedReleaseTagsAreRejected() {
		assertEquals(VersionId("1.0.0"), parseReleaseVersion("v1.0.0"))
		assertNull(parseReleaseVersion("1.0.0.1"))
		assertNull(parseReleaseVersion("Roveli 1.0.0"))
	}

	@Test
	fun stableUsersOnlySeeNewStableReleaseUnlessUnstableEnabled() {
		val current = VersionId("1.0.0")
		val candidates = listOf(
			ReleaseVersion("1.1.0-beta.1", VersionId("1.1.0-beta.1"), isPrerelease = true),
			ReleaseVersion("1.0.1", VersionId("1.0.1"), isPrerelease = false),
		)
		assertEquals("1.0.1", selectNewestRelease(candidates, current, allowUnstable = false)?.versionName)
		assertEquals("1.1.0-beta.1", selectNewestRelease(candidates, current, allowUnstable = true)?.versionName)
		assertNull(selectNewestRelease(candidates, VersionId("1.1.0"), allowUnstable = true))
	}

	@Test
	fun inheritedVersionNameDoesNotBlockFirstRoveliRelease() {
		val first = ReleaseVersion("1.0.0", VersionId("1.0.0"), isPrerelease = false)
		assertFalse(VersionId("9.8.7") < first.versionId)
		assertEquals("1.0.0", selectNewestRelease(listOf(first), VersionId("9.8.7"), false, isLegacyVersion = true)?.versionName)
	}
}
