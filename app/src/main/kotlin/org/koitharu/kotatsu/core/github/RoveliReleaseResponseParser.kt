package org.koitharu.kotatsu.core.github

import org.json.JSONArray

internal object RoveliReleaseResponseParser {

	fun parse(releases: JSONArray): List<AppVersion> = buildList {
		for (i in 0 until releases.length()) {
			val release = releases.optJSONObject(i) ?: continue
			if (release.optBoolean("draft")) continue
			val tag = release.optString("tag_name")
			val versionName = tag.removePrefix("v")
			val versionId = parseReleaseVersion(tag) ?: continue
			val asset = release.optJSONArray("assets")?.toReleaseAssets()
				?.let { selectRoveliApkAsset(it, tag) } ?: continue
			add(
				AppVersion(
					id = release.optLong("id"),
					url = release.optString("html_url"),
					name = versionName,
					apkSize = asset.size,
					apkUrl = asset.downloadUrl,
					description = release.optString("body"),
					apkSha256 = asset.sha256,
					isPrerelease = release.optBoolean("prerelease") || !versionId.isStable,
				),
			)
		}
	}

	private fun JSONArray.toReleaseAssets(): List<ReleaseAsset> = buildList {
		for (i in 0 until length()) {
			val asset = optJSONObject(i) ?: continue
			val digest = asset.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")
			add(
				ReleaseAsset(
					name = asset.optString("name"),
					contentType = asset.optString("content_type"),
					size = asset.optLong("size"),
					downloadUrl = asset.optString("browser_download_url"),
					sha256 = digest,
				),
			)
		}
	}
}
