package org.koitharu.kotatsu.readingcompanion

import org.koitharu.kotatsu.R

import java.io.File
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.roundToInt

internal enum class CompanionTone { MINIMAL, ENCOURAGING, WITTY, ROAST, SURPRISE }
internal enum class CompanionKind { GOAL, INACTIVITY, CONTINUE, NEAR_COMPLETION, BACKLOG, WEEKLY_RECAP, ACHIEVEMENT, DAILY_GOAL, WEEKLY_GOAL, MONTHLY_GOAL, STREAK, MILESTONE, BOOK_COMPLETED, SERIES_CONTINUATION }
internal data class CompanionCandidate(val kind: CompanionKind, val title: String, val body: String, val priority: Int)
internal data class PaceEstimate(val remainingMillis: Long?, val days: Int?)

internal object ReadingCompanionPolicy {
    fun isReadableLocalContent(file: File): Boolean = file.exists() && file.canRead() && (file.isFile || file.isDirectory)

    fun dueWeeklyRecapPeriod(
        now: ZonedDateTime,
        day: DayOfWeek,
        time: LocalTime,
        maximumDelayDays: Long = 2,
    ): LocalDate? {
        var scheduledDate = now.toLocalDate().minusDays(
            Math.floorMod(now.dayOfWeek.value - day.value, 7).toLong(),
        )
        if (ZonedDateTime.of(scheduledDate, time, now.zone).isAfter(now)) {
            scheduledDate = scheduledDate.minusWeeks(1)
        }
        val scheduledAt = ZonedDateTime.of(scheduledDate, time, now.zone)
        if (Duration.between(scheduledAt, now) > Duration.ofDays(maximumDelayDays)) return null
        return scheduledDate.minusDays((scheduledDate.dayOfWeek.value - 1).toLong())
    }

    fun estimateEpub(remainingWords: Long?, wordsPerMinuteSamples: List<Long>, averageDailyMillis: Long): PaceEstimate {
        val words = remainingWords?.takeIf { it > 0 } ?: return PaceEstimate(null, null)
        val pace = robustMean(wordsPerMinuteSamples, 50L, 1_500L) ?: return PaceEstimate(null, null)
        val remaining = (words * 60_000L / pace).takeIf { it > 0 } ?: return PaceEstimate(null, null)
        val days = if (averageDailyMillis >= 5 * 60_000L) ceil(remaining.toDouble() / averageDailyMillis).toInt().coerceAtLeast(1) else null
        return PaceEstimate(remaining, days)
    }

    fun estimatePages(remainingPages: Int?, sessions: List<Pair<Long, Int>>, fallbackMillisPerPage: Long?): PaceEstimate {
        val pages = remainingPages?.takeIf { it > 0 } ?: return PaceEstimate(null, null)
        val pace = robustMean(sessions.mapNotNull { (millis, count) -> if (millis > 0 && count > 0) millis / count else null })
            ?: fallbackMillisPerPage?.takeIf { it in 1_000L..3_600_000L }
            ?: return PaceEstimate(null, null)
        val remaining = pages.toLong() * pace
        return PaceEstimate(remaining, null)
    }

    fun continueReadingBody(progress: Float, title: String, estimate: PaceEstimate): String {
        val percent = (progress * 100).toInt().coerceIn(0, 99)
        val remaining = estimate.remainingMillis?.takeIf { it > 0 }?.let {
            val minutes = (it / 60_000.0).roundToInt().coerceAtLeast(1)
            if (minutes >= 90) {
                val hours = (minutes / 60.0).roundToInt().coerceAtLeast(1)
                "About $hours ${if (hours == 1) "hour" else "hours"} of reading remain."
            } else {
                "About $minutes ${if (minutes == 1) "minute" else "minutes"} of reading remain."
            }
        }.orEmpty()
        val days = estimate.days?.takeIf { it > 0 }?.let {
            if (it == 1) "At your usual pace, you could finish within a day."
            else "At your usual pace, you could finish in approximately $it days."
        }.orEmpty()
        return listOf("You’re $percent% through $title.", remaining, days).filter(String::isNotBlank).joinToString(" ")
    }

    fun robustMean(samples: List<Long>, minimum: Long = 1_000L, maximum: Long = 3_600_000L): Long? {
        val valid = samples.filter { it in minimum..maximum }.sorted()
        if (valid.size < 3) return null
        val median = valid[valid.size / 2]
        val accepted = valid.filter { it in median / 3..median * 3 }
        return accepted.takeIf { it.size >= 3 }?.average()?.toLong()
    }

    fun dailyGoalMet(todayMillis: Long, goalMillis: Long) = goalMillis > 0 && todayMillis >= goalMillis

    fun unreadCount(progresses: List<Float?>): Int = progresses.count { it == null || !it.isFinite() || it <= 0f }

    fun backlogCounts(progresses: List<Float?>): BacklogCounts {
        val values = progresses.filterNotNull().filter(Float::isFinite).map { it.coerceIn(0f, 1f) }
        val unread = progresses.count { it == null || !it.isFinite() || it <= 0f }
        return BacklogCounts(unread, values.count { it > 0f && it < 1f }, values.count { it >= 1f }, values.count { it >= .9f && it < 1f })
    }

    fun achievementPriority(type: String, percent: Int?): Int = when (type) {
        "BOOK_COMPLETED" -> 120
        "DAILY_GOAL", "WEEKLY_GOAL", "MONTHLY_GOAL" -> 110
        "STREAK" -> 100
        "PROGRESS" -> if (percent == 90) 95 else 70
        else -> 0
    }

