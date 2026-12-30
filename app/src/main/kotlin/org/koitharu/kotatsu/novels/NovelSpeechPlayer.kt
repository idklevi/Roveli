package org.koitharu.kotatsu.novels

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.widget.Toast
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import java.util.Locale
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reads a book aloud independently of the reader screen, so it carries on with the screen off.
 * All members must be used on the main thread.
 */
@Singleton
class NovelSpeechPlayer @Inject internal constructor(
	@ApplicationContext private val context: Context,
	private val novels: NovelLibraryRepository,
) {

	internal data class State(
		val book: NovelStore.LocalBook,
		val chapter: Int,
		val paragraphs: List<String>,
		val paragraph: Int,
		val isPlaying: Boolean,
		val isPrivate: Boolean,
	)

	private val mutableState = MutableStateFlow<State?>(null)
	internal val state: StateFlow<State?> get() = mutableState

	/** True while a reader screen follows along and saves the position itself. */
	internal var isFollowed = false
		set(value) {
			field = value
			scheduleIdleStop()
		}

	internal var sleepMinutes = 0
		private set
	internal var sleepDeadline = 0L
		private set

	private val store get() = novels.store
	private val handler = Handler(Looper.getMainLooper())
	private val audio = context.getSystemService(AudioManager::class.java)
	private val wakeLock = context.getSystemService(PowerManager::class.java)
		.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "roveli:read-aloud").apply { setReferenceCounted(false) }

	private var engine: TextToSpeech? = null
	private var isEngineReady = false
	private var whenReady: (() -> Unit)? = null
	private var segments: List<String> = emptyList()
	private var segment = 0
	private var utterance = 0L
	private var chapterJob: Job? = null
	private var resumeOnFocus = false
	private var focusRequest: AudioFocusRequest? = null
	private var isNoisyReceiverRegistered = false

	private val onSleep = Runnable {
		sleepMinutes = 0
		pause()
	}
	private val onIdle = Runnable { stop() }
	private var silentChecks = 0

	/** An engine that is closed while it speaks never reports back, so notice when it has gone quiet. */
	private val onCheckEngine = object : Runnable {
		override fun run() {
			if (state.value?.isPlaying != true) return
			val isBusy = chapterJob?.isActive == true || runCatching { engine?.isSpeaking }.getOrNull() == true
			silentChecks = if (isBusy) 0 else silentChecks + 1
			if (silentChecks >= MAX_SILENT_CHECKS) {
				onFailed()
				releaseEngine()
			} else handler.postDelayed(this, ENGINE_CHECK_INTERVAL)
		}
	}

	private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
		when (change) {
			AudioManager.AUDIOFOCUS_LOSS -> pause()
			AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> if (state.value?.isPlaying == true) {
				halt()
				resumeOnFocus = true
			}
			AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnFocus) play()
		}
	}

	private val noisyReceiver = object : BroadcastReceiver() {
		override fun onReceive(context: Context?, intent: Intent?) = pause()
	}

	internal fun start(book: NovelStore.LocalBook, chapter: Int, paragraphs: List<String>, paragraph: Int, isPrivate: Boolean) {
		if (paragraphs.isEmpty()) return
		chapterJob?.cancel()
		mutableState.value = State(book, chapter, paragraphs, paragraph.coerceIn(paragraphs.indices), false, isPrivate)
		play()
	}

	internal fun play() {
		if (state.value == null) return
		withEngine {
			val current = state.value ?: return@withEngine
			if (!requestFocus()) return@withEngine
			resumeOnFocus = false
			handler.removeCallbacks(onIdle)
			mutableState.value = current.copy(isPlaying = true)
			registerNoisyReceiver()
			applyPreferences()
			startService()
			claimMediaButtons()
			speakParagraph()
			silentChecks = 0
			handler.removeCallbacks(onCheckEngine)
			handler.postDelayed(onCheckEngine, ENGINE_CHECK_INTERVAL)
		}
	}

	internal fun pause() {
		resumeOnFocus = false
		whenReady = null
		halt()
		abandonFocus()
	}

	private fun halt() {
		utterance++
		engine?.stop()
		chapterJob?.cancel()
		handler.removeCallbacks(onSleep)
		handler.removeCallbacks(onCheckEngine)
		sleepDeadline = 0L
		if (wakeLock.isHeld) wakeLock.release()
		unregisterNoisyReceiver()
		val current = state.value ?: return
		if (current.isPlaying) {
			mutableState.value = current.copy(isPlaying = false)
			savePosition(withHistory = true)
		}
		scheduleIdleStop()
	}

	internal fun toggle() = if (state.value?.isPlaying == true) pause() else play()

	internal fun stop() {
		pause()
		handler.removeCallbacks(onIdle)
		mutableState.value = null
	}

	internal fun skip(delta: Int) {
		val current = state.value ?: return
		val target = current.paragraph + delta
		when {
			target in current.paragraphs.indices -> {
				mutableState.value = current.copy(paragraph = target)
				if (current.isPlaying) speakParagraph() else savePosition(withHistory = false)
			}
			target > current.paragraphs.lastIndex && current.isPlaying -> finishChapter()
			current.isPlaying -> speakParagraph()
		}
	}

	internal fun setSleepTimer(minutes: Int) {
		sleepMinutes = minutes
		sleepDeadline = 0L
		scheduleSleep()
	}

	private fun scheduleSleep() {
		handler.removeCallbacks(onSleep)
		if (sleepMinutes <= 0 || state.value?.isPlaying != true) return
		val now = SystemClock.elapsedRealtime()
		// Every paragraph reaches this point, so keep counting down to the first deadline.
		if (sleepDeadline == 0L) sleepDeadline = now + sleepMinutes * 60_000L
		handler.postDelayed(onSleep, (sleepDeadline - now).coerceAtLeast(0L))
	}

	private fun scheduleIdleStop() {
		handler.removeCallbacks(onIdle)
		if (state.value?.isPlaying == false && !isFollowed) handler.postDelayed(onIdle, IDLE_TIMEOUT)
	}

	private fun speakParagraph() {
		val current = state.value ?: return
		segments = splitForSpeech(current.paragraphs[current.paragraph], TextToSpeech.getMaxSpeechInputLength().coerceAtMost(3_500))
		segment = 0
		wakeLock.acquire(WAKE_LOCK_TIMEOUT)
		speakSegment()
		scheduleSleep()
		if (!isFollowed) savePosition(withHistory = false)
	}

	private fun speakSegment() {
		val text = segments.getOrNull(segment) ?: return onSegmentDone()
		val id = (++utterance).toString()
		if (engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
			onFailed()
			// The engine may have been updated or removed, and this connection never recovers. Play connects again.
			releaseEngine()
		}
	}

	private fun onSegmentDone() {
		val current = state.value?.takeIf(State::isPlaying) ?: return
		when {
			segment < segments.lastIndex -> {
				segment++
				speakSegment()
			}
			current.paragraph < current.paragraphs.lastIndex -> {
				mutableState.value = current.copy(paragraph = current.paragraph + 1)
				speakParagraph()
			}
			else -> finishChapter()
		}
	}

	private fun finishChapter() {
		val current = state.value ?: return
		if (!store.settings().getBoolean("ttsAutoPageAdvance", false) || current.chapter >= current.book.book.chapters.lastIndex) {
			pause()
			return
		}
		utterance++
		engine?.stop()
		chapterJob?.cancel()
		wakeLock.acquire(WAKE_LOCK_TIMEOUT)
		chapterJob = processLifecycleScope.launch(Dispatchers.Main.immediate) {
			val next = withContext(Dispatchers.IO) {
				// Picture-only chapters have nothing to read, so go on to the next one with text.
				(current.chapter + 1..current.book.book.chapters.lastIndex).firstNotNullOfOrNull { index ->
					paragraphs(current.book, index).takeIf { it.isNotEmpty() }?.let { index to it }
				}
			}
			if (next == null) {
				pause()
				return@launch
			}
			val (index, paragraphs) = next
			val start = if (store.settings().getBoolean("ttsScrollToTop", true)) 0
				else (store.lastPosition(current.book.id, index) * paragraphs.size).toInt().coerceIn(paragraphs.indices)
			mutableState.value = current.copy(chapter = index, paragraphs = paragraphs, paragraph = start)
			savePosition(withHistory = true)
			speakParagraph()
		}
	}

	internal fun paragraphs(book: NovelStore.LocalBook, chapter: Int): List<String> = runCatching {
		ZipFile(store.file(book.id)).use { archive ->
			EpubText.paragraphs(org.jsoup.Jsoup.parse(NovelReaderActivity.chapterHtml(archive, book.book.chapters[chapter].path)).body())
		}
	}.getOrDefault(emptyList())

	private fun savePosition(withHistory: Boolean) {
		val current = state.value ?: return
		if (current.isPrivate || isFollowed) return
		val fraction = current.paragraph.toFloat() / current.paragraphs.size
		store.saveListeningPosition(current.book.id, current.chapter, current.book.book.chapters[current.chapter].path, fraction)
		if (!withHistory) return
		processLifecycleScope.launch {
			runCatching { novels.recordHistory(current.book, current.chapter, fraction) }
				.onFailure { android.util.Log.w("NovelSpeechPlayer", "Could not update history", it) }
		}
	}

	private fun startService() {
		// Without the service speech still works while the app is open, so a refusal is not an error.
		runCatching { ContextCompat.startForegroundService(context, Intent(context, NovelSpeechService::class.java)) }
			.onFailure { android.util.Log.w("NovelSpeechPlayer", "Background reading is unavailable", it) }
	}

	/**
	 * Android sends headset buttons to the app that last played sound. The speech comes from the
	 * engine's own process, so play a moment of silence here to receive them.
	 */
	private fun claimMediaButtons() {
		runCatching {
			val silence = ShortArray(SILENCE_RATE / 5)
			val track = AudioTrack(
				AUDIO_ATTRIBUTES,
				AudioFormat.Builder().setSampleRate(SILENCE_RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
					.setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
				silence.size * 2, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE,
			)
			track.write(silence, 0, silence.size)
			track.play()
			handler.postDelayed({ track.release() }, 400L)
		}
	}

	private fun onFailed() {
		pause()
		Toast.makeText(context, R.string.novel_speech_failed, Toast.LENGTH_SHORT).show()
	}

	internal val voices: List<Voice> get() = runCatching { engine?.voices }.getOrNull().orEmpty().sortedBy { it.name }
	internal val languages: List<Locale> get() = runCatching { engine?.availableLanguages }.getOrNull().orEmpty().sortedBy { it.displayName }

	internal fun withEngine(ready: () -> Unit) {
		if (isEngineReady) return ready()
		whenReady = ready
		if (engine != null) return
		engine = TextToSpeech(context) { result -> handler.post { onEngineReady(result == TextToSpeech.SUCCESS) } }
	}

	private fun releaseEngine() {
		runCatching { engine?.shutdown() }
		engine = null
		isEngineReady = false
	}

	private fun onEngineReady(success: Boolean) {
		val ready = whenReady
		whenReady = null
		if (!success) {
			releaseEngine()
			mutableState.value = null
			Toast.makeText(context, R.string.novel_tts_unavailable, Toast.LENGTH_SHORT).show()
			return
		}
		isEngineReady = true
		engine?.setAudioAttributes(AUDIO_ATTRIBUTES)
		engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
			override fun onStart(utteranceId: String?) = Unit

			@Deprecated("Deprecated in Java")
			override fun onError(utteranceId: String?) = whenCurrent(utteranceId, ::onFailed)
			override fun onError(utteranceId: String?, errorCode: Int) = whenCurrent(utteranceId, ::onFailed)
			override fun onDone(utteranceId: String?) = whenCurrent(utteranceId, ::onSegmentDone)

			// Callbacks of speech that was interrupted may arrive late.
			private fun whenCurrent(id: String?, action: () -> Unit) {
				handler.post { if (id == utterance.toString() && state.value?.isPlaying == true) action() }
			}
		})
		applyPreferences()
		ready?.invoke()
	}

	internal fun applyPreferences() {
		val engine = engine?.takeIf { isEngineReady } ?: return
		val settings = store.settings()
		engine.setSpeechRate(settings.getInt("speechRate", 100).coerceIn(50, 300) / 100f)
		engine.setPitch(settings.getInt("speechPitch", 100).coerceIn(50, 200) / 100f)
		val language = settings.getString("ttsLanguage", null)
		if (!language.isNullOrBlank()) {
			val result = engine.setLanguage(Locale.forLanguageTag(language))
			if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
				Toast.makeText(context, R.string.novel_speech_language_unavailable, Toast.LENGTH_SHORT).show()
			}
		}
		val voice = settings.getString("ttsVoice", null)
		if (!voice.isNullOrBlank()) voices.firstOrNull { it.name == voice }?.let(engine::setVoice)
	}

	private fun requestFocus(): Boolean {
		val result = if (Build.VERSION.SDK_INT >= 26) {
			val request = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
				.setOnAudioFocusChangeListener(focusListener, handler)
				.setAudioAttributes(AUDIO_ATTRIBUTES)
				.setWillPauseWhenDucked(true)
				.build().also { focusRequest = it }
			audio.requestAudioFocus(request)
		} else {
			@Suppress("DEPRECATION")
			audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
		}
		return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
	}

	private fun abandonFocus() {
		if (Build.VERSION.SDK_INT >= 26) {
			focusRequest?.let(audio::abandonAudioFocusRequest)
			focusRequest = null
		} else {
			@Suppress("DEPRECATION")
			audio.abandonAudioFocus(focusListener)
		}
	}

	private fun registerNoisyReceiver() {
		if (isNoisyReceiverRegistered) return
		isNoisyReceiverRegistered = true
		ContextCompat.registerReceiver(
			context, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED,
		)
	}

	private fun unregisterNoisyReceiver() {
		if (!isNoisyReceiverRegistered) return
		isNoisyReceiverRegistered = false
		context.unregisterReceiver(noisyReceiver)
	}

	internal companion object {
		const val SILENCE_RATE = 8_000
		const val ENGINE_CHECK_INTERVAL = 3_000L
		const val MAX_SILENT_CHECKS = 5
		const val IDLE_TIMEOUT = 15 * 60_000L
		const val WAKE_LOCK_TIMEOUT = 10 * 60_000L

		val AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
			.setUsage(AudioAttributes.USAGE_MEDIA)
			.setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
			.build()
	}
}

/** Splits text that is too long for the speech engine, at a sentence end or a space where possible. */
internal fun splitForSpeech(text: String, limit: Int): List<String> {
	val result = ArrayList<String>()
	var rest = text.trim()
	while (rest.length > limit) {
		val window = rest.substring(0, limit)
		val sentence = window.indexOfLast { it in ".!?。！？" } + 1
		val space = window.lastIndexOf(' ')
		val cut = when {
			sentence > limit / 2 -> sentence
			space > 0 -> space
			// Never separate the two halves of one character.
			window.last().isHighSurrogate() -> limit - 1
			else -> limit
		}
		result += rest.substring(0, cut).trim()
		rest = rest.substring(cut).trim()
	}
	if (rest.isNotEmpty()) result += rest
	return result
}
