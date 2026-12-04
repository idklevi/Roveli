package org.koitharu.kotatsu.core.github

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object RoveliReleaseConfig {
	const val RELEASES_API_URL = "https://api.github.com/repos/idklevi/Roveli/releases"
}

data class ReleaseAsset(
	val name: String,
	val contentType: String,
	val size: Long,
	val downloadUrl: String,
	val sha256: String?,
)

internal fun selectRoveliApkAsset(assets: List<ReleaseAsset>, tag: String): ReleaseAsset? {
	val versionedName = "Roveli-v${tag.removePrefix("v")}.apk"
	return sequenceOf(versionedName, "Roveli.apk")
		.mapNotNull { filename ->
			assets.firstOrNull { asset ->
				val url = asset.downloadUrl.toHttpUrlOrNull()
				asset.name == filename && asset.size > 0L &&
					url?.scheme == "https" && url.host == "github.com" &&
					url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
					url.encodedQuery == null && url.encodedFragment == null &&
					url.pathSegments == listOf("idklevi", "Roveli", "releases", "download", tag, filename)
			}
		}.firstOrNull()
}

data class ReleaseVersion(
	val versionName: String,
	val versionId: VersionId,
	val isPrerelease: Boolean,
)

fun selectNewestRelease(
	releases: List<ReleaseVersion>,
	current: VersionId,
	allowUnstable: Boolean,
	isLegacyVersion: Boolean = false,
): ReleaseVersion? = releases
	.asSequence()
	.filter { allowUnstable || (!it.isPrerelease && it.versionId.isStable) }
	.filter { it.versionId > if (isLegacyVersion) VersionId("0.0.0") else current }
	.maxByOrNull { it.versionId }
