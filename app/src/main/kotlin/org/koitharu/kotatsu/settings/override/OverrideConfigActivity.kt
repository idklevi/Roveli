package org.koitharu.kotatsu.settings.override

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.activity.result.ActivityResultCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.text.HtmlCompat
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.filterNotNull
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.alternatives.ui.covers.AlternativeCoversActivity
import org.koitharu.kotatsu.core.ui.model.MangaOverride
import org.koitharu.kotatsu.core.util.ext.consumeAll
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.tryLaunch
import org.koitharu.kotatsu.databinding.ActivityOverrideEditBinding
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.ifNullOrEmpty

@AndroidEntryPoint
class OverrideConfigActivity : BaseActivity<ActivityOverrideEditBinding>(), View.OnClickListener,
	ActivityResultCallback<Uri?> {

	private val viewModel: OverrideConfigViewModel by viewModels()

	private val pickCoverFileLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument(), this)
	private val pickAlternativeCoverLauncher = registerForActivityResult(AlternativeCoversActivity.Contract()) { url ->
		if (url != null) {
			viewModel.updateCover(url)
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityOverrideEditBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = true)
		viewBinding.buttonDone.setOnClickListener(this)
		viewBinding.buttonPickFile.setOnClickListener(this)
		viewBinding.buttonPickAlternative.setOnClickListener(this)
		viewBinding.buttonResetCover.setOnClickListener(this)
		viewBinding.layoutName.setEndIconOnClickListener { viewBinding.editName.text?.clear() }
		viewBinding.layoutAuthor.setEndIconOnClickListener {
			viewBinding.editAuthor.setText(viewModel.data.value?.first?.authors?.joinToString(", ").orEmpty())
		}
		viewBinding.layoutDescription.setEndIconOnClickListener {
			viewBinding.editDescription.setText(viewModel.data.value?.first?.description?.let {
				HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_COMPACT).toString()
			}.orEmpty())
		}
		viewModel.data.filterNotNull().observe(this, ::onDataChanged)
		viewModel.seriesFields.filterNotNull().observe(this) { fields ->
			viewBinding.layoutSeries.isVisible = true
			viewBinding.layoutSeriesVolume.isVisible = true
			if (savedInstanceState == null) {
				viewBinding.editSeries.setText(fields.name)
				viewBinding.editSeriesVolume.setText(fields.volume?.let {
					java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()
				})
			}
			viewBinding.layoutSeries.setEndIconOnClickListener {
				val choices = fields.names + getString(R.string.series_remove_book)
				MaterialAlertDialogBuilder(this).setTitle(R.string.novel_series)
					.setItems(choices.toTypedArray()) { _, selected ->
						val next = fields.names.getOrNull(selected)
						if (!next.equals(viewBinding.editSeries.text?.toString(), ignoreCase = true)) {
							viewBinding.editSeriesVolume.text?.clear()
						}
						viewBinding.editSeries.setText(next)
					}.setNegativeButton(android.R.string.cancel, null).show()
			}
		}
		viewModel.onSaved.observeEvent(this) { onDataSaved() }
		viewModel.isLoading.observe(this, ::onLoadingStateChanged)
		viewModel.onError.observeEvent(this, ::onError)
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val typeMask = WindowInsetsCompat.Type.systemBars()
		val barsInsets = insets.getInsets(typeMask)
		viewBinding.root.setPadding(
			barsInsets.left,
			barsInsets.top,
			barsInsets.right,
			barsInsets.bottom,
		)
		return insets.consumeAll(typeMask)
	}

	override fun onActivityResult(result: Uri?) {
		if (result != null) {
			if (result.host?.startsWith(packageName) != true) {
				contentResolver.takePersistableUriPermission(result, Intent.FLAG_GRANT_READ_URI_PERMISSION)
			}
			viewModel.updateCover(result.toString())
		}
	}

	override fun onClick(v: View) {
		when (v.id) {
			R.id.button_done -> save()

			R.id.button_reset_cover -> viewModel.updateCover(null)
			R.id.button_pick_file -> {
				if (!pickCoverFileLauncher.tryLaunch(arrayOf("image/*"))) {
					Snackbar.make(
						viewBinding.imageViewCover,
						R.string.operation_not_supported,
						Snackbar.LENGTH_SHORT,
					).show()
				}
			}

			R.id.button_pick_alternative -> {
				viewModel.data.value?.first?.let(pickAlternativeCoverLauncher::launch)
			}
		}
	}

	private fun save() {
		val series = viewBinding.editSeries.text?.toString()?.trim()?.takeIf(String::isNotEmpty)
		val raw = viewBinding.editSeriesVolume.text?.toString()?.trim().orEmpty()
		val volume = raw.replace(',', '.').toDoubleOrNull()
		if (series != null && raw.isNotEmpty() && (volume == null || !volume.isFinite() || volume < 0)) {
			viewBinding.layoutSeriesVolume.error = getString(R.string.series_invalid_volume)
			return
		}
		viewBinding.layoutSeriesVolume.error = null
		viewModel.save(
			viewBinding.editName.text?.toString()?.trim(),
			viewBinding.editAuthor.text?.toString()?.trim(),
			viewBinding.editDescription.text?.toString(),
			series,
			volume.takeIf { series != null },
		)
	}

	private fun onDataChanged(data: Pair<Manga, MangaOverride>) {
		val (manga, override) = data
		viewBinding.imageViewCover.setImageAsync(override.coverUrl.ifNullOrEmpty { manga.coverUrl }, manga)
		viewBinding.layoutName.placeholderText = manga.title
		if (viewBinding.editName.tag == null) {
			viewBinding.editName.setText(override.title)
			viewBinding.editName.tag = override.title
		}
		if (viewBinding.editAuthor.tag == null) {
			viewBinding.editAuthor.setText(override.author ?: manga.authors.joinToString(", "))
			viewBinding.editAuthor.tag = true
		}
		if (viewBinding.editDescription.tag == null) {
			viewBinding.editDescription.setText(override.description ?: manga.description?.let {
				HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_COMPACT).toString()
			}.orEmpty())
			viewBinding.editDescription.tag = true
		}
		viewBinding.buttonResetCover.isEnabled = !override.coverUrl.isNullOrEmpty()
	}

	private fun onError(e: Throwable) {
		viewBinding.textViewError.text = e.getDisplayMessage(resources)
		viewBinding.textViewError.isVisible = true
	}

	private fun onLoadingStateChanged(isLoading: Boolean) {
		viewBinding.buttonDone.isEnabled = !isLoading
		viewBinding.editName.isEnabled = !isLoading
		viewBinding.editAuthor.isEnabled = !isLoading
		viewBinding.editDescription.isEnabled = !isLoading
		viewBinding.layoutSeries.isEnabled = !isLoading
		viewBinding.layoutSeriesVolume.isEnabled = !isLoading
		if (isLoading) {
			viewBinding.textViewError.isVisible = false
		}
	}

	private fun onDataSaved() {
		setResult(RESULT_OK)
		finish()
	}
}
