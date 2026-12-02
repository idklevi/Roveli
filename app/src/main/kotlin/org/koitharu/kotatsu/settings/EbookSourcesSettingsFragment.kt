package org.koitharu.kotatsu.settings

import android.os.Bundle
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BasePreferenceFragment
import org.koitharu.kotatsu.novels.catalog.EbookProvider
import org.koitharu.kotatsu.novels.catalog.EbookProviderRegistry
import org.koitharu.kotatsu.novels.catalog.EbookSourceSettings
import javax.inject.Inject

@AndroidEntryPoint
class EbookSourcesSettingsFragment : BasePreferenceFragment(R.string.ebook_sources) {

	@Inject lateinit var providerRegistry: EbookProviderRegistry
	@Inject lateinit var sourceSettings: EbookSourceSettings

	override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
		val screen = preferenceManager.createPreferenceScreen(requireContext())
		preferenceScreen = screen
		val category = PreferenceCategory(requireContext()).apply {
			key = "ebook_sources_category"
			title = getString(R.string.ebook_sources)
		}
		screen.addPreference(category)
		val providers = providerRegistry.providers
		val enabled = sourceSettings.enabledProviderIds(providers)
		providers.forEach { provider ->
			category.addPreference(SwitchPreferenceCompat(requireContext()).apply {
				key = "ebook_source_${provider.id}"
			title = provider.displayName
			summary = providerDescription(provider)
			isPersistent = false
			isChecked = provider.id in enabled
			setOnPreferenceChangeListener { _, value ->
				sourceSettings.setEnabled(provider.id, value as Boolean, providers)
				true
			}
			})
		}
	}

	private fun providerDescription(provider: EbookProvider): String = when (provider.id) {
		"project-gutenberg" -> getString(R.string.ebook_source_gutenberg_summary)
		"standard-ebooks" -> getString(R.string.ebook_source_standard_ebooks_summary)
		"internet-archive" -> getString(R.string.ebook_source_internet_archive_summary)
		else -> buildString {
			append(getString(R.string.ebook_source_search_capability))
			if (provider.capabilities.any { it.name == "EPUB_DOWNLOAD" }) {
				append(" · ")
				append(getString(R.string.ebook_source_download_capability))
			}
		}
	}
}
