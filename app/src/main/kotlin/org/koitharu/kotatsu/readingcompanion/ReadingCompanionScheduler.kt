package org.koitharu.kotatsu.readingcompanion

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

internal object ReadingCompanionScheduler {
    fun reschedule(context: Context) {
        val manager = WorkManager.getInstance(context)
        val settings = ReadingCompanionSettings(context)
        if (!settings.enabled) {
            manager.cancelUniqueWork(ReadingCompanionWorker.WORK_NAME)
            manager.cancelUniqueWork(ReadingCompanionWorker.RECAP_WORK_NAME)
            manager.cancelUniqueWork(ReadingCompanionSnoozeReceiver.SNOOZE_WORK)
            androidx.core.app.NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
            return
        }
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(ReadingCompanionClock.nowMillis()), ZoneId.systemDefault())
        val next = ReadingCompanionPolicy.nextReminder(now, settings.reminderTime, settings.enabledDays) ?: run {
            manager.cancelUniqueWork(ReadingCompanionWorker.WORK_NAME)
            null
        }
        if (next != null) {
            val delay = Duration.between(now, next).toMillis().coerceAtLeast(0)
            val request = PeriodicWorkRequestBuilder<ReadingCompanionWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .build()
            manager.enqueueUniquePeriodicWork(ReadingCompanionWorker.WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
        if (settings.weeklyRecapEnabled) {
            val recapAt = ReadingCompanionPolicy.nextReminder(now, settings.weeklyRecapTime, setOf(settings.weeklyRecapDay))
                ?: return
            val recapDelay = Duration.between(now, recapAt).toMillis().coerceAtLeast(0)
            val recapRequest = PeriodicWorkRequestBuilder<ReadingCompanionWorker>(7, TimeUnit.DAYS)
                .setInitialDelay(recapDelay, TimeUnit.MILLISECONDS)
                .build()
            manager.enqueueUniquePeriodicWork(ReadingCompanionWorker.RECAP_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, recapRequest)
        } else {
            manager.cancelUniqueWork(ReadingCompanionWorker.RECAP_WORK_NAME)
        }
    }
}
