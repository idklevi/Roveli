package org.koitharu.kotatsu.novels.catalog

import android.content.Context
import android.net.Uri
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koitharu.kotatsu.core.network.MangaHttpClient
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.novels.NovelLibraryRepository
import org.koitharu.kotatsu.novels.EpubParser
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

@HiltWorker
class EbookDownloadWorker @AssistedInject constructor(
	@Assisted context: Context,
	@Assisted params: WorkerParameters,
	@MangaHttpClient private val client: OkHttpClient,
	private val novels: NovelLibraryRepository,
) : CoroutineWorker(context, params) {

	override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
		val url = inputData.getString(KEY_URL) ?: return@withContext Result.failure()
		val bookId = inputData.getInt(KEY_BOOK_ID, -1)
		val providerId = inputData.getString(KEY_PROVIDER_ID) ?: GutenbergCatalog.ID
		if (bookId < 1 || !url.isAuthorizedEbookUrl(providerId)) {
			return@withContext Result.failure()
		}
		val temp = File(applicationContext.cacheDir, "${providerId.hashCode()}-$bookId.epub.part")
		var preservePartial = false
		try {
			val offset = temp.length()
			val requestBuilder = Request.Builder().url(url).header("User-Agent", "Roveli/${BuildConfig.VERSION_NAME} (ebook catalog)")
			if (offset > 0) requestBuilder.header("Range", "bytes=$offset-")
			val request = requestBuilder.build()
			client.executeAuthorizedEbookDownload(request, providerId).use { response ->
				if (!response.isSuccessful) {
					preservePartial = runAttemptCount < MAX_RETRIES
					return@withContext if (preservePartial) Result.retry() else Result.failure()
				}
				val body = response.body ?: return@withContext Result.failure()
				val length = body.contentLength()
				val append = offset > 0 && response.code == 206
				if (!append && temp.exists()) temp.delete()
				val base = if (append) offset else 0L
				if (length > 0 && base + length > MAX_BYTES) return@withContext Result.failure()
				var written = base
				var reported = base
				body.byteStream().use { input -> FileOutputStream(temp, append).buffered().use { output ->
					val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
					while (true) {
						currentCoroutineContext().ensureActive()
						val count = input.read(buffer)
						if (count < 0) break
						written += count
						if (written > MAX_BYTES) return@withContext Result.failure()
						output.write(buffer, 0, count)
						if (written - reported >= PROGRESS_INTERVAL) {
							reported = written
							setProgress(Data.Builder().putLong("bytes", written).putLong("total", if (length > 0) base + length else -1L).build())
						}
					}
				} }
			}
			if (temp.length() < 100 || !ZipFile(temp).use { zip ->
				val mimetype = zip.getEntry("mimetype")
				mimetype != null && mimetype.size == EPUB_MIMETYPE.length.toLong() &&
					zip.getInputStream(mimetype).use { it.readBytes().toString(Charsets.UTF_8) } == EPUB_MIMETYPE &&
					zip.getEntry("META-INF/container.xml") != null && runCatching { EpubParser.parse(zip) }.isSuccess
			}) return@withContext Result.failure()
			val digest = java.security.MessageDigest.getInstance("SHA-256").digest(temp.readBytes()).joinToString("") { "%02x".format(it) }
			val item = novels.importEpubBook(Uri.fromFile(temp), inputData.getString(KEY_PROVIDER_ID), url)
			Result.success(Data.Builder().putString(KEY_IMPORTED_ID, item).putString(KEY_SHA256, digest).build())
		} catch (error: java.io.IOException) {
			preservePartial = runAttemptCount < MAX_RETRIES
			if (preservePartial) Result.retry() else Result.failure()
		} catch (cancelled: kotlinx.coroutines.CancellationException) {
			preservePartial = true
			throw cancelled
		} catch (_: Exception) {
			Result.failure()
		} finally {
			if (!preservePartial) temp.delete()
		}
	}

	companion object {
		const val KEY_URL = "epub_url"
		const val KEY_BOOK_ID = "ebook_book_id"
		const val KEY_PROVIDER_ID = "ebook_provider_id"
		const val KEY_SHA256 = "ebook_sha256"
		const val MAX_RETRIES = 3
		const val KEY_IMPORTED_ID = "imported_book_id"
		const val MAX_BYTES = 200L * 1024 * 1024
		private const val PROGRESS_INTERVAL = 512L * 1024
		private const val EPUB_MIMETYPE = "application/epub+zip"
	}
}

internal fun OkHttpClient.executeAuthorizedEbookDownload(initialRequest: Request, providerId: String): Response {
	val redirectClient = newBuilder().followRedirects(false).followSslRedirects(false).build()
	var request = initialRequest
	repeat(MAX_REDIRECTS + 1) { redirectCount ->
		val response = redirectClient.newCall(request).execute()
		if (response.code !in REDIRECT_CODES) return response
		val location = response.header("Location")
		response.close()
		if (redirectCount == MAX_REDIRECTS || location == null) throw java.io.IOException("Invalid ebook download redirect")
		val target = request.url.resolve(location)?.toString()
			?.takeIf { it.isAuthorizedEbookUrl(providerId) }
			?: throw java.io.IOException("Ebook download redirect left the authorized provider")
		request = request.newBuilder().url(target).build()
	}
	throw java.io.IOException("Too many ebook download redirects")
}

private const val MAX_REDIRECTS = 5
private val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)

internal fun String.isAuthorizedEbookUrl(providerId: String): Boolean = toHttpUrlOrNull()?.let { url ->
	if (!url.isHttps || url.port != 443) return@let false
	when (providerId) {
		GutenbergCatalog.ID -> url.host in setOf("www.gutenberg.org", "gutenberg.org")
		StandardEbooksCatalog.ID -> url.host in setOf("standardebooks.org", "www.standardebooks.org")
		else -> false
	}
} == true
