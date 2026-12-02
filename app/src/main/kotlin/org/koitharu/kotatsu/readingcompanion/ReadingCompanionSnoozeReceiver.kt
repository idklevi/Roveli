package org.koitharu.kotatsu.readingcompanion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

class ReadingCompanionSnoozeReceiver : BroadcastReceiver() {
	override fun onReceive(context: Context, intent: Intent?) {
		val appContext = context.applicationContext
		val settings = ReadingCompanionSettings(appContext)
		if (!settings.enabled) return
		val now = ReadingCompanionClock.nowMillis()
		val delay = ReadingCompanionPolicy.snoozeDelayMillis(
			now, settings.lastNotifiedAt, settings.snoozeMinutes, settings.minimumIntervalHours,
		)
		val request = OneTimeWorkRequestBuilder<ReadingCompanionWorker>()
			.setInitialDelay(delay, TimeUnit.MILLISECONDS)
			.build()
		WorkManager.getInstance(appContext).enqueueUniqueWork(SNOOZE_WORK, ExistingWorkPolicy.REPLACE, request)
		NotificationManagerCompat.from(appContext).cancel("reading-companion", 2056)
	}

	companion object {
		const val SNOOZE_WORK = "reading-companion-snooze"
	}
}
