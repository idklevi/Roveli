package org.koitharu.kotatsu.novels.catalog

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Bounded, cancellable HTTP for ebook catalogs. Avoids the app-wide 60s read-only deadline. */
internal suspend fun OkHttpClient.executeEbookRequest(request: Request, source: String): String =
	suspendCancellableCoroutine { continuation ->
		val call = newBuilder()
			.connectTimeout(10, TimeUnit.SECONDS)
			.readTimeout(15, TimeUnit.SECONDS)
			.callTimeout(30, TimeUnit.SECONDS)
			.build()
			.newCall(request)
		continuation.invokeOnCancellation { call.cancel() }
		call.enqueue(object : Callback {
			override fun onFailure(call: Call, e: IOException) {
				if (continuation.isActive) continuation.resumeWithException(e)
			}

			override fun onResponse(call: Call, response: Response) {
				try {
					response.use {
						if (!it.isSuccessful) throw IOException("$source search failed (HTTP ${it.code})")
						val body = it.body?.string() ?: throw IOException("$source returned an empty response")
						if (continuation.isActive) continuation.resume(body)
					}
				} catch (e: Exception) {
					if (continuation.isActive) continuation.resumeWithException(e)
				}
			}
		})
	}
