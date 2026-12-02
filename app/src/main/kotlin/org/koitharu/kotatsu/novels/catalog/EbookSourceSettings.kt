package org.koitharu.kotatsu.novels.catalog

import android.content.Context
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EbookSourceSettings @Inject constructor(
	@ApplicationContext context: Context,
) {
	private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
	private val legacyPreferences = context.getSharedPreferences("ebook-catalog", Context.MODE_PRIVATE)

	fun enabledProviderIds(providers: List<EbookProvider>): Set<String> {
		val available = providers.mapTo(LinkedHashSet(), EbookProvider::id)
		val saved = preferences.getStringSet(KEY_ENABLED, null)
		if (saved != null) return saved.intersect(available)

		val legacy = legacyPreferences.getStringSet(LEGACY_ENABLED, null)
		val initial = (legacy ?: available).intersect(available)
		preferences.edit().putStringSet(KEY_ENABLED, initial).apply()
		return initial
	}

	fun setEnabled(providerId: String, enabled: Boolean, providers: List<EbookProvider>) {
		val available = providers.mapTo(LinkedHashSet(), EbookProvider::id)
		if (providerId !in available) return
		val ids = enabledProviderIds(providers).toMutableSet()
		if (enabled) ids.add(providerId) else ids.remove(providerId)
		preferences.edit().putStringSet(KEY_ENABLED, ids).apply()
	}

	fun enabledCount(providers: List<EbookProvider>): Int = enabledProviderIds(providers).size

	companion object {
		private const val KEY_ENABLED = "ebook_sources_enabled"
		private const val LEGACY_ENABLED = "ebook-providers"
	}
}
