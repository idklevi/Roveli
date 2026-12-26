package org.koitharu.kotatsu.novels

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import javax.inject.Inject

/** Keeps read aloud running outside the reader and shows its playback controls. */
@AndroidEntryPoint
class NovelSpeechService : Service() {

	@Inject
	lateinit var player: NovelSpeechPlayer

	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
	private lateinit var session: MediaSession

	override fun onCreate() {
		super.onCreate()
		NotificationManagerCompat.from(this).createNotificationChannel(
			NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
				.setName(getString(R.string.novel_tts)).setShowBadge(false).build(),
		)
		session = MediaSession(this, "RoveliReadAloud").apply {
			setCallback(object : MediaSession.Callback() {
				override fun onPlay() = player.play()
				override fun onPause() = player.pause()
				override fun onStop() = player.stop()
				override fun onSkipToNext() = player.skip(1)
				override fun onSkipToPrevious() = player.skip(-1)
			})
			isActive = true
		}
		// startForegroundService() requires this even if playback has already ended.
		show(player.state.value)
		scope.launch {
			player.state.collect { state ->
				if (state != null) show(state) else {
					ServiceCompat.stopForeground(this@NovelSpeechService, ServiceCompat.STOP_FOREGROUND_REMOVE)
					stopSelf()
				}
			}
		}
	}

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
		show(player.state.value)
		when (intent?.action) {
			ACTION_TOGGLE -> player.toggle()
			ACTION_NEXT -> player.skip(1)
			ACTION_PREVIOUS -> player.skip(-1)
			ACTION_STOP -> player.stop()
		}
		if (player.state.value == null) stopSelf()
		return START_NOT_STICKY
	}

	override fun onTaskRemoved(rootIntent: Intent?) = player.stop()

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onDestroy() {
		scope.cancel()
		session.release()
		super.onDestroy()
	}

	private fun show(state: NovelSpeechPlayer.State?) {
		val book = state?.takeUnless { it.isPrivate }?.book?.book
		val title = book?.title?.takeIf(String::isNotBlank) ?: getString(R.string.novel_tts)
		val chapter = book?.chapters?.getOrNull(state.chapter)?.title.orEmpty()
		session.setMetadata(
			MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
				.putString(MediaMetadata.METADATA_KEY_ARTIST, chapter).build(),
		)
		session.setPlaybackState(
			PlaybackState.Builder().setActions(
				PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
					PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
			).setState(
				if (state?.isPlaying == true) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
				PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f,
			).build(),
		)
		runCatching {
			ServiceCompat.startForeground(
				this, NOTIFICATION_ID, notification(state, title, chapter),
				if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
			)
		}.onFailure { android.util.Log.w("NovelSpeechService", "Could not stay in the foreground", it) }
	}

	private fun notification(state: NovelSpeechPlayer.State?, title: String, chapter: String): Notification {
		@Suppress("DEPRECATION")
		val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
		val isPlaying = state?.isPlaying == true
		builder.setSmallIcon(R.drawable.ic_roveli_notification)
			.setContentTitle(title)
			.setContentText(chapter)
			.setOngoing(isPlaying)
			.setShowWhen(false)
			.setCategory(Notification.CATEGORY_TRANSPORT)
			.setVisibility(Notification.VISIBILITY_PUBLIC)
			.setDeleteIntent(command(ACTION_STOP))
			.addAction(action(R.drawable.ic_speech_previous, R.string.novel_speech_previous, ACTION_PREVIOUS))
			.addAction(
				if (isPlaying) action(R.drawable.ic_action_pause, R.string.novel_speech_pause, ACTION_TOGGLE)
				else action(R.drawable.ic_play, R.string.novel_speech_play, ACTION_TOGGLE),
			)
			.addAction(action(R.drawable.ic_speech_next, R.string.novel_speech_next, ACTION_NEXT))
			.addAction(action(R.drawable.ic_speech_stop, R.string.novel_stop_tts, ACTION_STOP))
			.setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
		state?.let { current ->
			val reader = Intent(this, NovelReaderActivity::class.java).putExtra("book", current.book.id)
				.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
			builder.setContentIntent(
				PendingIntent.getActivity(this, 0, reader, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
			)
		}
		return builder.build()
	}

	private fun action(icon: Int, title: Int, command: String): Notification.Action =
		Notification.Action.Builder(Icon.createWithResource(this, icon), getString(title), command(command)).build()

	private fun command(action: String): PendingIntent = PendingIntent.getService(
		this, 0, Intent(this, NovelSpeechService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
	)

	private companion object {
		const val CHANNEL = "read_aloud"
		const val NOTIFICATION_ID = 7310
		const val ACTION_TOGGLE = "toggle"
		const val ACTION_NEXT = "next"
		const val ACTION_PREVIOUS = "previous"
		const val ACTION_STOP = "stop"
	}
}
