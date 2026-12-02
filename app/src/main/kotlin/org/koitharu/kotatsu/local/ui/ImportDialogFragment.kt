package org.koitharu.kotatsu.local.ui

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.novels.NovelLibraryRepository
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.os.OpenDocumentTreeHelper
import org.koitharu.kotatsu.core.ui.AlertDialogFragment
import org.koitharu.kotatsu.core.util.ext.tryLaunch
import org.koitharu.kotatsu.databinding.DialogImportBinding
import org.koitharu.kotatsu.local.data.LocalStorageManager
import javax.inject.Inject

@AndroidEntryPoint
class ImportDialogFragment : AlertDialogFragment<DialogImportBinding>(), View.OnClickListener {

	@Inject
	lateinit var storageManager: LocalStorageManager

	@Inject
	lateinit var novels: NovelLibraryRepository

	private val epubPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
		if (uris.isNotEmpty()) runNovelImport {
			var imported = 0
			for (uri in uris.distinct()) {
				try {
					novels.importEpub(uri)
					imported++
				} catch (e: CancellationException) {
					throw e
				} catch (_: Exception) {
					// Continue with the other selected documents.
				}
			}
			imported to (uris.distinct().size - imported)
		}
	}
	private val importFileCall = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
		startImport(it)
	}
	private val importDirCall = OpenDocumentTreeHelper(this) {
		startImport(listOfNotNull(it))
	}

	override fun onCreateViewBinding(inflater: LayoutInflater, container: ViewGroup?): DialogImportBinding {
		return DialogImportBinding.inflate(inflater, container, false)
	}

	override fun onBuildDialog(builder: MaterialAlertDialogBuilder): MaterialAlertDialogBuilder {
		return super.onBuildDialog(builder)
			.setTitle(R.string._import)
			.setNegativeButton(android.R.string.cancel, null)
			.setCancelable(true)
	}

	override fun onViewBindingCreated(binding: DialogImportBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		binding.buttonDir.setOnClickListener(this)
		binding.buttonFile.setOnClickListener(this)
		binding.buttonEpub.setOnClickListener(this)
	}

	override fun onClick(v: View) {
		val res = when (v.id) {
			R.id.button_file -> importFileCall.tryLaunch(arrayOf("*/*"))
			R.id.button_dir -> importDirCall.tryLaunch(null)
			R.id.button_epub -> epubPicker.tryLaunch(arrayOf("application/epub+zip", "application/octet-stream"))
			else -> true
		}
		if (!res) {
			Toast.makeText(v.context, R.string.operation_not_supported, Toast.LENGTH_SHORT).show()
		}
	}

	private fun runNovelImport(import: suspend () -> Pair<Int, Int>) {
		val binding = viewBinding ?: return
		val buttons = listOf(binding.buttonFile, binding.buttonDir, binding.buttonEpub)
		buttons.forEach { it.isEnabled = false }
		isCancelable = false
		lifecycleScope.launch {
			try {
				val (imported, skipped) = import()
				if (!isAdded) return@launch
				Toast.makeText(requireContext(), getString(R.string.novel_backup_result, imported, skipped), Toast.LENGTH_LONG).show()
				dismiss()
			} catch (e: CancellationException) {
				throw e
			} catch (_: Exception) {
				context?.let { Toast.makeText(it, R.string.novel_import_failed, Toast.LENGTH_LONG).show() }
			} finally {
				buttons.forEach { it.isEnabled = true }
				isCancelable = true
			}
		}
	}

	private fun startImport(uris: Collection<Uri>) {
		if (uris.isEmpty()) {
			return
		}
		uris.forEach {
			storageManager.takePermissions(it)
		}
		val ctx = requireContext()
		val msg = if (ImportService.start(ctx, uris)) {
			R.string.import_will_start_soon
		} else {
			R.string.error_occurred
		}
		Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
		dismiss()
	}
}
