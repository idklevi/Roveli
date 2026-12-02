package org.koitharu.kotatsu.readingcompanion

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import java.time.DayOfWeek
import java.time.LocalTime

internal class ReadingCompanionSettings(context: Context) {
    private val prefs: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val deliveryPrefs = context.getSharedPreferences("reading-companion-delivery", Context.MODE_PRIVATE)
    init {
        if (!deliveryPrefs.contains("lastNotifiedAt") && prefs.contains("reading_companion_last_at")) {
            deliveryPrefs.edit().putLong("lastNotifiedAt", prefs.getLong("reading_companion_last_at", 0L)).commit()
            prefs.edit().remove("reading_companion_last_at").apply()
        }
    }
    var enabled: Boolean get() = prefs.getBoolean("reading_companion_enabled", false); set(v) = prefs.edit().putBoolean("reading_companion_enabled", v).apply()
    var tone: CompanionTone get() = runCatching { CompanionTone.valueOf(prefs.getString("reading_companion_tone", "ENCOURAGING")!!) }.getOrDefault(CompanionTone.ENCOURAGING); set(v) = prefs.edit().putString("reading_companion_tone", v.name).apply()
    var explicit: Boolean get() = prefs.getBoolean("reading_companion_explicit", false); set(v) = prefs.edit().putBoolean("reading_companion_explicit", v).apply()
    var dailyGoalMinutes: Int get() = prefs.getInt("reading_companion_daily_goal", 0); set(v) = prefs.edit().putInt("reading_companion_daily_goal", v.coerceIn(0, 240)).apply()
    var weeklyGoalMinutes: Int get() = prefs.getInt("reading_companion_weekly_goal", 0); set(v) = prefs.edit().putInt("reading_companion_weekly_goal", v.coerceIn(0, 10080)).apply()
    var monthlyBookGoal: Int get() = prefs.getInt("reading_companion_monthly_books", 0); set(v) = prefs.edit().putInt("reading_companion_monthly_books", v.coerceIn(0, 100)).apply()
    var weeklyRecapEnabled: Boolean get() = prefs.getBoolean("reading_companion_weekly_recap_enabled", false); set(v) = prefs.edit().putBoolean("reading_companion_weekly_recap_enabled", v).apply()
    var weeklyRecapDay: DayOfWeek get() = runCatching { DayOfWeek.valueOf(prefs.getString("reading_companion_weekly_recap_day", "SUNDAY")!!) }.getOrDefault(DayOfWeek.SUNDAY); set(v) = prefs.edit().putString("reading_companion_weekly_recap_day", v.name).apply()
    var weeklyRecapTime: LocalTime get() = runCatching { LocalTime.parse(prefs.getString("reading_companion_weekly_recap_time", "20:00")) }.getOrDefault(LocalTime.of(20, 0)); set(v) = prefs.edit().putString("reading_companion_weekly_recap_time", v.toString()).apply()
    var streakMinimumMinutes: Int get() = prefs.getInt("reading_companion_streak_minimum", 5); set(v) = prefs.edit().putInt("reading_companion_streak_minimum", v.coerceIn(1, 240)).apply()
    var goalContentScope: AchievementContentScope get() = runCatching { AchievementContentScope.valueOf(prefs.getString("reading_companion_goal_scope", "ALL")!!) }.getOrDefault(AchievementContentScope.ALL); set(v) = prefs.edit().putString("reading_companion_goal_scope", v.name).apply()
    var inactivityDays: Int get() = prefs.getInt("reading_companion_inactivity", 3); set(v) = prefs.edit().putInt("reading_companion_inactivity", v.coerceIn(2, 30)).apply()
    var reminderTime: LocalTime get() = runCatching { LocalTime.parse(prefs.getString("reading_companion_time", "19:00")) }.getOrDefault(LocalTime.of(19, 0)); set(v) = prefs.edit().putString("reading_companion_time", v.toString()).apply()
    var quietStart: LocalTime get() = runCatching { LocalTime.parse(prefs.getString("reading_companion_quiet_start", "22:00")) }.getOrDefault(LocalTime.of(22, 0)); set(v) = prefs.edit().putString("reading_companion_quiet_start", v.toString()).apply()
    var quietEnd: LocalTime get() = runCatching { LocalTime.parse(prefs.getString("reading_companion_quiet_end", "07:00")) }.getOrDefault(LocalTime.of(7, 0)); set(v) = prefs.edit().putString("reading_companion_quiet_end", v.toString()).apply()
    var showTitle: Boolean get() = prefs.getBoolean("reading_companion_show_title", false); set(v) = prefs.edit().putBoolean("reading_companion_show_title", v).apply()
    var showCover: Boolean get() = prefs.getBoolean("reading_companion_show_cover", true); set(v) = prefs.edit().putBoolean("reading_companion_show_cover", v).apply()
    var hideIdentifyingOnLockScreen: Boolean get() = prefs.getBoolean("reading_companion_hide_lock_screen", true); set(v) = prefs.edit().putBoolean("reading_companion_hide_lock_screen", v).apply()
    var enabledContentTypes: Set<String>
        get() = prefs.getStringSet("reading_companion_content_types", setOf("EPUB", "MANGA", "MANHWA", "MANHUA", "COMICS", "OTHER")).orEmpty().toSet()
        set(v) = prefs.edit().putStringSet("reading_companion_content_types", v.toSet()).apply()
    var backlogCategoryIds: Set<Int>
        get() = prefs.getStringSet("reading_companion_backlog_categories", emptySet()).orEmpty().mapNotNull(String::toIntOrNull).toSet()
        set(v) = prefs.edit().putStringSet("reading_companion_backlog_categories", v.map(Int::toString).toSet()).apply()
    var maxPerDay: Int get() = prefs.getInt("reading_companion_max_daily", 2); set(v) = prefs.edit().putInt("reading_companion_max_daily", v.coerceIn(1, 5)).apply()
    var minimumIntervalHours: Int get() = prefs.getInt("reading_companion_min_interval_hours", 6); set(v) = prefs.edit().putInt("reading_companion_min_interval_hours", v.coerceIn(1, 24)).apply()
    var snoozeMinutes: Int get() = prefs.getInt("reading_companion_snooze_minutes", 360); set(v) = prefs.edit().putInt("reading_companion_snooze_minutes", v.coerceIn(30, 1_440)).apply()
    var continueEnabled: Boolean get() = prefs.getBoolean("reading_companion_continue_enabled", true); set(v) = prefs.edit().putBoolean("reading_companion_continue_enabled", v).apply()
    var nearCompletionEnabled: Boolean get() = prefs.getBoolean("reading_companion_near_completion_enabled", true); set(v) = prefs.edit().putBoolean("reading_companion_near_completion_enabled", v).apply()
    var backlogEnabled: Boolean get() = prefs.getBoolean("reading_companion_backlog_enabled", true); set(v) = prefs.edit().putBoolean("reading_companion_backlog_enabled", v).apply()
    var goalEnabled: Boolean get() = prefs.getBoolean("reading_companion_goal_enabled", true); set(v) = prefs.edit().putBoolean("reading_companion_goal_enabled", v).apply()
    var milestonesEnabled: Boolean get() = prefs.getBoolean("reading_companion_milestones_enabled", true); set(v) = prefs.edit().putBoolean("reading_companion_milestones_enabled", v).apply()
    var completionEnabled: Boolean get() = prefs.getBoolean("reading_companion_completion_enabled", true); set(v) = prefs.edit().putBoolean("reading_companion_completion_enabled", v).apply()
    var seriesContinuationEnabled: Boolean get() = prefs.getBoolean("reading_companion_series_continuation_enabled", true); set(v) = prefs.edit().putBoolean("reading_companion_series_continuation_enabled", v).apply()
    var dailyGoalAchievementEnabled: Boolean get() = prefs.getBoolean("reading_companion_daily_goal_achievement_enabled", true); set(v) = prefs.edit().putBoolean("reading_companion_daily_goal_achievement_enabled", v).apply()
    var weeklyGoalAchievementEnabled: Boolean get() = prefs.getBoolean("reading_companion_weekly_goal_achievement_enabled", true); set(v) = prefs.edit().putBoolean("reading_companion_weekly_goal_achievement_enabled", v).apply()
    var monthlyGoalAchievementEnabled: Boolean get() = prefs.getBoolean("reading_companion_monthly_goal_achievement_enabled", true); set(v) = prefs.edit().putBoolean("reading_companion_monthly_goal_achievement_enabled", v).apply()
    var streaksEnabled: Boolean get() = prefs.getBoolean("reading_companion_streaks_enabled", true); set(v) = prefs.edit().putBoolean("reading_companion_streaks_enabled", v).apply()
    var inactivityEnabled: Boolean get() = prefs.getBoolean("reading_companion_inactivity_enabled", true); set(v) = prefs.edit().putBoolean("reading_companion_inactivity_enabled", v).apply()
    var enabledDays: Set<DayOfWeek>
        get() = prefs.getStringSet("reading_companion_days", DayOfWeek.entries.toSet().map { it.name }.toSet()).orEmpty().mapNotNull { runCatching { DayOfWeek.valueOf(it) }.getOrNull() }.toSet()
        set(v) = prefs.edit().putStringSet("reading_companion_days", v.map { it.name }.toSet()).apply()
    var lastNotifiedAt: Long get() = deliveryPrefs.getLong("lastNotifiedAt", 0L); set(v) = deliveryPrefs.edit().putLong("lastNotifiedAt", v).apply()
    val lastWeeklyRecapPeriod: String? get() = deliveryPrefs.getString("lastWeeklyRecapPeriod", null)
    var recentTemplates: List<String>
        get() = prefs.getString("reading_companion_template_history", null)?.split('\n')?.filter(String::isNotBlank)
            ?: prefs.getStringSet("reading_companion_recent_templates", emptySet()).orEmpty().toList()
        set(v) = prefs.edit().putString("reading_companion_template_history", v.takeLast(20).joinToString("\n")).apply()
    var milestones: Set<String>
        get() = prefs.getStringSet("reading_companion_milestones", emptySet()).orEmpty().toSet()
        set(v) = prefs.edit().putStringSet("reading_companion_milestones", v.toSet()).apply()
}
