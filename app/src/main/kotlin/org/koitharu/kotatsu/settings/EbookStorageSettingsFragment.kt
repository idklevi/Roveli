package org.koitharu.kotatsu.settings

import android.os.Bundle
import android.view.View
import androidx.fragment.app.viewModels
import androidx.preference.Preference
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BasePreferenceFragment
import org.koitharu.kotatsu.core.util.FileSize
import org.koitharu.kotatsu.core.util.ext.viewLifecycleScope
import org.koitharu.kotatsu.novels.NovelLibraryRepository
import javax.inject.Inject

@AndroidEntryPoint
class EbookStorageSettingsFragment : BasePreferenceFragment(R.string.ebook_storage_location) {

	private val viewModel by viewModels<StorageUsageViewModel>()
	@Inject lateinit var novels: NovelLibraryRepository

	override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
		addPreferencesFromResource(R.xml.pref_ebook_storage)
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		findPreference<Preference>("manage_stored_books")?.let { preference ->
			viewLifecycleScope.launch {
				viewModel.storageUsage.collect { usage ->
					preference.summary = usage?.let {
						getString(R.string.stored_books_count_size, it.storedBookCount,
							FileSize.BYTES.format(requireContext(), it.ebooks.bytes))
					} ?: getString(R.string.computing_)
				}
			}
		}
		findPreference<Preference>("ebook_storage_location_info")?.let { preference ->
			viewLifecycleScope.launch {
				val path = withContext(Dispatchers.IO) { novels.store.storageDirectory().absolutePath }
				preference.summary = getString(R.string.ebook_storage_private_path, path)
			}
		}
	}

	override fun onPreferenceTreeClick(preference: Preference): Boolean = when (preference.key) {
		"manage_stored_books" -> {
			startActivity(android.content.Intent(requireContext(), org.koitharu.kotatsu.novels.StoredEbooksActivity::class.java))
			true
		}
		"manage_reading_records" -> {
			startActivity(android.content.Intent(requireContext(), org.koitharu.kotatsu.novels.StoredEbooksActivity::class.java)
				.putExtra(org.koitharu.kotatsu.novels.StoredEbooksActivity.EXTRA_SHOW_RECORDS, true))
			true
		}
		else -> super.onPreferenceTreeClick(preference)
	}
}
