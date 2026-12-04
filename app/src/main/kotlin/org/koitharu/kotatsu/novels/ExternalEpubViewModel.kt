package org.koitharu.kotatsu.novels

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.parsers.model.Manga
import java.io.File
import javax.inject.Inject

@HiltViewModel
class ExternalEpubViewModel @Inject constructor(
	@ApplicationContext private val context: Context,
	private val novels: NovelLibraryRepository,
) : ViewModel() {

	sealed interface State {
		data class Importing(val current: Int, val total: Int) : State
		data class Complete(
			val book: Manga?,
			val imported: Int,
			val skipped: Int,
			val batched: Boolean,
		) : State
	}

	private val mutableState = MutableStateFlow<State?>(null)
	val state = mutableState.asStateFlow()

	fun start(uris: List<Uri>, batched: Boolean) {
		if (mutableState.value != null) return
		val inputs = uris.distinct()
		mutableState.value = State.Importing(1, inputs.size)
		viewModelScope.launch {
			var imported = 0
			var book: Manga? = null
			for ((index, uri) in inputs.withIndex()) {
				mutableState.value = State.Importing(index + 1, inputs.size)
				try {
					withContext(Dispatchers.IO) {
						require(isExternalUri(uri))
						val id = novels.importEpubBook(uri)
						if (!batched) book = novels.mangaForBookId(id)
					}
					imported++
				} catch (e: CancellationException) {
					throw e
				} catch (_: Exception) {
					// A missing grant, unavailable provider or invalid archive skips only this input.
				}
			}
			mutableState.value = State.Complete(book, imported, inputs.size - imported, batched)
		}
	}

	@Suppress("DEPRECATION")
	private fun isExternalUri(uri: Uri): Boolean = when (uri.scheme) {
		"content" -> {
			val authority = uri.authority.orEmpty().substringAfterLast('@')
			authority.isNotEmpty() &&
				authority != context.packageName &&
				!authority.startsWith("${context.packageName}.")
		}
		"file" -> {
			val path = uri.path.orEmpty()
			val sharedRoot = Environment.getExternalStorageDirectory().canonicalFile
			val file = File(path).canonicalFile
			val relative = file.relativeToOrNull(sharedRoot)?.invariantSeparatorsPath
			path.isNotEmpty() && uri.authority.isNullOrEmpty() && relative != null &&
				!relative.startsWith("../") && !relative.startsWith("Android/", ignoreCase = true) &&
				file.isFile
		}
		else -> false
	}
}
