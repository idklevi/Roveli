package org.koitharu.kotatsu.readingcompanion

import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.app.PendingIntent
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.hilt.work.HiltWorker
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.nav.ReaderIntent
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.db.entity.toMangaTags
import org.koitharu.kotatsu.novels.NovelStore
import org.koitharu.kotatsu.novels.NovelLibraryRepository
import org.koitharu.kotatsu.novels.epubId
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.stats.data.ReadingPaceRepository
import org.koitharu.kotatsu.history.data.LibraryRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalTime
import java.time.ZoneId
import java.time.Instant
import java.util.zip.ZipFile
import java.util.concurrent.TimeUnit

@HiltWorker
class ReadingCompanionWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val database: MangaDatabase,
    private val readingPace: ReadingPaceRepository,
    private val achievements: ReadingAchievementRepository,
    private val novels: NovelLibraryRepository,
    private val localMangaIndex: LocalMangaIndex,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = deliveryMutex.withLock {
        deliver()
    }

    private suspend fun deliver(): Result {
        val settings = ReadingCompanionSettings(applicationContext)
        if (!settings.enabled) return Result.success()
        createChannels()
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return Result.success()
        val notificationManager = NotificationManagerCompat.from(applicationContext)
        if (!notificationManager.areNotificationsEnabled()) return Result.success()
        val now = ReadingCompanionClock.nowMillis()
        val zone = ZoneId.systemDefault()
        val localNow = Instant.ofEpochMilli(now).atZone(zone)
        val today = localNow.toLocalDate()
        val localTime = localNow.toLocalTime()
        val quiet = ReadingCompanionPolicy.inQuietHours(localTime, settings.quietStart, settings.quietEnd)
        val regularDeliveryAllowed = today.dayOfWeek in settings.enabledDays &&
            ReadingCompanionPolicy.reminderTimeReached(localTime, settings.reminderTime) && !quiet
        val recapMonday = ReadingCompanionPolicy.dueWeeklyRecapPeriod(
            localNow, settings.weeklyRecapDay, settings.weeklyRecapTime,
        )
        val recapPeriod = recapMonday?.let { "${it}_${it.plusDays(6)}" }
        val recapDeliveryAllowed = settings.weeklyRecapEnabled && recapMonday != null && !quiet &&
            settings.lastWeeklyRecapPeriod != recapPeriod
        if (!regularDeliveryAllowed && !recapDeliveryAllowed) return Result.success()
        val goalOverview = achievements.overview(now)
        val sessions = database.getStatsDao().findDashboardSessions(today.atStartOfDay(zone).toInstant().toEpochMilli(), now, emptySet())
        val todayMs = goalOverview.todayMillis
        val hourStart = now - TimeUnit.HOURS.toMillis(1)
        val activeRecently = sessions.any { it.startedAt + it.duration >= hourStart }
        if (activeRecently && !recapDeliveryAllowed) return Result.success()
        val dayKey = today.toString()
        val countPrefs = applicationContext.getSharedPreferences("reading-companion-delivery", Context.MODE_PRIVATE)
        if (countPrefs.getInt("count_$dayKey", 0) >= settings.maxPerDay) return Result.success()
        if (now - settings.lastNotifiedAt < TimeUnit.HOURS.toMillis(settings.minimumIntervalHours.toLong())) return Result.success()

        val candidates = mutableListOf<CompanionCandidate>()
        val pendingEvents = achievements.pending(now)
        val pendingAchievement = pendingEvents.firstOrNull { achievements.isNotificationEnabled(it.type) }
        val completionEventForSeries = pendingEvents.firstOrNull { it.type == "SERIES_CONTINUATION" }
        val seriesCompletionEvent = completionEventForSeries?.takeIf { settings.seriesContinuationEnabled }
        val seriesTarget = if (seriesCompletionEvent != null) {
            seriesCompletionEvent.titleId?.let { database.getMangaDao().find(it)?.toManga()?.epubId() }
                ?.let { novels.nextAvailableSeriesBook(it) }
        } else null
        if (pendingAchievement != null) {
            candidates += CompanionCandidate(
                achievementCompanionKind(pendingAchievement.type),
                applicationContext.getString(R.string.reading_companion_achievement_title),
                achievementBody(pendingAchievement, settings.showTitle),
                ReadingCompanionPolicy.achievementPriority(pendingAchievement.type, pendingAchievement.progressPercent),
            )
        }
        if (seriesTarget != null) {
            candidates += CompanionCandidate(
                CompanionKind.SERIES_CONTINUATION,
                applicationContext.getString(R.string.reading_companion_series_notification_title),
                "",
                125,
            )
        }
        if (regularDeliveryAllowed && settings.goalEnabled && settings.dailyGoalMinutes > 0 && !ReadingCompanionPolicy.dailyGoalMet(todayMs, settings.dailyGoalMinutes * 60_000L)) {
            val remainingMinutes = ((settings.dailyGoalMinutes * 60_000L - todayMs + 59_999L) / 60_000L).toInt()
            candidates += CompanionCandidate(
                CompanionKind.GOAL, "Reading reminder",
                applicationContext.resources.getQuantityString(R.plurals.reading_companion_goal_reminder_body, remainingMinutes, remainingMinutes), 30,
            )
        }
        val lastSession = database.getStatsDao().findLatestSessionTime()
        val inactive = if (lastSession == null) settings.inactivityDays else TimeUnit.MILLISECONDS.toDays(now - lastSession).toInt()
        if (regularDeliveryAllowed && settings.inactivityEnabled && inactive >= settings.inactivityDays) candidates += CompanionCandidate(
            CompanionKind.INACTIVITY, "Pick up a story",
            applicationContext.resources.getQuantityString(R.plurals.reading_companion_inactivity_body, inactive, inactive), 80,
        )

        if (recapDeliveryAllowed) {
            candidates += CompanionCandidate(
                CompanionKind.WEEKLY_RECAP,
                applicationContext.getString(R.string.reading_companion_weekly_recap_title),
                weeklyRecapBody(settings, recapMonday!!, now, zone, goalOverview.currentStreak, goalOverview.weekMillis, goalOverview.weeklyGoalMinutes),
                130,
            )
        }

        val history = database.getHistoryDao().findAll(0, 200)
        val unfinished = history.filter { it.history.deletedAt == 0L && it.history.percent < 1f }
        val recent = unfinished.maxByOrNull { it.history.updatedAt }.takeIf { settings.continueEnabled }
        var unreadCount = 0
        var backlogRows: List<LibraryRow> = emptyList()
        if (regularDeliveryAllowed && recent != null) {
            val manga = recent.manga.toManga(recent.tags.toMangaTags(), null)
            val percent = (recent.history.percent * 100).toInt().coerceIn(0, 99)
            val body = continueReadingBody(manga, recent.history.percent, recent.history.chapterId, recent.history.page, settings.showTitle)
            candidates += CompanionCandidate(CompanionKind.CONTINUE, "Continue reading", body, if (percent >= 80) 100 else 50)
        }
        val nearlyFinished = unfinished
            .filter { it.history.percent >= .9f }
            .maxByOrNull { it.history.updatedAt }
        if (regularDeliveryAllowed && settings.nearCompletionEnabled && nearlyFinished != null) {
            val title = nearlyFinished.manga.title.takeIf { settings.showTitle }
                ?: applicationContext.getString(R.string.reading_companion_current_title)
            val percent = nearlyFinished.history.percent.times(100).toInt().coerceIn(90, 99)
            candidates += CompanionCandidate(
                CompanionKind.NEAR_COMPLETION,
                applicationContext.getString(R.string.reading_companion_near_completion),
                applicationContext.getString(R.string.reading_companion_near_completion_body, percent, title),
                105,
            )
        }
        if (regularDeliveryAllowed && settings.backlogEnabled) {
            val rows = database.getHistoryDao().findLibraryRows()
            val memberships = database.getHistoryDao().findLibraryCategoryMemberships()
                .groupBy({ it.mangaId }, { it.categoryId })
                .mapValues { (_, ids) -> ids.toSet() }
            val offlineIds = rows.filter { isAvailableOffline(it) }.mapTo(HashSet()) { it.id }
            backlogRows = ReadingBacklogFilter.filter(
                rows, settings.enabledContentTypes, settings.backlogCategoryIds, memberships,
                isAvailableOffline = { it.id in offlineIds },
            )
            val counts = ReadingCompanionPolicy.backlogCounts(backlogRows.map { it.percent })
            unreadCount = counts.unread
            if (counts.unread + counts.unfinished > 0) candidates += CompanionCandidate(
                CompanionKind.BACKLOG, applicationContext.getString(R.string.reading_companion_backlog_title),
                applicationContext.getString(R.string.reading_companion_backlog_body, counts.unread, counts.unfinished), 20,
            )
        }
        val chosen = ReadingCompanionPolicy.select(candidates) ?: return Result.success()
        val template = CompanionTemplates.render(
            chosen.kind,
            settings.tone,
            settings.explicit,
            today.dayOfYear,
            mapOf(
                "count" to unreadCount.toString(),
                "unread" to unreadCount.toString(),
                "unfinished" to backlogRows
                    .count { (it.percent ?: 0f) > 0f && (it.percent ?: 0f) < 1f }.toString(),
                "title" to (seriesTarget?.manga?.title?.takeIf { settings.showTitle }
                    ?: nearlyFinished?.manga?.title?.takeIf { settings.showTitle }
                    ?: pendingAchievement?.title?.takeIf { settings.showTitle }
                    ?: applicationContext.getString(R.string.reading_companion_current_title)),
                "percent" to (nearlyFinished?.history?.percent?.times(100)?.toInt()?.coerceIn(90, 99)
                    ?: pendingAchievement?.progressPercent ?: 0).toString(),
                "near_percent" to (nearlyFinished?.history?.percent?.times(100)?.toInt()?.coerceIn(90, 99) ?: 90).toString(),
                "achievement" to (pendingAchievement?.let(::achievementTitle) ?: applicationContext.getString(R.string.reading_companion_achievement_title)),
                "series" to (seriesTarget?.seriesName?.takeIf { settings.showTitle } ?: applicationContext.getString(R.string.reading_companion_current_title)),
            ),
            settings.recentTemplates.toSet(),
            resolve = { applicationContext.resources.getStringArray(it).toList() },
        )
        val body = chosen.body.ifBlank { template }
        val contentIntent = if (chosen.kind == CompanionKind.CONTINUE && recent != null) {
            val manga = recent.manga.toManga(recent.tags.toMangaTags(), null)
            PendingIntent.getActivity(applicationContext, manga.id.hashCode(), ReaderIntent.Builder(applicationContext).manga(manga).build().intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        } else if (chosen.kind == CompanionKind.SERIES_CONTINUATION && seriesTarget != null) {
            PendingIntent.getActivity(applicationContext, seriesTarget.manga.id.hashCode(), ReaderIntent.Builder(applicationContext).manga(seriesTarget.manga).build().intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        } else if (chosen.kind == CompanionKind.NEAR_COMPLETION && nearlyFinished != null) {
            val manga = nearlyFinished.manga.toManga(nearlyFinished.tags.toMangaTags(), null)
            PendingIntent.getActivity(applicationContext, manga.id.hashCode(), ReaderIntent.Builder(applicationContext).manga(manga).build().intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        } else if (chosen.kind in setOf(CompanionKind.MILESTONE, CompanionKind.BOOK_COMPLETED) && pendingAchievement?.titleId != null) {
            val manga = database.getMangaDao().find(pendingAchievement.titleId)?.toManga()
            if (manga != null) PendingIntent.getActivity(applicationContext, manga.id.hashCode(), ReaderIntent.Builder(applicationContext).manga(manga).build().intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            else PendingIntent.getActivity(applicationContext, 7301, Intent(applicationContext, org.koitharu.kotatsu.stats.ui.StatsActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        } else if (chosen.kind == CompanionKind.BACKLOG) {
            PendingIntent.getActivity(
                applicationContext, 7301,
                Intent(applicationContext, org.koitharu.kotatsu.history.ui.HistoryActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            PendingIntent.getActivity(applicationContext, 7301, Intent(applicationContext, org.koitharu.kotatsu.stats.ui.StatsActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
        val snoozeIntent = Intent(applicationContext, ReadingCompanionSnoozeReceiver::class.java)
        val snoozePending = PendingIntent.getBroadcast(
            applicationContext, 2056, snoozeIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val privateVersion = NotificationCompat.Builder(applicationContext, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_roveli_notification)
            .setContentTitle(applicationContext.getString(R.string.reading_companion_private_title))
            .setContentText(applicationContext.getString(R.string.reading_companion_private_body))
            .build()
        val titleManga = when (chosen.kind) {
            CompanionKind.CONTINUE -> recent?.manga?.toManga(recent.tags.toMangaTags(), null)
            CompanionKind.NEAR_COMPLETION -> nearlyFinished?.manga?.toManga(nearlyFinished.tags.toMangaTags(), null)
            CompanionKind.ACHIEVEMENT, CompanionKind.MILESTONE, CompanionKind.BOOK_COMPLETED -> pendingAchievement?.titleId?.let { database.getMangaDao().find(it)?.toManga() }
            CompanionKind.SERIES_CONTINUATION -> seriesTarget?.manga
            else -> null
        }
        val cover = if (settings.showCover && titleManga?.epubId() != null) decodeLocalCover(titleManga.coverUrl) else null
        val notificationBuilder = NotificationCompat.Builder(applicationContext, CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_roveli_notification)
            .setContentTitle(if (chosen.kind == CompanionKind.SERIES_CONTINUATION) chosen.title else template)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(if (settings.hideIdentifyingOnLockScreen) NotificationCompat.VISIBILITY_PRIVATE else NotificationCompat.VISIBILITY_PUBLIC)
        if (settings.hideIdentifyingOnLockScreen) notificationBuilder.setPublicVersion(privateVersion)
        if (cover != null) {
            notificationBuilder.setLargeIcon(cover)
                .setStyle(NotificationCompat.BigPictureStyle().bigPicture(cover).bigLargeIcon(cover))
        }
        if (chosen.kind == CompanionKind.CONTINUE) {
            notificationBuilder.addAction(R.drawable.ic_roveli_notification, applicationContext.getString(R.string.reading_companion_action_continue), contentIntent)
        }
        if (chosen.kind == CompanionKind.SERIES_CONTINUATION && seriesTarget != null) {
            notificationBuilder.addAction(R.drawable.ic_roveli_notification, applicationContext.getString(R.string.reading_companion_action_read_next), contentIntent)
            val seriesIntent = Intent(applicationContext, org.koitharu.kotatsu.main.ui.MainActivity::class.java)
                .putExtra(org.koitharu.kotatsu.main.ui.MainActivity.EXTRA_OPEN_SERIES_ID, seriesTarget.seriesId)
            notificationBuilder.addAction(R.drawable.ic_roveli_notification, applicationContext.getString(R.string.reading_companion_action_view_series), PendingIntent.getActivity(
                applicationContext, 7305, seriesIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ))
        }
        notificationBuilder
            .addAction(R.drawable.ic_roveli_notification, applicationContext.getString(R.string.reading_companion_action_snooze), snoozePending)
            .addAction(R.drawable.ic_roveli_notification, applicationContext.getString(R.string.reading_companion_action_library), PendingIntent.getActivity(
                applicationContext, 7303, Intent(applicationContext, org.koitharu.kotatsu.history.ui.HistoryActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ))
            .addAction(R.drawable.ic_roveli_notification, applicationContext.getString(R.string.reading_companion_action_statistics), PendingIntent.getActivity(
                applicationContext, 7304, Intent(applicationContext, org.koitharu.kotatsu.stats.ui.StatsActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ))
        val deliveryChannel = when (chosen.kind) {
            in ACHIEVEMENT_KINDS -> CHANNEL_ACHIEVEMENTS
            CompanionKind.WEEKLY_RECAP -> CHANNEL_RECAP
            else -> CHANNEL_REMINDERS
        }
        if (Build.VERSION.SDK_INT >= 26 && applicationContext.getSystemService(NotificationManager::class.java)
                ?.getNotificationChannel(deliveryChannel)?.importance == NotificationManager.IMPORTANCE_NONE) return Result.success()
        val notification = notificationBuilder.setChannelId(deliveryChannel).build()
        val deliveryUpdate = countPrefs.edit()
            .putLong("lastNotifiedAt", now)
            .putInt("count_$dayKey", countPrefs.getInt("count_$dayKey", 0) + 1)
        if (chosen.kind == CompanionKind.WEEKLY_RECAP) deliveryUpdate.putString("lastWeeklyRecapPeriod", recapPeriod)
        val reserved = deliveryUpdate.commit()
        if (!reserved) return Result.retry()
        settings.recentTemplates = settings.recentTemplates + template
        notificationManager.notify(TAG, NOTIFICATION_ID, notification)
        if (chosen.kind in ACHIEVEMENT_KINDS && pendingAchievement != null) {
            achievements.markDelivered(pendingAchievement.eventId, now)
        } else if (chosen.kind == CompanionKind.SERIES_CONTINUATION && seriesCompletionEvent != null) {
            achievements.markDelivered(seriesCompletionEvent.eventId, now)
        }
        return Result.success()
    }

    private suspend fun weeklyRecapBody(
        settings: ReadingCompanionSettings,
        monday: java.time.LocalDate,
        now: Long,
        zone: ZoneId,
        streak: Int,
        weekMillis: Long,
        goalMinutes: Int,
    ): String {
        val mondayMillis = monday.atStartOfDay(zone).toInstant().toEpochMilli()
        val weekEndMillis = monday.plusWeeks(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val currentEndMillis = minOf(now, weekEndMillis)
        val sessions = database.getStatsDao().findAchievementSessions()
            .asSequence()
            .mapNotNull { session ->
                val start = maxOf(session.startedAt, mondayMillis)
                val end = minOf(session.startedAt + session.duration, currentEndMillis)
                if (end <= start) null else AchievementSession(session.mangaId, start, end - start, session.contentType)
            }
            .filter { settings.goalContentScope == AchievementContentScope.ALL ||
                (settings.goalContentScope == AchievementContentScope.EPUB) == (it.contentType == "EPUB") }
            .toList()
        val totals = ReadingGoalCalculator.dailyTotals(sessions, zone)
        val currentThrough = Instant.ofEpochMilli(currentEndMillis).atZone(zone).toLocalDate()
        val days = totals.filterKeys { !it.isBefore(monday) && !it.isAfter(currentThrough) }
        val total = days.values.sum()
        val previousStart = monday.minusWeeks(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val previousWeekEnd = monday.atStartOfDay(zone).toInstant().toEpochMilli()
        val previousEnd = minOf(
            Instant.ofEpochMilli(currentEndMillis).atZone(zone).minusWeeks(1).toInstant().toEpochMilli(),
            previousWeekEnd,
        )
        val previousSessions = database.getStatsDao().findAchievementSessions()
            .mapNotNull { session ->
                val start = maxOf(session.startedAt, previousStart)
                val end = minOf(session.startedAt + session.duration, previousEnd)
                if (end <= start) null else (end - start) to session.contentType
            }
            .filter { settings.goalContentScope == AchievementContentScope.ALL ||
                (settings.goalContentScope == AchievementContentScope.EPUB) == (it.second == "EPUB") }
        val previousTotal = previousSessions.sumOf { it.first }
        val completed = database.getReadingAchievementDao().countCompletions(mondayMillis, minOf(now + 1, weekEndMillis), settings.goalContentScope.name)
        val epubMillis = sessions.filter { it.contentType == "EPUB" }.sumOf { it.duration }
        val otherMillis = total - epubMillis
        val mostReadId = sessions.groupBy { it.mangaId }
            .maxByOrNull { (_, rows) -> rows.sumOf { it.duration } }?.key
        val mostReadTitle = if (settings.showTitle && mostReadId != null) {
            database.getMangaDao().find(mostReadId)?.toManga()?.title
                ?.let { applicationContext.getString(R.string.reading_companion_weekly_recap_most_read, it) }
                .orEmpty()
        } else ""
        val averageMinutes = if (days.isEmpty()) 0 else total / days.size / 60_000L
        val comparison = if (previousTotal > 0L) {
            val delta = ((total - previousTotal) * 100 / previousTotal).toInt()
            applicationContext.getString(R.string.reading_companion_weekly_recap_comparison, delta)
        } else applicationContext.getString(R.string.reading_companion_weekly_recap_no_comparison)
        val progress = if (goalMinutes > 0) applicationContext.getString(
            R.string.reading_companion_weekly_recap_goal, weekMillis / 60_000L, goalMinutes,
        ) else applicationContext.getString(R.string.reading_companion_weekly_recap_goal_off)
        return applicationContext.getString(
            R.string.reading_companion_weekly_recap_body,
            total / 60_000L,
            days.size,
            averageMinutes,
            completed,
            epubMillis / 60_000L,
            otherMillis / 60_000L,
            streak,
            progress,
            comparison,
            mostReadTitle,
        )
    }

    private fun achievementBody(event: ReadingAchievementEntity, showTitle: Boolean): String {
        val title = event.title?.takeIf { showTitle } ?: applicationContext.getString(R.string.reading_companion_current_title)
        return when (event.type) {
            "PROGRESS" -> applicationContext.getString(R.string.reading_companion_milestone_body, event.progressPercent ?: 0, title)
            "BOOK_COMPLETED" -> applicationContext.getString(R.string.reading_companion_completion_body, title)
            "DAILY_GOAL" -> applicationContext.getString(R.string.reading_companion_daily_achieved_body)
            "WEEKLY_GOAL" -> applicationContext.getString(R.string.reading_companion_weekly_achieved_body)
            "MONTHLY_GOAL" -> applicationContext.getString(R.string.reading_companion_monthly_achieved_body)
            "STREAK" -> applicationContext.resources.getQuantityString(R.plurals.reading_companion_streak_body, event.progressPercent ?: 0, event.progressPercent ?: 0)
            else -> applicationContext.getString(R.string.reading_companion_private_body)
        }
    }

    private fun achievementTitle(event: ReadingAchievementEntity): String = applicationContext.getString(when (event.type) {
        "DAILY_GOAL" -> R.string.reading_companion_daily_achievement_title
        "WEEKLY_GOAL" -> R.string.reading_companion_weekly_achievement_title
        "MONTHLY_GOAL" -> R.string.reading_companion_monthly_achievement_title
        "STREAK" -> R.string.reading_companion_streak_achievement_title
        "PROGRESS" -> R.string.reading_companion_milestone_achievement_title
        "BOOK_COMPLETED" -> R.string.reading_companion_completion_achievement_title
        else -> R.string.reading_companion_achievement_title
    })

    private suspend fun isAvailableOffline(row: LibraryRow): Boolean {
        val uri = Uri.parse(row.url)
        if (uri.scheme == "file") {
            val file = java.io.File(uri.path ?: return false)
            if (!file.exists() || !file.canRead()) return false
        }
        val indexed = runCatching { localMangaIndex.get(row.id, withDetails = false) }.getOrNull() ?: return false
        val epubId = indexed.manga.epubId()
        if (epubId != null) {
            val file = novels.store.file(epubId)
            if (!ReadingCompanionPolicy.isReadableLocalContent(file) || !file.isFile) return false
            return runCatching {
                val chapters = novels.store.open(epubId).book.chapters
                ZipFile(file).use { archive ->
                    archive.getEntry("META-INF/container.xml") != null &&
                        chapters.any { archive.getEntry(it.path) != null }
                }
            }.getOrDefault(false)
        }
        return ReadingCompanionPolicy.isReadableLocalContent(indexed.file)
    }

    private fun decodeLocalCover(coverUrl: String?): Bitmap? = runCatching {
        val uri = Uri.parse(coverUrl ?: return null)
        if (uri.scheme != "file") return null
        val file = java.io.File(uri.path ?: return null)
        if (!file.isFile || file.length() !in 1..512L * 1024L) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > 2_000_000L) return null
        var sample = 1
        while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 768) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        })
    }.getOrNull()

    private suspend fun continueReadingBody(manga: org.koitharu.kotatsu.parsers.model.Manga, progress: Float, chapterId: Long, page: Int, showTitle: Boolean): String {
        val title = if (showTitle) manga.title else applicationContext.getString(R.string.reading_companion_current_title)
        val epubId = manga.epubId()
        val averageDailyMillis = recentAverageDailyReadingMillis(manga.id)
        var chapterPageCount: Int? = null
        var remainingChapterPages: Int? = null
        val estimate = if (epubId != null) withContext(Dispatchers.IO) {
            runCatching {
                val store = NovelStore(applicationContext)
                val item = store.open(epubId)
                val chapter = store.resumeChapter(epubId) ?: store.chapter(epubId)
                val position = store.resumePosition(epubId, chapter)
                ReadingCompanionPolicy.estimateEpub(
                    store.remainingReadableWords(item, chapter, position),
                    readingPace.epubWordsPerMinute(manga.id),
                    averageDailyMillis,
                )
            }.getOrNull()
        } else {
            val pageCount = readingPace.knownChapterPageCount(manga.id, chapterId)
            chapterPageCount = pageCount.takeIf { it > 0 }
            remainingChapterPages = (pageCount - page - 1).takeIf { pageCount > 0 && it > 0 }
            ReadingCompanionPolicy.estimatePages(
                remainingChapterPages,
                emptyList(), readingPace.mangaMillisPerPage(manga.id).let { samples ->
                    ReadingCompanionPolicy.robustMean(samples, 1_000L, 300_000L)
                },
            )
        }
        return ReadingCompanionText.continueReading(
            applicationContext, progress, title, estimate ?: PaceEstimate(null, null),
            chapterPage = if (chapterPageCount != null) page + 1 else null,
            chapterPageCount = chapterPageCount,
            remainingChapterPages = remainingChapterPages,
        )
    }

    private suspend fun recentAverageDailyReadingMillis(mangaId: Long): Long {
        val now = ReadingCompanionClock.nowMillis()
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val from = today.minusDays(13).atStartOfDay(zone).toInstant().toEpochMilli()
        val sessions = database.getStatsDao().findDashboardSessions(from, now, emptySet(), mangaId)
        return sessions.filter { it.duration > 0 }.sumOf { it.duration } / 14L
    }

    private fun createChannels() {
        val manager = NotificationManagerCompat.from(applicationContext)
        manager.createNotificationChannel(androidx.core.app.NotificationChannelCompat.Builder(CHANNEL_REMINDERS, NotificationManagerCompat.IMPORTANCE_LOW).setName("Reading reminders").build())
        manager.createNotificationChannel(androidx.core.app.NotificationChannelCompat.Builder(CHANNEL_ACHIEVEMENTS, NotificationManagerCompat.IMPORTANCE_LOW).setName("Reading achievements").build())
        manager.createNotificationChannel(androidx.core.app.NotificationChannelCompat.Builder(CHANNEL_RECAP, NotificationManagerCompat.IMPORTANCE_LOW).setName("Reading summaries").build())
    }

    companion object {
        const val WORK_NAME = "reading-companion-daily"
        const val RECAP_WORK_NAME = "reading-companion-weekly-recap"
        private val deliveryMutex = Mutex()
        private const val TAG = "reading-companion"
        private const val NOTIFICATION_ID = 2056
        const val CHANNEL_REMINDERS = "reading_reminders"
        const val CHANNEL_ACHIEVEMENTS = "reading_achievements"
        const val CHANNEL_RECAP = "reading_recap"
        private val ACHIEVEMENT_KINDS = setOf(
            CompanionKind.ACHIEVEMENT, CompanionKind.DAILY_GOAL, CompanionKind.WEEKLY_GOAL,
            CompanionKind.MONTHLY_GOAL, CompanionKind.STREAK, CompanionKind.MILESTONE, CompanionKind.BOOK_COMPLETED,
        )
    }
}

private fun achievementCompanionKind(type: String): CompanionKind = when (type) {
    "DAILY_GOAL" -> CompanionKind.DAILY_GOAL
    "WEEKLY_GOAL" -> CompanionKind.WEEKLY_GOAL
    "MONTHLY_GOAL" -> CompanionKind.MONTHLY_GOAL
    "STREAK" -> CompanionKind.STREAK
    "PROGRESS" -> CompanionKind.MILESTONE
    "BOOK_COMPLETED" -> CompanionKind.BOOK_COMPLETED
    else -> CompanionKind.ACHIEVEMENT
}