    fun nextReminder(now: ZonedDateTime, time: LocalTime, days: Set<DayOfWeek>): ZonedDateTime? {
        if (days.isEmpty()) return null
        for (offset in 0..7) {
            val date = now.toLocalDate().plusDays(offset.toLong())
            if (date.dayOfWeek in days) {
                val next = ZonedDateTime.of(date, time, now.zone)
                if (next.isAfter(now)) return next
            }
        }
        return null
    }

    fun reminderTimeReached(now: LocalTime, reminderTime: LocalTime): Boolean = !now.isBefore(reminderTime)

    fun snoozeDelayMillis(nowMillis: Long, lastNotifiedAt: Long, snoozeMinutes: Int, minimumIntervalHours: Int): Long {
        val requested = TimeUnit.MINUTES.toMillis(snoozeMinutes.toLong())
        val interval = TimeUnit.HOURS.toMillis(minimumIntervalHours.toLong())
        val intervalRemaining = (lastNotifiedAt + interval - nowMillis).coerceAtLeast(0L)
        return maxOf(requested, intervalRemaining)
    }

    fun inQuietHours(now: LocalTime, from: LocalTime, until: LocalTime): Boolean =
        if (from == until) false else if (from < until) now >= from && now < until else now >= from || now < until

    fun select(candidates: List<CompanionCandidate>): CompanionCandidate? = candidates.maxWithOrNull(
        compareBy<CompanionCandidate> { it.priority }.thenBy { -it.kind.ordinal },
    )

    fun weeklySummary(durations: List<Long>, completedBooks: Int, readingDays: Int): String {
        val minutes = durations.filter { it > 0 }.sum() / 60_000
        return "$minutes min read · $completedBooks books completed · $readingDays reading days"
    }

    fun formatRemaining(millis: Long): String {
        val minutes = (millis.coerceAtLeast(0) / 60_000.0).roundToInt()
        return when {
            minutes >= 60 -> "about ${minutes / 60}h ${minutes % 60}m remaining"
            minutes > 0 -> "about $minutes min remaining"
            else -> ""
        }
    }
}

internal data class BacklogCounts(val unread: Int, val unfinished: Int, val completed: Int, val nearCompletion: Int)

internal object CompanionTemplates {
    private val options = mapOf(
        CompanionKind.GOAL to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_goal_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_goal_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_goal_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_goal_roast,
        ),
        CompanionKind.INACTIVITY to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_inactivity_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_inactivity_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_inactivity_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_inactivity_roast,
        ),
        CompanionKind.CONTINUE to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_continue_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_continue_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_continue_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_continue_roast,
        ),
        CompanionKind.NEAR_COMPLETION to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_near_completion_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_near_completion_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_near_completion_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_near_completion_roast,
        ),
        CompanionKind.BACKLOG to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_backlog_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_backlog_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_backlog_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_backlog_roast,
        ),
        CompanionKind.ACHIEVEMENT to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_achievement_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_achievement_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_achievement_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_achievement_roast,
        ),
        CompanionKind.DAILY_GOAL to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_daily_goal_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_daily_goal_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_daily_goal_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_daily_goal_roast,
        ),
        CompanionKind.WEEKLY_GOAL to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_weekly_goal_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_weekly_goal_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_weekly_goal_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_weekly_goal_roast,
        ),
        CompanionKind.MONTHLY_GOAL to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_monthly_goal_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_monthly_goal_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_monthly_goal_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_monthly_goal_roast,
        ),
        CompanionKind.STREAK to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_streak_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_streak_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_streak_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_streak_roast,
        ),
        CompanionKind.MILESTONE to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_milestone_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_milestone_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_milestone_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_milestone_roast,
        ),
        CompanionKind.BOOK_COMPLETED to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_book_completed_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_book_completed_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_book_completed_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_book_completed_roast,
        ),
        CompanionKind.WEEKLY_RECAP to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_weekly_recap_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_weekly_recap_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_weekly_recap_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_weekly_recap_roast,
        ),
        CompanionKind.SERIES_CONTINUATION to mapOf(
            CompanionTone.MINIMAL to R.array.reading_companion_templates_series_continuation_minimal,
            CompanionTone.ENCOURAGING to R.array.reading_companion_templates_series_continuation_encouraging,
            CompanionTone.WITTY to R.array.reading_companion_templates_series_continuation_witty,
            CompanionTone.ROAST to R.array.reading_companion_templates_series_continuation_roast,
        ),
    )

    fun tonesMissingAlternatives(resolve: (Int) -> List<String>): List<String> = options.flatMap { (kind, byTone) ->
        CompanionTone.entries.filterNot { it == CompanionTone.SURPRISE }
            .filter { byTone[it]?.let(resolve).orEmpty().size < 2 }
            .map { "$kind/$it" }
    }

    fun hasMultipleOptionsForEveryTone(resolve: (Int) -> List<String>): Boolean = tonesMissingAlternatives(resolve).isEmpty()

    fun render(kind: CompanionKind, tone: CompanionTone, explicit: Boolean, seed: Int, values: Map<String, String> = emptyMap(), recent: Set<String> = emptySet(), resolve: (Int) -> List<String>): String {
        val selectedTone = when (tone) {
            CompanionTone.SURPRISE -> listOf(CompanionTone.MINIMAL, CompanionTone.ENCOURAGING, CompanionTone.WITTY, CompanionTone.ROAST)
                .let { if (explicit) it else it.dropLast(1) }[Math.floorMod(seed, if (explicit) 4 else 3)]
            else -> if (tone == CompanionTone.ROAST && !explicit) CompanionTone.WITTY else tone
        }
        val templates = resolve(options.getValue(kind).getValue(selectedTone))
        val available = templates.filterNot { it in recent }.ifEmpty { templates }
        return available[Math.floorMod(seed, available.size)].replace(Regex("\\{([a-zA-Z]+)\\}")) { values[it.groupValues[1]] ?: "" }
    }
}
