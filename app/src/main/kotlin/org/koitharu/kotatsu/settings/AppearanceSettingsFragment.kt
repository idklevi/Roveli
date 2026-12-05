package org.koitharu.kotatsu.settings

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.isVisible
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import dagger.hilt.android.AndroidEntryPoint
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.os.AppShortcutManager
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode
import org.koitharu.kotatsu.core.prefs.SearchSuggestionType
import org.koitharu.kotatsu.core.ui.BasePreferenceFragment
import org.koitharu.kotatsu.core.ui.util.ActivityRecreationHandle
import org.koitharu.kotatsu.core.util.LocaleComparator
import org.koitharu.kotatsu.core.util.ext.getLocalesConfig
import org.koitharu.kotatsu.core.util.ext.postDelayed
import org.koitharu.kotatsu.core.util.ext.setDefaultValueCompat
import org.koitharu.kotatsu.core.util.ext.sortedWithSafe
import org.koitharu.kotatsu.core.util.ext.toList
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.parsers.util.names
import org.koitharu.kotatsu.parsers.util.toTitleCase
import org.koitharu.kotatsu.settings.utils.ActivityListPreference
import org.koitharu.kotatsu.settings.utils.MultiSummaryProvider
import org.koitharu.kotatsu.settings.utils.PercentSummaryProvider
import org.koitharu.kotatsu.settings.utils.SliderPreference
import org.koitharu.kotatsu.databinding.ItemMangaGridBinding
import org.koitharu.kotatsu.image.ui.CoverImageView
import org.koitharu.kotatsu.history.ui.util.ReadingProgressView
import org.koitharu.kotatsu.list.domain.ReadingProgress
import org.koitharu.kotatsu.list.ui.adapter.applyLibraryCardAppearance
import org.koitharu.kotatsu.list.ui.adapter.applyLibraryCoverAppearance
import javax.inject.Inject

