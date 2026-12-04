package org.koitharu.kotatsu.novels

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.ReaderIntent
import org.koitharu.kotatsu.databinding.ActivityExternalEpubBinding
import org.koitharu.kotatsu.main.ui.MainActivity

@AndroidEntryPoint
class ExternalEpubActivity : AppCompatActivity() {

	private val model: ExternalEpubViewModel by viewModels()
	private var resultPresented = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val binding = ActivityExternalEpubBinding.inflate(layoutInflater)
		setContentView(binding.root)
		val uris = try {
			epubUris(intent)
		} catch (_: RuntimeException) {
			emptyList()
		}
		model.start(uris, intent.action == Intent.ACTION_SEND_MULTIPLE)
		lifecycleScope.launch {
			repeatOnLifecycle(Lifecycle.State.RESUMED) {
				model.state.collect { state ->
					when (state) {
						null -> Unit
						is ExternalEpubViewModel.State.Importing -> binding.status.text =
							getString(R.string.external_epub_import_progress, state.current, state.total)
						is ExternalEpubViewModel.State.Complete -> {
							binding.progress.isVisible = false
							if (!resultPresented) {
								resultPresented = true
								showResult(state)
							}
						}
					}
				}
			}
		}
	}

	private fun showResult(result: ExternalEpubViewModel.State.Complete) {
		val manga = result.book
		if (manga != null) {
			startActivity(ReaderIntent.Builder(this).manga(manga).build().intent)
			finish()
			return
		}
		val batch = result.batched && result.imported + result.skipped > 0
		val dialog = MaterialAlertDialogBuilder(this)
			.setTitle(R.string.external_epub_import_title)
			.setMessage(
				if (batch) getString(R.string.external_epub_import_summary, result.imported, result.skipped)
				else getString(R.string.external_epub_error),
			)
			.setPositiveButton(if (batch) R.string.external_epub_open_library else android.R.string.ok) { _, _ ->
				if (batch) {
					startActivity(Intent(this, MainActivity::class.java)
						.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
						.putExtra(MainActivity.EXTRA_OPEN_LOCAL, true))
				}
				finish()
			}
			.setOnCancelListener { finish() }
			.create()
		dialog.show()
	}

	private fun epubUris(intent: Intent): List<Uri> = when (intent.action) {
		Intent.ACTION_VIEW -> listOfNotNull(intent.data)
		Intent.ACTION_SEND -> listOfNotNull(
			IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
				?: intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri,
		)
		Intent.ACTION_SEND_MULTIPLE ->
			IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
				?: intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }
				.orEmpty()
		else -> emptyList()
	}
}
