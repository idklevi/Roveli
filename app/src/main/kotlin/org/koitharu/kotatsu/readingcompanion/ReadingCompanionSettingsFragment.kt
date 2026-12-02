package org.koitharu.kotatsu.readingcompanion

import android.Manifest
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BasePreferenceFragment

@AndroidEntryPoint
class ReadingCompanionSettingsFragment : BasePreferenceFragment(R.string.reading_companion) {
    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private lateinit var companionSettings: ReadingCompanionSettings
    private var goalProgressPreference: Preference? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        companionSettings = ReadingCompanionSettings(requireContext())
        val screen = preferenceManager.createPreferenceScreen(requireContext())
        preferenceScreen = screen
        screen.addPreference(SwitchPreferenceCompat(requireContext()).apply {
            key = "reading_companion_enabled"
            title = getString(R.string.reading_companion_enable)
            summary = getString(R.string.reading_companion_description)
            isChecked = companionSettings.enabled
            onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value ->
                val enabled = value as Boolean
                companionSettings.enabled = enabled
                ReadingCompanionScheduler.reschedule(requireContext())
                if (enabled && Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    permissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                true
            }
        })
        screen.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.reading_companion_notification_settings)
            summary = getString(R.string.reading_companion_notification_settings_summary)
            setOnPreferenceClickListener {
                val intent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, requireContext().packageName)
                startActivity(intent)
                true
            }
        })
        val schedule = PreferenceCategory(requireContext()).apply { title = getString(R.string.companion_settings_schedule) }
        val category = PreferenceCategory(requireContext()).apply { title = getString(R.string.reading_companion_goals) }
        screen.addPreference(category)
        val types = PreferenceCategory(requireContext()).apply { title = getString(R.string.reading_companion_notification_types) }
        screen.addPreference(types)
        types.addPreference(booleanPreference("reading_companion_continue_enabled", R.string.reading_companion_continue_toggle, companionSettings.continueEnabled) { companionSettings.continueEnabled = it })
        types.addPreference(booleanPreference("reading_companion_near_completion_enabled", R.string.reading_companion_near_completion, companionSettings.nearCompletionEnabled) { companionSettings.nearCompletionEnabled = it })
        types.addPreference(booleanPreference("reading_companion_backlog_enabled", R.string.reading_companion_backlog_toggle, companionSettings.backlogEnabled) { companionSettings.backlogEnabled = it })
        types.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.reading_companion_backlog_types)
            summary = contentTypeSummary()
            setOnPreferenceClickListener {
                val ids = listOf("EPUB", "MANGA", "MANHWA", "MANHUA", "COMICS", "OTHER")
                val labels = resources.getStringArray(R.array.reading_companion_content_types)
                val selected = companionSettings.enabledContentTypes
                val checked = BooleanArray(ids.size) { ids[it] in selected }
                androidx.appcompat.app.AlertDialog.Builder(requireContext()).setTitle(title)
                    .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        companionSettings.enabledContentTypes = ids.filterIndexed { index, _ -> checked[index] }.toSet()
                        summary = contentTypeSummary()
                    }.setNegativeButton(android.R.string.cancel, null).show()
                true
            }
        })
        types.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.reading_companion_backlog_categories)
            summary = categorySummary()
            setOnPreferenceClickListener {
                viewLifecycleOwner.lifecycleScope.launch {
                    val db = dagger.hilt.android.EntryPointAccessors.fromApplication(
                        requireContext().applicationContext, ReadingAchievementEntryPoint::class.java,
                    ).mangaDatabase()
                    val categories = db.getFavouriteCategoriesDao().findAll()
                    val selected = companionSettings.backlogCategoryIds
                    val checked = BooleanArray(categories.size) { selected.isEmpty() || categories[it].categoryId in selected }
                    androidx.appcompat.app.AlertDialog.Builder(requireContext()).setTitle(title)
                        .setMultiChoiceItems(categories.map { it.title }.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            companionSettings.backlogCategoryIds = categories.filterIndexed { index, _ -> checked[index] }.map { it.categoryId }.toSet()
                            summary = categorySummary()
                        }.setNegativeButton(android.R.string.cancel, null).show()
                }
                true
            }
        })
        types.addPreference(booleanPreference("reading_companion_goal_enabled", R.string.reading_companion_goal_toggle, companionSettings.goalEnabled) { companionSettings.goalEnabled = it })
        types.addPreference(booleanPreference("reading_companion_inactivity_enabled", R.string.reading_companion_inactivity_toggle, companionSettings.inactivityEnabled) { companionSettings.inactivityEnabled = it })
        types.addPreference(booleanPreference("reading_companion_milestones_enabled", R.string.reading_companion_milestones_toggle, companionSettings.milestonesEnabled) { companionSettings.milestonesEnabled = it })
        types.addPreference(booleanPreference("reading_companion_completion_enabled", R.string.reading_companion_completion_toggle, companionSettings.completionEnabled) { companionSettings.completionEnabled = it })
        types.addPreference(booleanPreference("reading_companion_series_continuation_enabled", R.string.reading_companion_series_continuation, companionSettings.seriesContinuationEnabled) { companionSettings.seriesContinuationEnabled = it })
        types.addPreference(booleanPreference("reading_companion_daily_goal_achievement_enabled", R.string.reading_companion_daily_achievement_toggle, companionSettings.dailyGoalAchievementEnabled) { companionSettings.dailyGoalAchievementEnabled = it })
        types.addPreference(booleanPreference("reading_companion_weekly_goal_achievement_enabled", R.string.reading_companion_weekly_achievement_toggle, companionSettings.weeklyGoalAchievementEnabled) { companionSettings.weeklyGoalAchievementEnabled = it })
        types.addPreference(booleanPreference("reading_companion_monthly_goal_achievement_enabled", R.string.reading_companion_monthly_achievement_toggle, companionSettings.monthlyGoalAchievementEnabled) { companionSettings.monthlyGoalAchievementEnabled = it })
        types.addPreference(booleanPreference("reading_companion_streaks_enabled", R.string.reading_companion_streaks_toggle, companionSettings.streaksEnabled) { companionSettings.streaksEnabled = it })
        types.addPreference(booleanPreference("reading_companion_weekly_recap_enabled", R.string.reading_companion_weekly_recap, companionSettings.weeklyRecapEnabled) { companionSettings.weeklyRecapEnabled = it })
        val privacy = PreferenceCategory(requireContext()).apply { title = getString(R.string.reading_companion_privacy) }
        screen.addPreference(privacy)
        privacy.addPreference(booleanPreference("reading_companion_show_title", R.string.reading_companion_show_titles, companionSettings.showTitle) { companionSettings.showTitle = it })
        privacy.addPreference(booleanPreference("reading_companion_show_cover", R.string.reading_companion_show_covers, companionSettings.showCover) { companionSettings.showCover = it })
        privacy.addPreference(booleanPreference("reading_companion_hide_lock_screen", R.string.reading_companion_hide_lock_screen, companionSettings.hideIdentifyingOnLockScreen) { companionSettings.hideIdentifyingOnLockScreen = it })
        category.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.reading_companion_daily_goal)
            summary = if (companionSettings.dailyGoalMinutes == 0) getString(R.string.companion_settings_off) else getString(R.string.reading_companion_minutes, companionSettings.dailyGoalMinutes)
            setOnPreferenceClickListener {
                chooseGoal(title.toString(), listOf(0, 10, 15, 20, 30, 45, 60, 90, 120), { if (it == 0) getString(R.string.companion_settings_off) else resources.getQuantityString(R.plurals.companion_settings_minutes, it, it) }, 1, 240, companionSettings.dailyGoalMinutes) { value ->
                    companionSettings.dailyGoalMinutes = value
                    summary = if (value == 0) getString(R.string.companion_settings_off) else getString(R.string.reading_companion_minutes, value)
                }
                true
            }
        })
        category.addPreference(goalPreference(getString(R.string.reading_companion_weekly_goal), companionSettings.weeklyGoalMinutes,
            listOf(0, 60, 120, 180, 300, 600, 900), "minutes per week", 1, 10_080) { companionSettings.weeklyGoalMinutes = it })
        val monthlyGoalPreference = goalPreference(getString(R.string.reading_companion_monthly_goal), companionSettings.monthlyBookGoal,
            listOf(0, 1, 2, 3, 5, 10), "EPUB books per month", 1, 100) { companionSettings.monthlyBookGoal = it }
        monthlyGoalPreference.isEnabled = companionSettings.goalContentScope != AchievementContentScope.MANGA
        monthlyGoalPreference.summary = if (monthlyGoalPreference.isEnabled) monthlyGoalPreference.summary else getString(R.string.reading_companion_monthly_epub_only)
        category.addPreference(monthlyGoalPreference)
        category.addPreference(goalPreference(getString(R.string.reading_companion_streak_minimum), companionSettings.streakMinimumMinutes,
            listOf(1, 5, 10, 15, 20, 30, 45, 60), "minutes", 1, 240) { companionSettings.streakMinimumMinutes = it })
        category.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.reading_companion_goal_scope)
            summary = scopeLabel(companionSettings.goalContentScope)
            setOnPreferenceClickListener {
                val scopes = AchievementContentScope.entries
                androidx.appcompat.app.AlertDialog.Builder(requireContext()).setTitle(title)
                    .setItems(scopes.map(::scopeLabel).toTypedArray()) { _, which ->
                        companionSettings.goalContentScope = scopes[which]
                        summary = scopeLabel(scopes[which])
                        monthlyGoalPreference.isEnabled = scopes[which] != AchievementContentScope.MANGA
                        monthlyGoalPreference.summary = if (monthlyGoalPreference.isEnabled) {
                            if (companionSettings.monthlyBookGoal == 0) getString(R.string.companion_settings_off) else "${companionSettings.monthlyBookGoal} EPUB books per month"
                        } else getString(R.string.reading_companion_monthly_epub_only)
                    }.show()
                true
            }
        })
        screen.addPreference(schedule)
        schedule.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.reading_companion_weekly_recap_day)
            summary = companionSettings.weeklyRecapDay.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault())
            setOnPreferenceClickListener {
                val days = java.time.DayOfWeek.entries.toTypedArray()
                androidx.appcompat.app.AlertDialog.Builder(requireContext()).setTitle(title)
                    .setItems(days.map { it.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()) }.toTypedArray()) { _, which ->
                        companionSettings.weeklyRecapDay = days[which]
                        summary = days[which].getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault())
                        ReadingCompanionScheduler.reschedule(requireContext())
                    }.show()
                true
            }
        })
        schedule.addPreference(timePreference(getString(R.string.reading_companion_weekly_recap_time), companionSettings.weeklyRecapTime.hour, companionSettings.weeklyRecapTime.minute) { hour, minute ->
            companionSettings.weeklyRecapTime = java.time.LocalTime.of(hour, minute)
        })
        goalProgressPreference = Preference(requireContext()).apply {
            title = getString(R.string.reading_companion_current_progress)
            isSelectable = false
            summary = getString(R.string.loading_)
        }.also(category::addPreference)

        schedule.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.reading_companion_inactivity)
            summary = getString(R.string.reading_companion_inactivity_days, companionSettings.inactivityDays)
            setOnPreferenceClickListener {
                val options = arrayOf("2 days", "3 days", "7 days")
                androidx.appcompat.app.AlertDialog.Builder(requireContext()).setTitle(title).setItems(options) { _, which ->
                    companionSettings.inactivityDays = listOf(2, 3, 7)[which]
                    summary = options[which]
                    ReadingCompanionScheduler.reschedule(requireContext())
                }.show()
                true
            }
        })
        schedule.addPreference(timePreference(getString(R.string.companion_settings_time), companionSettings.reminderTime.hour, companionSettings.reminderTime.minute) { hour, minute ->
            companionSettings.reminderTime = java.time.LocalTime.of(hour, minute)
        })
        schedule.addPreference(timePreference(getString(R.string.companion_settings_quiet_start), companionSettings.quietStart.hour, companionSettings.quietStart.minute) { hour, minute ->
            companionSettings.quietStart = java.time.LocalTime.of(hour, minute)
        })
        schedule.addPreference(timePreference(getString(R.string.companion_settings_quiet_end), companionSettings.quietEnd.hour, companionSettings.quietEnd.minute) { hour, minute ->
            companionSettings.quietEnd = java.time.LocalTime.of(hour, minute)
        })
        schedule.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.companion_settings_days)
            summary = companionSettings.enabledDays.sortedBy { it.value }.joinToString { it.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault()) }
            setOnPreferenceClickListener {
                val days = java.time.DayOfWeek.entries.toTypedArray()
                val labels = days.map { it.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()) }.toTypedArray()
                val checked = BooleanArray(days.size) { days[it] in companionSettings.enabledDays }
                androidx.appcompat.app.AlertDialog.Builder(requireContext()).setTitle(title)
                    .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        companionSettings.enabledDays = days.filterIndexed { index, _ -> checked[index] }.toSet()
                        summary = companionSettings.enabledDays.sortedBy { it.value }.joinToString { it.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault()) }
                        ReadingCompanionScheduler.reschedule(requireContext())
                    }.setNegativeButton(android.R.string.cancel, null).show()
                true
            }
        })
        schedule.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.companion_settings_maximum)
            summary = companionSettings.maxPerDay.toString()
            setOnPreferenceClickListener {
                val values = (1..5).map(Int::toString).toTypedArray()
                androidx.appcompat.app.AlertDialog.Builder(requireContext()).setTitle(title).setItems(values) { _, which ->
                    companionSettings.maxPerDay = which + 1
                    summary = values[which]
                }.show()
                true
            }
        })
        schedule.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.reading_companion_minimum_interval)
            summary = "${companionSettings.minimumIntervalHours} hours"
            setOnPreferenceClickListener {
                val hours = intArrayOf(1, 3, 6, 12, 24)
                androidx.appcompat.app.AlertDialog.Builder(requireContext()).setTitle(title)
                    .setItems(hours.map { "$it hours" }.toTypedArray()) { _, which ->
                        companionSettings.minimumIntervalHours = hours[which]
                        summary = "${hours[which]} hours"
                    }.show()
                true
            }
        })
        schedule.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.reading_companion_snooze_duration)
            summary = formatDuration(companionSettings.snoozeMinutes)
            setOnPreferenceClickListener {
                val minutes = intArrayOf(30, 60, 120, 360, 720)
                androidx.appcompat.app.AlertDialog.Builder(requireContext()).setTitle(title)
                    .setItems(minutes.map(::formatDuration).toTypedArray()) { _, which ->
                        companionSettings.snoozeMinutes = minutes[which]
                        summary = formatDuration(minutes[which])
                    }.show()
                true
            }
        })
        val style = PreferenceCategory(requireContext()).apply { title = getString(R.string.reading_companion_personality) }
        screen.addPreference(style)
        style.addPreference(SwitchPreferenceCompat(requireContext()).apply {
            key = "reading_companion_explicit"
            title = getString(R.string.reading_companion_explicit)
            summary = getString(R.string.reading_companion_explicit_summary)
            isChecked = companionSettings.explicit
            onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value -> companionSettings.explicit = value as Boolean; true }
        })
        style.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.reading_companion_tone)
            summary = companionSettings.tone.name.lowercase().replace('_', ' ')
            setOnPreferenceClickListener {
                val tones = CompanionTone.entries
                androidx.appcompat.app.AlertDialog.Builder(requireContext()).setTitle(title)
                    .setItems(tones.map { it.name.lowercase().replace('_', ' ') }.toTypedArray()) { _, which ->
                        companionSettings.tone = tones[which]
                        summary = tones[which].name.lowercase().replace('_', ' ')
                    }.show()
                true
            }
        })
        screen.addPreference(Preference(requireContext()).apply {
            title = getString(R.string.reading_companion_preview)
            setOnPreferenceClickListener {
                ReadingCompanionNotifier.showPreview(requireContext(), companionSettings)
                true
            }
        })
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                dagger.hilt.android.EntryPointAccessors.fromApplication(
                    requireContext().applicationContext,
                    ReadingAchievementEntryPoint::class.java,
                ).achievementRepository().overview()
            }.onSuccess { overview ->
                goalProgressPreference?.summary = getString(
                    R.string.reading_companion_goal_progress,
                    formatDuration(overview.todayMillis), formatDuration(overview.dailyGoalMinutes * 60_000L),
                    formatDuration(overview.weekMillis), formatDuration(overview.weeklyGoalMinutes * 60_000L),
                    overview.currentStreak, overview.longestStreak,
                )
            }
        }
    }

    private fun timePreference(label: String, hour: Int, minute: Int, save: (Int, Int) -> Unit) = Preference(requireContext()).apply {
        title = label
        var currentHour = hour
        var currentMinute = minute
        summary = String.format(java.util.Locale.getDefault(), "%02d:%02d", hour, minute)
        setOnPreferenceClickListener {
            TimePickerDialog(requireContext(), { _, selectedHour, selectedMinute ->
                save(selectedHour, selectedMinute)
                currentHour = selectedHour
                currentMinute = selectedMinute
                summary = String.format(java.util.Locale.getDefault(), "%02d:%02d", selectedHour, selectedMinute)
                ReadingCompanionScheduler.reschedule(requireContext())
            }, currentHour, currentMinute, android.text.format.DateFormat.is24HourFormat(requireContext())).show()
            true
        }
    }

    private fun goalPreference(label: String, current: Int, values: List<Int>, suffix: String, minimum: Int, maximum: Int, save: (Int) -> Unit) = Preference(requireContext()).apply {
        title = label
        summary = if (current == 0) getString(R.string.companion_settings_off) else "$current $suffix"
        setOnPreferenceClickListener {
            chooseGoal(label, values, { if (it == 0) getString(R.string.companion_settings_off) else "$it $suffix" }, minimum, maximum, current) { value ->
                save(value)
                summary = if (value == 0) getString(R.string.companion_settings_off) else "$value $suffix"
            }
            true
        }
    }

    private fun chooseGoal(label: String, values: List<Int>, format: (Int) -> String, minimum: Int, maximum: Int, current: Int, save: (Int) -> Unit) {
        androidx.appcompat.app.AlertDialog.Builder(requireContext()).setTitle(label)
            .setItems((values.map(format) + getString(R.string.companion_settings_custom)).toTypedArray()) { _, which ->
                if (which == values.size) {
                    val input = android.widget.EditText(requireContext()).apply {
                        inputType = android.text.InputType.TYPE_CLASS_NUMBER
                        setText(current.takeIf { it > 0 }?.toString().orEmpty())
                        hint = "$minimum–$maximum"
                    }
                    androidx.appcompat.app.AlertDialog.Builder(requireContext()).setTitle(label).setView(input)
                        .setPositiveButton(android.R.string.ok) { _, _ -> input.text.toString().toIntOrNull()?.takeIf { it in minimum..maximum }?.let(save) }
                        .setNegativeButton(android.R.string.cancel, null).show()
                } else {
                    save(values[which])
                }
            }.show()
    }

    private fun scopeLabel(scope: AchievementContentScope) = getString(when (scope) {
        AchievementContentScope.ALL -> R.string.reading_companion_all_scope
        AchievementContentScope.EPUB -> R.string.reading_companion_epub_scope
        AchievementContentScope.MANGA -> R.string.reading_companion_manga_scope
    })

    private fun contentTypeSummary(): String {
        val labels = resources.getStringArray(R.array.reading_companion_content_types)
        val ids = listOf("EPUB", "MANGA", "MANHWA", "MANHUA", "COMICS", "OTHER")
        val selected = companionSettings.enabledContentTypes
        return if (selected.containsAll(ids)) getString(R.string.reading_companion_all_content_types)
        else ids.mapIndexedNotNull { index, id -> labels[index].takeIf { id in selected } }
            .ifEmpty { listOf(getString(R.string.reading_companion_none)) }.joinToString()
    }

    private fun categorySummary(): String = companionSettings.backlogCategoryIds.let { ids ->
        if (ids.isEmpty()) getString(R.string.reading_companion_all_categories)
        else getString(R.string.reading_companion_selected_categories, ids.size)
    }

    private fun booleanPreference(key: String, titleRes: Int, checked: Boolean, save: (Boolean) -> Unit) =
        SwitchPreferenceCompat(requireContext()).apply {
            this.key = key
            title = getString(titleRes)
            isChecked = checked
            onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, value ->
                save(value as Boolean)
                ReadingCompanionScheduler.reschedule(requireContext())
                true
            }
        }

    private fun formatDuration(minutes: Int) = if (minutes < 60) "$minutes minutes" else "${minutes / 60} hours"
    private fun formatDuration(millis: Long): String = if (millis < 60_000L) "0 min" else "${millis / 60_000L} min"
}
