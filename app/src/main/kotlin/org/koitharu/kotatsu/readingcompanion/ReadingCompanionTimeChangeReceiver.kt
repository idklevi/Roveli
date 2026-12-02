package org.koitharu.kotatsu.readingcompanion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ReadingCompanionTimeChangeReceiver : BroadcastReceiver() {
	 override fun onReceive(context: Context, intent: Intent) {
		ReadingCompanionScheduler.reschedule(context.applicationContext)
	 }
}
