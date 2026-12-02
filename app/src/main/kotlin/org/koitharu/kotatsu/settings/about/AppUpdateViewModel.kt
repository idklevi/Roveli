package org.koitharu.kotatsu.settings.about

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.github.AppUpdateRepository
import org.koitharu.kotatsu.core.github.AppVersion
import org.koitharu.kotatsu.core.github.RoveliReleaseConfig
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.requireValue
import javax.inject.Inject
import java.io.File
import java.security.MessageDigest

@HiltViewModel
class AppUpdateViewModel @Inject constructor(
	private val repository: AppUpdateRepository,
	@ApplicationContext private val context: Context,
) : BaseViewModel() {

	val nextVersion = repository.observeAvailableUpdate()
	val downloadProgress = MutableStateFlow(-1f)
	val downloadState = MutableStateFlow(DownloadManager.STATUS_PENDING)
	val installIntent = MutableStateFlow<Intent?>(null)
	val onDownloadDone = MutableEventFlow<Intent>()

	private val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
	private val appName = context.getString(R.string.app_name)

	init {
		if (nextVersion.value == null) {
			launchLoadingJob(Dispatchers.Default) {
				repository.fetchUpdate()
			}
		}
	}

	fun startDownload() {
		launchLoadingJob(Dispatchers.Default) {
			val version = nextVersion.requireValue()
			val url = version.apkUrl.toUri()
			val request = DownloadManager.Request(url)
				.setTitle("$appName v${version.name}")
				.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, RoveliReleaseConfig.APK_ASSET_NAME)
				.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
				.setMimeType("application/vnd.android.package-archive")
			val downloadId = downloadManager.enqueue(request)
			observeDownload(downloadId)
		}
	}

	fun onDownloadComplete(intent: Intent) {
		launchLoadingJob(Dispatchers.Default) {
			val downloadId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, 0L)
			if (downloadId == 0L) {
				return@launchLoadingJob
			}
			val query = DownloadManager.Query().setFilterById(downloadId)
			val downloadSucceeded = downloadManager.query(query).use { cursor ->
				cursor.moveToFirst() && cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
			}
			if (!downloadSucceeded) throw IllegalStateException("Roveli APK download did not complete")
			val version = nextVersion.requireValue()
			val apkUri = downloadManager.getUriForDownloadedFile(downloadId)
				?: throw IllegalStateException("Downloaded Roveli APK is unavailable")
			UpdateApkVerifier.verify(context, apkUri, version)
			@Suppress("DEPRECATION")
			val installerIntent = Intent(Intent.ACTION_INSTALL_PACKAGE)
			installerIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
			installerIntent.setDataAndType(
				apkUri,
				downloadManager.getMimeTypeForDownloadedFile(downloadId),
			)
			installerIntent.putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
			installIntent.value = installerIntent
			onDownloadDone.call(installerIntent)
		}
	}

	private suspend fun observeDownload(id: Long) {
		val query = DownloadManager.Query()
		query.setFilterById(id)
		while (currentCoroutineContext().isActive) {
			downloadManager.query(query).use { cursor ->
				if (cursor.moveToFirst()) {
					val bytesDownloaded = cursor.getLong(
						cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR),
					)
					val bytesTotal = cursor.getLong(
						cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES),
					)
				downloadProgress.value = if (bytesTotal > 0L) bytesDownloaded.toFloat() / bytesTotal else -1f
					val state = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
					downloadState.value = state
					if (state == DownloadManager.STATUS_SUCCESSFUL || state == DownloadManager.STATUS_FAILED) {
						return
					}
				}
			}
			delay(100)
		}
	}
}

internal object UpdateApkVerifier {

	fun verify(context: Context, uri: Uri, expected: AppVersion) {
		val file = File(context.cacheDir, "roveli-update-verify.apk")
		try {
			val digest = MessageDigest.getInstance("SHA-256")
			var size = 0L
			context.contentResolver.openInputStream(uri).use { input ->
				requireNotNull(input) { "Could not read downloaded Roveli APK" }
				file.outputStream().use { output ->
					val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
					while (true) {
						val count = input.read(buffer)
						if (count < 0) break
						digest.update(buffer, 0, count)
						output.write(buffer, 0, count)
						size += count
					}
				}
			}
			require(size == expected.apkSize) { "Downloaded Roveli APK size does not match the release asset" }
			val actualDigest = digest.digest().joinToString("") { "%02x".format(it) }
			expected.apkSha256?.let { require(actualDigest.equals(it, ignoreCase = true)) { "Downloaded Roveli APK checksum does not match" } }
			val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
			val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
				requireNotNull(archive) { "Downloaded file is not a valid APK" }
			require(archive.packageName == context.packageName) { "Downloaded APK belongs to a different application" }
			require(archive.versionName?.removePrefix("v") == expected.name) { "Downloaded APK version does not match the selected release" }
			val installed = context.packageManager.getPackageInfo(context.packageName, flags)
			require(PackageInfoCompat.getLongVersionCode(archive) > PackageInfoCompat.getLongVersionCode(installed)) {
				"Downloaded APK version code is not newer than the installed Roveli version"
			}
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
				require((archive.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) <= Build.VERSION.SDK_INT) {
					"Downloaded APK requires a newer Android version"
				}
			}
			require(signingCertificateDigests(archive).intersect(signingCertificateDigests(installed)).isNotEmpty()) {
				"Downloaded APK signing certificate does not match this Roveli installation"
			}
		} finally {
			file.delete()
		}
	}

	private fun signingCertificateDigests(info: PackageInfo): Set<String> {
		val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
			info.signingInfo?.apkContentsSigners?.toList().orEmpty()
		} else {
			@Suppress("DEPRECATION")
			info.signatures?.toList().orEmpty()
		}
		return signatures.mapTo(mutableSetOf()) {
			MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
		}
	}
}