@AndroidEntryPoint
class AppearanceSettingsFragment :
    BasePreferenceFragment(R.string.appearance),
    SharedPreferences.OnSharedPreferenceChangeListener {

    @Inject
    lateinit var activityRecreationHandle: ActivityRecreationHandle

    @Inject
    lateinit var appShortcutManager: AppShortcutManager

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_appearance)
        findPreference<SliderPreference>(AppSettings.KEY_GRID_SIZE)?.summaryProvider = PercentSummaryProvider()
        findPreference<ListPreference>(AppSettings.KEY_LIST_MODE)?.run {
            entryValues = ListMode.entries.names()
            setDefaultValueCompat(ListMode.GRID.name)
            onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value ->
                updateGridOnlyPreferences(value == ListMode.GRID.name)
                true
            }
        }
        updateGridOnlyPreferences(settings.listMode == ListMode.GRID)
        findPreference<ListPreference>(AppSettings.KEY_LIBRARY_COVER_SCALE)?.setDefaultValueCompat("FILL")
        findPreference<ListPreference>(AppSettings.KEY_LIBRARY_COVER_CORNERS)?.setDefaultValueCompat("ORIGINAL")
        findPreference<ListPreference>(AppSettings.KEY_PROGRESS_INDICATORS)?.run {
            entryValues = ProgressIndicatorMode.entries.names()
            setDefaultValueCompat(ProgressIndicatorMode.PERCENT_READ.name)
        }
        findPreference<ActivityListPreference>(AppSettings.KEY_APP_LOCALE)?.run {
            initLocalePicker(this)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                activityIntent = Intent(
                    Settings.ACTION_APP_LOCALE_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                )
            }
            summaryProvider = Preference.SummaryProvider<ActivityListPreference> {
                val locale = AppCompatDelegate.getApplicationLocales().get(0)
                locale?.getDisplayName(locale)?.toTitleCase(locale) ?: getString(R.string.follow_system)
            }
            setDefaultValueCompat("")
        }
        findPreference<MultiSelectListPreference>(AppSettings.KEY_MANGA_LIST_BADGES)?.run {
            summaryProvider = MultiSummaryProvider(R.string.none)
        }
        findPreference<Preference>("library_appearance_preview")?.setOnPreferenceClickListener {
            showLibraryAppearancePreview()
            true
        }
        findPreference<Preference>(AppSettings.KEY_SHORTCUTS)?.isVisible =
            appShortcutManager.isDynamicShortcutsAvailable()
        findPreference<MultiSelectListPreference>(AppSettings.KEY_SEARCH_SUGGESTION_TYPES)?.let { pref ->
            pref.entryValues = SearchSuggestionType.entries.names()
            pref.entries = SearchSuggestionType.entries.map { pref.context.getString(it.titleResId) }.toTypedArray()
            pref.summaryProvider = MultiSummaryProvider(R.string.none)
            pref.values = settings.searchSuggestionTypes.mapToSet { it.name }
        }
        bindNavSummary()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        settings.subscribe(this)
    }

    override fun onDestroyView() {
        settings.unsubscribe(this)
        super.onDestroyView()
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) {
        when (key) {
            AppSettings.KEY_THEME -> {
                AppCompatDelegate.setDefaultNightMode(settings.theme)
            }

            AppSettings.KEY_COLOR_THEME,
            AppSettings.KEY_THEME_AMOLED,
                -> {
                postRestart()
            }

            AppSettings.KEY_APP_LOCALE -> {
                AppCompatDelegate.setApplicationLocales(settings.appLocales)
            }

            AppSettings.KEY_NAV_MAIN -> {
                bindNavSummary()
            }
        }
    }

    private fun postRestart() {
        viewLifecycleOwner.lifecycle.postDelayed(400) {
            activityRecreationHandle.recreateAll()
        }
    }

    private fun updateGridOnlyPreferences(isGrid: Boolean) {
        findPreference<SliderPreference>(AppSettings.KEY_GRID_SIZE)?.isVisible = isGrid
        findPreference<androidx.preference.SwitchPreferenceCompat>(AppSettings.KEY_LIBRARY_GRID_TITLES)?.isVisible = isGrid
    }

    private fun showLibraryAppearancePreview() {
        val layout = when (settings.listMode) {
            ListMode.GRID -> R.layout.item_manga_grid
            ListMode.LIST -> R.layout.item_manga_list
            ListMode.DETAILED_LIST -> R.layout.item_manga_list_details
        }
        val previewContainer = FrameLayout(requireContext())
        val preview = layoutInflater.inflate(layout, previewContainer, false)
        val previewLayoutParams = if (settings.listMode == ListMode.GRID) {
            val width = (resources.getDimension(R.dimen.preferred_grid_width) * settings.gridSize / 100f).toInt()
            FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)
        } else {
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        previewContainer.addView(preview, previewLayoutParams)
        val cover = preview.findViewById<CoverImageView>(R.id.imageView_cover)
        val cornerRadius = when (settings.listMode) {
            ListMode.GRID -> 12f
            ListMode.LIST -> 4f
            ListMode.DETAILED_LIST -> 8f
        }
        cover.applyLibraryCoverAppearance(settings, cornerRadius)
        cover.setImageAsync(R.drawable.ic_book_page)
        preview.contentDescription = getString(R.string.library_appearance_preview_title)

        when (settings.listMode) {
            ListMode.GRID -> ItemMangaGridBinding.bind(preview).apply {
                val titleView = applyLibraryCardAppearance(settings.showLibraryGridTitles)
                titleView.setText(R.string.library_appearance_preview_title)
                progressView.progress = previewProgress()
                badge.number = 3
                badge.isVisible = settings.getMangaListBadges() != 0
            }

            ListMode.LIST -> {
                preview.findViewById<android.widget.TextView>(R.id.textView_title)
                    .setText(R.string.library_appearance_preview_title)
                preview.findViewById<android.widget.TextView>(R.id.textView_subtitle)
                    .setText(R.string.library_appearance_preview_author)
                preview.findViewById<ReadingProgressView>(R.id.progressView).progress = previewProgress()
                preview.findViewById<org.koitharu.kotatsu.core.ui.widgets.BadgeView>(R.id.badge).apply {
                    number = 3
                    isVisible = settings.getMangaListBadges() != 0
                }
            }

            ListMode.DETAILED_LIST -> {
                preview.findViewById<android.widget.TextView>(R.id.textView_title)
                    .setText(R.string.library_appearance_preview_title)
                preview.findViewById<android.widget.TextView>(R.id.textView_author)
                    .setText(R.string.library_appearance_preview_author)
                preview.findViewById<ReadingProgressView>(R.id.progressView).progress = previewProgress()
            }
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.library_appearance_preview)
            .setView(previewContainer)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun previewProgress() = ReadingProgress(
        percent = 0.37f,
        totalChapters = 12,
        mode = settings.progressIndicatorMode,
        isNovel = true,
    )

    private fun initLocalePicker(preference: ListPreference) {
        val locales = preference.context.getLocalesConfig()
            .toList()
            .sortedWithSafe(LocaleComparator())
        preference.entries = Array(locales.size + 1) { i ->
            if (i == 0) {
                getString(R.string.follow_system)
            } else {
                val lc = locales[i - 1]
                lc.getDisplayName(lc).toTitleCase(lc)
            }
        }
        preference.entryValues = Array(locales.size + 1) { i ->
            if (i == 0) {
                ""
            } else {
                locales[i - 1].toLanguageTag()
            }
        }
    }

    private fun bindNavSummary() {
        val pref = findPreference<Preference>(AppSettings.KEY_NAV_MAIN) ?: return
        pref.summary = settings.mainNavItems.joinToString {
            getString(it.title)
        }
    }
}
