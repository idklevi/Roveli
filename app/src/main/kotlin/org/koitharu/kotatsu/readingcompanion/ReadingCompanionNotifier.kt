package org.koitharu.kotatsu.readingcompanion

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.stats.ui.StatsActivity

internal object ReadingCompanionNotifier {
    fun showPreview(context: Context, settings: ReadingCompanionSettings) {
        if (android.os.Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(NotificationChannelCompat.Builder(ReadingCompanionWorker.CHANNEL_REMINDERS, NotificationManagerCompat.IMPORTANCE_LOW).setName(context.getString(R.string.reading_reminders)).build())
        val body = CompanionTemplates.render(CompanionKind.GOAL, settings.tone, settings.explicit, System.currentTimeMillis().toInt(),
            resolve = { context.resources.getStringArray(it).toList() })
        val pending = PendingIntent.getActivity(context, 7302, Intent(context, StatsActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify("reading-companion-preview", 7302, NotificationCompat.Builder(context, ReadingCompanionWorker.CHANNEL_REMINDERS)
            .setSmallIcon(R.drawable.ic_roveli_notification).setContentTitle(context.getString(R.string.reading_companion)).setContentText(body)
            .setContentIntent(pending).setAutoCancel(true).build())
    }
}
