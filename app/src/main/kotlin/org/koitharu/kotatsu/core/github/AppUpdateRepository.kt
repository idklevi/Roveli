package org.koitharu.kotatsu.core.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.util.await
import org.koitharu.kotatsu.parsers.util.parseJsonArray
import javax.inject.Inject
import javax.inject.Singleton

sealed interface UpdateCheckResult {
	data class Available(val version: AppVersion) : UpdateCheckResult
	data object Current : UpdateCheckResult
	data object NoPublicRelease : UpdateCheckResult
	data class Failed(val error: Throwable) : UpdateCheckResult
}

@Singleton
class AppUpdateRepository @Inject constructor(
	private val settings: AppSettings,
	@BaseHttpClient private val okHttp: OkHttpClient,
) {

	private val availableUpdate = MutableStateFlow<AppVersion?>(null)
	val isUpdateAvailable: Boolean get() = availableUpdate.value != null
	fun observeAvailableUpdate() = availableUpdate.asStateFlow()

	suspend fun getAvailableVersions(): List<AppVersion> {
		val request = Request.Builder().get().url("${RoveliReleaseConfig.RELEASES_API_URL}?page=1&per_page=20").build()
		val jsonArray = okHttp.newCall(request).await().parseJsonArray()
		val versions = RoveliReleaseResponseParser.parse(jsonArray)
		if (jsonArray.length() > 0 && versions.isEmpty()) {
			throw IllegalStateException("No release contains the expected ${RoveliReleaseConfig.APK_ASSET_NAME} asset")
		}
		return versions
	}

	suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
		if (!isUpdateSupported()) return@withContext UpdateCheckResult.Current
		try {
			val releases = getAvailableVersions()
			if (releases.isEmpty()) {
				availableUpdate.value = null
				return@withContext UpdateCheckResult.NoPublicRelease
			}
			val currentVersion = VersionId(BuildConfig.VERSION_NAME)
			val candidate = selectNewestRelease(
				releases.map { ReleaseVersion(it.name, it.versionId, it.isPrerelease) },
				currentVersion,
				settings.isUnstableUpdatesAllowed,
				BuildConfig.VERSION_CODE < ROVELI_VERSION_CODE_START,
			)
			availableUpdate.value = candidate?.let { target -> releases.firstOrNull { it.name == target.versionName } }
			availableUpdate.value?.let(UpdateCheckResult::Available) ?: UpdateCheckResult.Current
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			e.printStackTraceDebug()
			availableUpdate.value = null
			UpdateCheckResult.Failed(e)
		}
	}

	suspend fun fetchUpdate(): AppVersion? = when (val result = checkForUpdate()) {
		is UpdateCheckResult.Available -> result.version
		else -> null
	}

	fun isUpdateSupported(): Boolean = true

	private companion object {
		const val ROVELI_VERSION_CODE_START = 2050
	}

}
