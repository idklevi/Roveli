package org.koitharu.kotatsu.novels

import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import android.view.inputmethod.InputMethodManager
import android.text.Editable
import android.text.TextWatcher
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import android.os.Bundle
import android.view.View
import android.os.SystemClock
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.core.network.webview.SafeWebViewClient
import android.widget.Toast
import androidx.core.text.HtmlCompat
import androidx.core.text.inSpans
import androidx.core.content.IntentCompat
import androidx.activity.result.contract.ActivityResultContracts
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.nav.ReaderIntent
import org.koitharu.kotatsu.reader.ui.ReaderState
import org.koitharu.kotatsu.core.util.ext.processLifecycleScope
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.EntryPointAccessors
import org.koitharu.kotatsu.core.ui.BaseActivityEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityNovelReaderBinding
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.util.zip.ZipFile

@AndroidEntryPoint
class NovelReaderActivity : BaseActivity<ActivityNovelReaderBinding>() {

	@Inject
	lateinit var novels: NovelLibraryRepository

	private val store get() = novels.store
	private var bookmarkedChapters: Set<Long> = emptySet()
	private val isIncognito get() = appSettings.isIncognitoModeEnabled || intent.getBooleanExtra(ReaderIntent.EXTRA_INCOGNITO, false)

	private val exporter = registerForActivityResult(ActivityResultContracts.CreateDocument("application/epub+zip")) { uri ->
		if (uri == null || !::item.isInitialized) return@registerForActivityResult
		lifecycleScope.launch {
			try {
				withContext(Dispatchers.IO) { store.export(item.id, uri) }
			} catch (e: kotlinx.coroutines.CancellationException) {
				throw e
			} catch (_: Exception) {
				toast(R.string.novel_export_failed)
			}
		}
	}
	private lateinit var item: NovelStore.LocalBook
	private var chapter = 0
	private var documentReady = false
	private var searchMode = false
	private var searchCount = 0
	private var searchScript = ""
	private var lineGuideScript = ""
	private var marksScript = ""
	private val searchHandler = Handler(Looper.getMainLooper())
	private val runChapterSearch = Runnable { runChapterSearch(viewBinding.searchQuery.text.toString()) }
	private var restorePosition = 0f
	private var progressModel: NovelProgress? = null
	private var controlsVisible = false
	private var footerEnabled = true
	private var chromeInk = android.graphics.Color.WHITE
	private var lightChrome = false
	private var defaultStatusBarColor = android.graphics.Color.BLACK
	private var defaultNavigationBarColor = android.graphics.Color.BLACK
	private var lastSaved: Pair<Int, Int>? = null
	private var lastSavedScroll: Triple<Int, Int, Int>? = null
	private var positionSaveGeneration = 0
	private val saveAfterScroll = Runnable { persist() }
	private val footerTick = object : Runnable {
		override fun run() {
			updateFooter()
			viewBinding.readingFooter.postDelayed(this, 15_000)
		}
	}
	private var documentGeneration = 0
	private var activeSince = 0L
	private var activeStartedAt = 0L
	private var activeChapter = -1
	private var activePosition = 0f
	private val readingStatsTick = object : Runnable {
		override fun run() {
			flushReadingTime()
			if (activeSince > 0L) viewBinding.text.postDelayed(this, 60_000L)
		}
	}
	private var currentCss = ""
	private val readerStylePreview = mutableMapOf<String, Int>()
	private var queuedStylePosition = 0f
	private val readerStyleFrame = Runnable { if (::item.isInitialized) applyReaderCssLive(queuedStylePosition, readerStylePreview.toMap()) }
	private val appSettings by lazy {
		EntryPointAccessors.fromApplication(applicationContext, BaseActivityEntryPoint::class.java).settings
	}
	@Inject
	lateinit var speech: NovelSpeechPlayer
	/** Speech of this book, if it is being read aloud. */
	private val speechState get() = if (::item.isInitialized) speech.state.value?.takeIf { it.book.id == item.id } else null
	/** The paragraphs last handed to the page. The same list instance means the page already has them. */
	private var pageParagraphs: List<String>? = null
	private var marksReady = false
	/** The chapter could not be read, so its place and progress must not be saved. */
	private var chapterFailed = false
	private var pendingHighlight: EpubHighlight? = null
	private var pendingAnchor: String? = null
	private var pendingSearch: String? = null
	private var bookSearchJob: kotlinx.coroutines.Job? = null
	/** Where a followed link was tapped, and where it led. Back returns while the reader is still near it. */
	private var linkOrigin: LinkOrigin? = null

	private class LinkOrigin(val chapter: Int, val position: Float, val targetChapter: Int, var landing: Int? = null)
	private val autoScrollHandler = Handler(Looper.getMainLooper())
	private val autoScrollTick = object : Runnable {
		override fun run() {
			if (!viewBinding.text.isShown || !::item.isInitialized || !documentReady || !store.settings().getBoolean("autoScroll", false)) return
			val distance = store.settings().getInt("autoScrollSpeed", 4).coerceIn(1, 20)
			if (viewBinding.text.pagedReading) viewBinding.text.scrollBy(distance, 0) else viewBinding.text.scrollBy(0, distance)
			updateProgress()
			autoScrollHandler.postDelayed(this, 50L)
		}
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		defaultStatusBarColor = window.statusBarColor
		defaultNavigationBarColor = window.navigationBarColor
		if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
			window.attributes = window.attributes.apply {
				layoutInDisplayCutoutMode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
					WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
				} else {
					WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
				}
			}
		}
		setContentView(ActivityNovelReaderBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(true, false)
		marksScript = assets.open("reader-marks.js").bufferedReader().use { it.readText() }
		searchScript = assets.open("reader-search.js").bufferedReader().use { it.readText() }
		lineGuideScript = assets.open("line-guide.js").bufferedReader().use { it.readText() }

		viewBinding.text.settings.apply {
			allowFileAccess = false
			allowContentAccess = false
			// Reader scripts are needed for native live typography/position restoration.
			// The per-document CSP blocks EPUB scripts and all unlisted external content.
			javaScriptEnabled = true
			useWideViewPort = true
			loadWithOverviewMode = true
		}
		viewBinding.text.isVerticalScrollBarEnabled = false
		viewBinding.text.isHorizontalScrollBarEnabled = false
		viewBinding.text.onCenterTap = { showControls(!controlsVisible) }
		viewBinding.text.onLineGuideTap = { result ->
			when (result) {
				"moved" -> saveLineGuideAnchor()
				"scrolling" -> viewBinding.text.afterLineGuideNavigation(::saveLineGuideAnchor)
				"focused" -> showControls(!controlsVisible)
				"edge" -> Unit
				else -> showControls(!controlsVisible)
			}
		}
		viewBinding.text.selectionActions = listOf(
			R.id.novel_action_highlight to R.string.novel_highlight,
			R.id.novel_action_note to R.string.novel_add_note,
			R.id.novel_action_read to R.string.novel_read_from_here,
		)
		viewBinding.text.onSelectionAction = ::onSelectionAction
		viewBinding.text.onHighlightTap = { id ->
			store.highlights(item.id).firstOrNull { it.id == id }?.let { showHighlightEditor(it, isNew = false) }
		}
		viewBinding.speechPrevious.setOnClickListener { speech.skip(-1) }
		viewBinding.speechToggle.setOnClickListener { speech.toggle() }
		viewBinding.speechNext.setOnClickListener { speech.skip(1) }
		viewBinding.speechTimer.setOnClickListener { showTimer() }
		viewBinding.speechStop.setOnClickListener { speech.stop() }
		viewBinding.text.onLineGuideGestureEnd = { saveLineGuideAnchor() }
		viewBinding.text.onEdgeTap = { direction ->
			if (documentReady && !controlsVisible) {
				when (store.settings().getInt("edgeTap", 0)) {
					1 -> if (viewBinding.text.pagedReading) turnPage(direction)
					else viewBinding.text.scrollBy(0, direction * (viewBinding.text.height * .85f).roundToInt())
					2 -> move(direction)
				}
			}
		}
		viewBinding.searchIcon.imageTintList = android.content.res.ColorStateList.valueOf(chromeInk)
		viewBinding.searchPrevious.imageTintList = android.content.res.ColorStateList.valueOf(chromeInk)
		viewBinding.searchNext.imageTintList = android.content.res.ColorStateList.valueOf(chromeInk)
		viewBinding.searchClear.imageTintList = android.content.res.ColorStateList.valueOf(chromeInk)
		viewBinding.searchIcon.setOnClickListener { viewBinding.searchQuery.requestFocus(); showSearchKeyboard() }
		viewBinding.searchPrevious.setOnClickListener { navigateSearch(-1) }
		viewBinding.searchNext.setOnClickListener { navigateSearch(1) }
		viewBinding.searchClear.setOnClickListener {
			viewBinding.searchQuery.text.clear()
			viewBinding.searchQuery.requestFocus()
			showSearchKeyboard()
		}
		viewBinding.searchQuery.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
				searchHandler.removeCallbacks(runChapterSearch)
				viewBinding.searchClear.isVisible = !s.isNullOrEmpty()
				viewBinding.searchCounter.text = "0/0"
				searchCount = 0
				updateSearchNavigation()
				searchHandler.postDelayed(runChapterSearch, 180L)
			}
			override fun afterTextChanged(s: Editable?) = Unit
		})
		viewBinding.searchQuery.setOnEditorActionListener { _, _, _ ->
			searchHandler.removeCallbacks(runChapterSearch)
			runChapterSearch.run()
			true
		}
		viewBinding.text.setOnScrollChangeListener { _, _, _, _, _ ->
			updateProgress()
			if (documentReady) {
				viewBinding.text.removeCallbacks(saveAfterScroll)
				viewBinding.text.postDelayed(saveAfterScroll, 750)
			}
		}
		viewBinding.text.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateProgress() }
		viewBinding.text.onHorizontalSwipe = { direction ->
			when {
				store.settings().getBoolean("swipeGestures", false) -> { move(direction); true }
				else -> false
			}
		}
		viewBinding.text.onPageGesture = { direction, fromScrollX -> turnPage(direction, fromScrollX) }
		viewBinding.text.onManualTouch = {
			if (::item.isInitialized && store.settings().getBoolean("autoScroll", false)) {
				store.settings().edit().putBoolean("autoScroll", false).apply()
				autoScrollHandler.removeCallbacks(autoScrollTick)
			}
		}
		viewBinding.chapterScroll.onSeek = { position ->
			if (documentReady) viewBinding.text.scrollToFraction(position)
		}
		viewBinding.chapterTop.setOnClickListener { if (documentReady) viewBinding.text.scrollTo(0, 0) }
		viewBinding.readerSettings.setOnClickListener { showSettings() }
		viewBinding.chapterRows.layoutManager = LinearLayoutManager(this)
		viewBinding.chapterClose.setOnClickListener { closeChapters() }
		viewBinding.chapterScrim.setOnClickListener { closeChapters() }
		viewBinding.chapterFirst.setOnClickListener { viewBinding.chapterRows.scrollToPosition(0) }
		viewBinding.chapterLast.setOnClickListener {
			if (::item.isInitialized) viewBinding.chapterRows.scrollToPosition(item.book.chapters.lastIndex)
		}
		onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
			override fun handleOnBackPressed() {
				when {
					viewBinding.chapterDrawer.isVisible -> closeChapters()
					searchMode -> closeChapterSearch()
					controlsVisible -> showControls(false)
					returnFromLink() -> Unit
					else -> finish()
				}
			}
		})
		applyReaderAppearance()
		showControls(false)
		viewBinding.previousChapter.setOnClickListener { move(-1) }
		viewBinding.nextChapter.setOnClickListener { move(1) }
		viewBinding.chapterList.setOnClickListener { showChapters() }
		val id = intent.getStringExtra("book")
		if (id == null) {
			finish()
			return
		}
		lifecycleScope.launch {
			val result = withContext(Dispatchers.IO) { runCatching { store.open(id) } }
			result.onSuccess {
				item = it
				activeSince = 0L
				activeStartedAt = 0L
				if (speech.state.value?.book?.id != id) speech.stop()
				title = item.book.title
				viewBinding.toolbar.title = item.book.title
				val state = IntentCompat.getParcelableExtra(intent, ReaderIntent.EXTRA_STATE, ReaderState::class.java)
				val history = if (savedInstanceState == null && state == null) novels.history(item) else null
				val localResumeChapter = if (state == null) store.resumeChapter(id) else null
				val requestedId = state?.chapterId ?: history?.chapterId
				val requestedIndex = requestedId?.let { chapterId ->
					item.book.chapters.indexOfFirst { entry -> NovelLibraryRepository.chapterId(id, entry.path) == chapterId }
						.takeIf { index -> index >= 0 }
				}
				val initialChapter = (speechState?.chapter ?: savedInstanceState?.getInt("chapter") ?: localResumeChapter ?: requestedIndex ?: store.chapter(id))
					.coerceIn(item.book.chapters.indices)
				val scroll = when {
					state != null -> state.scroll.takeIf { it >= 0 }
					localResumeChapter != null -> null
					savedInstanceState != null || requestedIndex == null -> null
					else -> history?.scroll
				}
				val savedPosition = savedInstanceState?.takeIf { it.containsKey("position") }?.getFloat("position")
				val locator = if (state == null && !(isIncognito && savedPosition != null)) {
					store.readingLocator(id, initialChapter, item.book.chapters[initialChapter].path)
				} else null
				load(initialChapter, savedPosition ?: scroll?.div(10_000f), locator, isIncognito && savedPosition != null)
				lifecycleScope.launch {
					// A long book takes a while to measure the first time. Its text does not have to wait for that.
					progressModel = runCatchingCancellable { novels.progressModel(item) }.getOrNull()
					updateProgress()
				}
				lifecycleScope.launch {
					repeatOnLifecycle(Lifecycle.State.STARTED) { speech.state.collect(::onSpeechChanged) }
				}
				lifecycleScope.launch {
					novels.observeBookmarks(item).collect { records ->
						bookmarkedChapters = records.mapTo(mutableSetOf()) { bookmark -> bookmark.chapterId }
						invalidateOptionsMenu()
					}
				}
			}.onFailure {
				toast(R.string.novel_load_failed)
				finish()
			}
		}
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val cutout = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout())
		val navigation = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
		val status = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())
		val bars = insets.getInsets(WindowInsetsCompat.Type.ime())
		val immersive = !controlsVisible && store.settings().getBoolean("fullScreenMode", true)
		// Keep both the themed window and EPUB viewport edge-to-edge. Only controls follow display insets.
		v.setPadding(0, 0, 0, 0)
		val safeTop = if (immersive) 0 else maxOf(status.top, cutout.top)
		val contentTop = cutout.top + (8 * resources.displayMetrics.density).roundToInt()
		(viewBinding.text.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { params ->
			if (params.topMargin != 0 || params.bottomMargin != 0 || params.marginStart != 0 || params.marginEnd != 0) {
				params.topMargin = 0
				params.bottomMargin = 0
				params.marginStart = 0
				params.marginEnd = 0
				viewBinding.text.layoutParams = params
			}
		}
		if (viewBinding.text.setChapterStartInset((contentTop / resources.displayMetrics.density).roundToInt()) && documentReady) {
			val position = viewBinding.text.readingFraction()
			viewBinding.text.updateChapterStartInset { viewBinding.text.scrollToFraction(position) }
		}
		viewBinding.controls.setPadding(cutout.left, 0, cutout.right, 0)
		(viewBinding.toolbar.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { params ->
			if (params.topMargin != safeTop) {
				params.topMargin = safeTop
				viewBinding.toolbar.layoutParams = params
			}
		}
		(viewBinding.chapterSearch.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { params ->
			val searchTop = safeTop + resources.getDimensionPixelSize(R.dimen.novel_reader_toolbar_height)
			if (params.topMargin != searchTop) {
				params.topMargin = searchTop
				viewBinding.chapterSearch.layoutParams = params
			}
		}
		viewBinding.chapterDrawer.setPadding(cutout.left, safeTop, cutout.right, 0)
		(viewBinding.chapterScroll.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { params ->
			val safeEnd = maxOf(cutout.right, 0) + (8 * resources.displayMetrics.density).toInt()
			if (params.marginEnd != safeEnd) {
				params.marginEnd = safeEnd
				viewBinding.chapterScroll.layoutParams = params
			}
		}
		val safeBottom = maxOf(cutout.bottom, navigation.bottom, bars.bottom)
		for (overlay in listOf(viewBinding.readingFooter, viewBinding.readerActions, viewBinding.chapterDrawer)) {
			val params = overlay.layoutParams as android.widget.FrameLayout.LayoutParams
			if (params.bottomMargin != safeBottom) {
				params.bottomMargin = safeBottom
				overlay.layoutParams = params
			}
		}
		viewBinding.readerActions.setPadding(cutout.left, 0, cutout.right, 0)
		(viewBinding.speechBar.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { params ->
			val aboveActions = safeBottom + (56 * resources.displayMetrics.density).roundToInt()
			if (params.bottomMargin != aboveActions) {
				params.bottomMargin = aboveActions
				viewBinding.speechBar.layoutParams = params
			}
		}
		val cornerRadius = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
			val windowInsets = v.rootWindowInsets
			maxOf(
				windowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0,
				windowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0,
			)
		} else 0
		val footerSide = maxOf(cutout.left, cutout.right, cornerRadius) + (16 * resources.displayMetrics.density).toInt()
		viewBinding.readingFooter.setPadding(footerSide, 0, footerSide, 0)
		return insets
	}

	override fun onStart() {
		super.onStart()
		speech.isFollowed = true
	}

	override fun onStop() {
		speech.isFollowed = false
		super.onStop()
	}

	override fun onResume() {
		super.onResume()
		showControls(controlsVisible)
		footerTick.run()
		applyKeepScreenOn()
		if (::item.isInitialized && store.settings().getBoolean("autoScroll", false)) startAutoScroll()
		if (::item.isInitialized && documentReady) beginReadingSession()
	}

	override fun onPause() {
		viewBinding.readingFooter.removeCallbacks(footerTick)
		viewBinding.text.removeCallbacks(readingStatsTick)
		autoScrollHandler.removeCallbacks(autoScrollTick)
		persist()
		flushReadingTime()
		activeSince = 0
		activeStartedAt = 0L
		activeChapter = -1
		super.onPause()
	}

	override fun onUserInteraction() {
		super.onUserInteraction()
		if (::item.isInitialized && activeSince > 0 && SystemClock.elapsedRealtime() - activeSince >= 15_000L) {
			flushReadingTime()
		}
	}

	private fun flushReadingTime() {
		if (!::item.isInitialized || activeSince == 0L || !documentReady) return
		val nowElapsed = SystemClock.elapsedRealtime()
		val nowWall = System.currentTimeMillis()
		val elapsed = nowElapsed - activeSince
		val startedAt = activeStartedAt
		val fromChapter = activeChapter
		val fromPosition = activePosition
		val chapterIndex = chapter
		val fraction = position()
		activeSince = nowElapsed
		activeStartedAt = nowWall
		activeChapter = chapterIndex
		activePosition = fraction
		if (isIncognito || elapsed !in 1..300_000 && speechState?.isPlaying != true) return
		val book = item
		store.recordActiveTime(book.id, chapterIndex, elapsed)
		if (!appSettings.isStatsEnabled) return
		processLifecycleScope.launch {
			try {
				novels.recordReadingSession(
					book, chapterIndex, fraction, startedAt, elapsed,
					fromChapter, fromPosition,
					measurePace = !searchMode && !store.settings().getBoolean("autoScroll", false) && speechState?.isPlaying != true,
				)
			} catch (e: kotlinx.coroutines.CancellationException) {
				throw e
			} catch (e: Exception) {
				android.util.Log.w("NovelReader", "Could not update Kotatsu reading statistics", e)
			}
		}
	}

	private fun beginReadingSession() {
		if (chapterFailed) return
		if (!::item.isInitialized || !documentReady || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
		if (activeSince == 0L) {
			activeSince = SystemClock.elapsedRealtime()
			activeStartedAt = System.currentTimeMillis()
			activeChapter = chapter
			activePosition = position()
		}
		viewBinding.text.removeCallbacks(readingStatsTick)
		viewBinding.text.postDelayed(readingStatsTick, 60_000L)
	}

	private fun pauseReadingSession() {
		viewBinding.text.removeCallbacks(readingStatsTick)
		flushReadingTime()
		activeSince = 0L
		activeStartedAt = 0L
		activeChapter = -1
	}

	override fun onSaveInstanceState(outState: Bundle) {
		persist()
		if (::item.isInitialized) {
			outState.putInt("chapter", chapter)
			outState.putFloat("position", if (documentReady) position() else restorePosition)
		}
		super.onSaveInstanceState(outState)
	}

	override fun onDestroy() {
		autoScrollHandler.removeCallbacks(autoScrollTick)
		window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
		// Closing the book ends the reading; leaving the app or turning the screen off does not.
		if (isFinishing && speechState != null) speech.stop()
		viewBinding.text.destroy()
		super.onDestroy()
	}

	override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
		if (!isReaderVolumeKey(keyCode)) return super.onKeyDown(keyCode, event)
		val settings = store.settings()
		val direction = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) -1 else 1
		val isFirstPress = event == null || event.repeatCount == 0
		when {
			!settings.getBoolean("useVolumeButtons", false) -> if (isFirstPress) move(direction)
			viewBinding.text.pagedReading -> if (isFirstPress) {
				turnPage(if (settings.getBoolean("pageReaderInvertVolumeButtons", false)) -direction else direction)
			}
			else -> viewBinding.text.scrollBy(0, (viewBinding.text.height * .7f).roundToInt().coerceAtLeast(80) * direction)
		}
		return true
	}

	/** The key's release must be handled too, or Android also changes the media volume. */
	override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean =
		isReaderVolumeKey(keyCode) || super.onKeyUp(keyCode, event)

	private fun isReaderVolumeKey(keyCode: Int): Boolean =
		(keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) && ::item.isInitialized &&
			(store.settings().getBoolean("useVolumeButtons", false) || store.settings().getBoolean("volumeChapters", false))

	/** Turns one whole page, moving to the neighbouring chapter from the first or last page. */
	private fun turnPage(direction: Int, fromScrollX: Int = viewBinding.text.scrollX) {
		if (!documentReady) return
		if (!viewBinding.text.scrollToPage(direction, fromScrollX, !store.settings().getBoolean("pageReaderDisableAnimation", false))) move(direction)
	}

	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		menu.add(0, SEARCH, 0, R.string.novel_search_book).apply {
			setIcon(R.drawable.ic_search)
			setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
		}
		menu.add(0, BOOKMARK, 1, R.string.novel_bookmark).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)

		menu.add(0, SEARCH_BOOK, 2, R.string.novel_search_whole_book)
		menu.add(0, HIGHLIGHTS, 2, R.string.novel_highlights)
		menu.add(0, SPEAK, 2, R.string.novel_tts)
		menu.add(0, STOP, 3, R.string.novel_stop_tts)
		menu.add(0, TIMER, 4, R.string.novel_sleep_timer)
		menu.add(0, EXPORT, 5, R.string.novel_export_epub)
		menu.add(0, ACTIVITY, 6, R.string.novel_reading_activity)
		menu.add(0, LINE_GUIDE, 7, "Line Guide")
		return true
	}

	override fun onPrepareOptionsMenu(menu: Menu): Boolean {
		val loaded = ::item.isInitialized
		menu.findItem(BOOKMARK)?.apply {
			isEnabled = loaded && documentReady
			setIcon(if (loaded && isBookmarked(chapter)) R.drawable.ic_bookmark_added else R.drawable.ic_bookmark)
			setTitle(if (loaded && isBookmarked(chapter)) R.string.novel_remove_bookmark else R.string.novel_bookmark)
		}
		menu.findItem(SEARCH)?.isEnabled = loaded && documentReady
		menu.findItem(SEARCH_BOOK)?.isEnabled = loaded && documentReady
		menu.findItem(LINE_GUIDE)?.apply {
			isEnabled = loaded && documentReady
			setTitle(if (store.settings().getBoolean("lineGuideEnabled", false)) "Turn Line Guide off" else "Turn Line Guide on")
		}
		menu.findItem(SEARCH)?.apply {
			setIcon(if (searchMode) androidx.appcompat.R.drawable.abc_ic_clear_material else R.drawable.ic_search)
			setTitle(if (searchMode) android.R.string.cancel else R.string.novel_search_chapter)
		}
		menu.findItem(SPEAK)?.isEnabled = loaded && store.settings().getBoolean("TTSEnable", true)
		menu.findItem(STOP)?.isEnabled = speechState != null
		menu.findItem(HIGHLIGHTS)?.isEnabled = loaded
		menu.findItem(EXPORT)?.isEnabled = loaded
		menu.findItem(SEARCH)?.icon?.mutate()?.setTint(chromeInk)
		menu.findItem(BOOKMARK)?.icon?.mutate()?.setTint(chromeInk)
		return super.onPrepareOptionsMenu(menu)
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean {
		return when (item.itemId) {
			SEARCH -> { if (searchMode) closeChapterSearch() else openChapterSearch(); true }
			SEARCH_BOOK -> { showBookSearch(); true }
			LINE_GUIDE -> {
				val enabled = !store.settings().getBoolean("lineGuideEnabled", false)
				store.settings().edit().putBoolean("lineGuideEnabled", enabled).apply()
				viewBinding.text.lineGuideEnabled = enabled
				applyLineGuide()
				invalidateOptionsMenu()
				true
			}
			android.R.id.home -> { finish(); true }
			BOOKMARK -> {
				val index = chapter
				val fraction = viewBinding.text.readingFraction()
				val enabled = !isBookmarked(index)
				lifecycleScope.launch {
					try {
						novels.setBookmark(this@NovelReaderActivity.item, index, fraction, enabled)
					} catch (e: kotlinx.coroutines.CancellationException) {
						throw e
					} catch (_: Exception) {
						toast(R.string.error_occurred)
					}
				}
				true
			}
			SPEAK -> { speak(); true }
			STOP -> { speech.stop(); true }
			HIGHLIGHTS -> { showHighlights(); true }
			TIMER -> { showTimer(); true }
			ACTIVITY -> {
				val activity = store.activity().take(30).joinToString("\n") { (day, elapsed) ->
					getString(R.string.novel_reading_activity_day, day, elapsed / 60_000, (elapsed / 1_000) % 60)
				}
				MaterialAlertDialogBuilder(this).setTitle(R.string.novel_reading_activity)
					.setMessage(activity.ifEmpty { getString(R.string.novel_no_activity) })
					.setPositiveButton(android.R.string.ok, null).show()
				true
			}
			EXPORT -> {
				exporter.launch(this.item.book.title.ifBlank { "Novel" } + ".epub")
				true
			}
			else -> super.onOptionsItemSelected(item)
		}
	}

	private fun persist() {
		viewBinding.text.removeCallbacks(saveAfterScroll)
		if (::item.isInitialized && documentReady && !chapterFailed && !isIncognito) {
			saveLineGuideAnchor()
			val book = item
			val index = chapter
			val fraction = position()
			val path = book.book.chapters[index].path
			val scroll = Triple(index, viewBinding.text.scrollX, viewBinding.text.scrollY)
			val positionChanged = lastSavedScroll != scroll
			lastSavedScroll = scroll
			val positionRevision = if (positionChanged) {
				store.saveReadingPosition(book.id, index, path, fraction, scroll.second, scroll.third,
					viewBinding.text.width, viewBinding.text.height, currentCss.hashCode().toString())
			} else store.readingPositionRevision(book.id, index)
			val saveGeneration = ++positionSaveGeneration
			if (positionChanged || store.readingLocator(book.id, index, path) == null) {
				viewBinding.text.captureReadingLocator(path) { locator ->
					if (locator != null && saveGeneration == positionSaveGeneration && documentReady && chapter == index &&
						!isDestroyed && !isFinishing) store.saveReadingLocator(book.id, index, path, locator, positionRevision)
				}
			}
			val key = index to NovelProgress.encodePosition(fraction)
			if (lastSaved == key) return
			lastSaved = key
			val recordedAt = System.currentTimeMillis()
			processLifecycleScope.launch {
				try {
					novels.recordHistory(book, index, fraction, recordedAt)
				} catch (e: kotlinx.coroutines.CancellationException) {
					throw e
				} catch (e: Exception) {
					android.util.Log.w("NovelReader", "Could not update Kotatsu history", e)
				}
			}
		}
	}

	private fun move(direction: Int) {
		if (::item.isInitialized && chapter + direction in item.book.chapters.indices) load(chapter + direction)
	}

	private fun load(index: Int, positionOverride: Float? = null, locatorOverride: String? = null,
		restoreSavedInstancePosition: Boolean = false) {
		if (searchMode) closeChapterSearch()
		persist()
		flushReadingTime()
		activeSince = 0L
		activeStartedAt = 0L
		// Moving to another chapter by hand ends the reading; following it into the next one does not.
		if (speechState?.let { it.chapter != index } == true) speech.stop()
		marksReady = false
		pageParagraphs = null
		pendingHighlight = null
		pendingAnchor = null
		pendingSearch = null
		chapter = index.coerceIn(item.book.chapters.indices)
		documentReady = false
		chapterFailed = false
		viewBinding.text.alpha = 0f
		positionSaveGeneration++
		viewBinding.chapterScroll.isEnabled = false
		clearSearch()
		val generation = ++documentGeneration
		val content = item.book.chapters[chapter]
		val position = positionOverride?.coerceIn(0f, 1f) ?: store.resumePosition(item.id, chapter)
		val savedLocator = locatorOverride ?: if (positionOverride == null) {
			store.readingLocator(item.id, chapter, content.path)
		} else null
		restorePosition = position
		viewBinding.text.pagedReading = store.settings().getBoolean("pageReader", false)
		val url = Uri.Builder().scheme("https").authority(ORIGIN).path("/" + content.path).build().toString()
		val css = NovelTextSettings.css(store.settings(), darkTheme)
		currentCss = css
		viewBinding.toolbar.subtitle = content.title
		viewBinding.previousChapter.isEnabled = chapter > 0
		viewBinding.nextChapter.isEnabled = chapter < item.book.chapters.lastIndex
		val archive = store.file(item.id)
		viewBinding.text.webViewClient = object : SafeWebViewClient() {
			@androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.O)
			override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
				onRendererGone()
				return super.onRenderProcessGone(view, detail)
			}

			override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
				if (!request.isForMainFrame) return true
				if (request.url.host != ORIGIN || request.url.scheme != "https") {
					if (request.hasGesture()) confirmExternalLink(request.url)
					return true
				}
				val path = request.url.path?.removePrefix("/") ?: return true
				val target = item.book.chapters.indexOfFirst { it.path == path }
				if (target >= 0) followLink(target, request.url.fragment?.takeIf(String::isNotEmpty))
				return true
			}

			override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
				val resource = request.url
				if (resource.host != ORIGIN || resource.scheme != "https") return blocked()
				val path = resource.path?.removePrefix("/") ?: return blocked()
				return runCatching {
					if (request.isForMainFrame && path == content.path) {
						val body = NovelTextSettings.prepareHtml(chapterHtml(archive, path), store.settings())
						val chapterHtml = NovelTextSettings.addChapterStartSpacer(body, viewBinding.text.chapterStartInset)
						val (background, foreground) = NovelTextSettings.colors(store.settings(), darkTheme)
						val style = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><style id=\"roveli-live-settings\">$css</style>" +
							"<style id=\"roveli-chapter-end-settings\">${chapterEndStyles(background, foreground)}</style>"
						val closeHead = Regex("</head\\s*>", RegexOption.IGNORE_CASE).find(chapterHtml)
						val styled = if (closeHead != null) chapterHtml.substring(0, closeHead.range.first) + style +
							chapterHtml.substring(closeHead.range.first) else style + chapterHtml
						val endSection = chapterEndSection(chapter)
						val closeBody = Regex("</body\\s*>", RegexOption.IGNORE_CASE).find(styled)
						val html = if (closeBody != null) styled.substring(0, closeBody.range.first) + endSection +
							styled.substring(closeBody.range.first) else styled + endSection
						WebResourceResponse("text/html", "UTF-8", 200, "OK", mapOf(
							"Content-Security-Policy" to "default-src 'none'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; font-src 'self' data:; media-src 'self'",
						), ByteArrayInputStream(html.toByteArray()))
					} else if (!request.isForMainFrame) {
						if (path.startsWith("__assets/fonts/")) fontStream(path.removePrefix("__assets/fonts/"))
						else resourceStream(archive, path)
					} else blocked()
				}.getOrElse { error ->
					if (!request.isForMainFrame) return@getOrElse blocked()
					android.util.Log.w("NovelReader", "Could not show a chapter", error)
					runOnUiThread { if (documentGeneration == generation) chapterFailed = true }
					val (background, foreground) = NovelTextSettings.colors(store.settings(), darkTheme)
					val message = android.text.TextUtils.htmlEncode(getString(R.string.novel_load_failed))
					WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(
						"<meta name='viewport' content='width=device-width, initial-scale=1'><body style='background:$background;color:$foreground;font:18px sans-serif;padding:96px 24px'>$message</body>".toByteArray(),
					))
				}
			}

			override fun onPageFinished(view: WebView, finished: String) {
				if (finished != url || documentGeneration != generation) return
				view.postDelayed({
					if (documentGeneration != generation || isDestroyed) return@postDelayed
					viewBinding.text.updateChapterStartInset {
						if (documentGeneration != generation || isDestroyed) return@updateChapterStartInset
						viewBinding.text.scrollToFraction(position)
						applyReaderCssLive(position, emptyMap()) {
							if (documentGeneration != generation || isDestroyed) return@applyReaderCssLive
							val exactOffset = if (positionOverride == null || !isIncognito) store.exactScrollOffset(item.id, chapter, content.path,
								viewBinding.text.width, viewBinding.text.height, currentCss.hashCode().toString()) else null
							viewBinding.text.restoreReadingLocator(savedLocator, content.path, position, exactOffset) { _ ->
								if (isDestroyed || documentGeneration != generation) return@restoreReadingLocator
								viewBinding.text.alpha = 1f
								documentReady = true
								beginReadingSession()
								invalidateOptionsMenu()
								viewBinding.text.evaluateJavascript(searchScript) {
									if (isDestroyed || documentGeneration != generation) return@evaluateJavascript
									if (searchMode) runChapterSearch(viewBinding.searchQuery.text.toString())
									viewBinding.text.evaluateJavascript(lineGuideScript) {
										if (isDestroyed || documentGeneration != generation) return@evaluateJavascript
										viewBinding.text.lineGuideEnabled = store.settings().getBoolean("lineGuideEnabled", false)
										val savedGuide = store.lineGuideLocator(item.id, chapter, content.path)
										if (savedGuide != null) viewBinding.text.evaluateJavascript("window.roveliLineGuide.restore($savedGuide)", null)
										applyLineGuide()
										updateProgress()
									}
								}
								viewBinding.text.evaluateJavascript(marksScript) {
									if (isDestroyed || documentGeneration != generation) return@evaluateJavascript
									marksReady = true
									applyHighlights()
									onSpeechChanged(speech.state.value)
								}
								// The first frame of a new page view can throw a restored place back to the top.
								val mayBeReset = savedLocator == null && position > 0f
								if (restoreSavedInstancePosition || mayBeReset) {
									viewBinding.text.postDelayed({
										if (!isDestroyed && documentGeneration == generation &&
											(restoreSavedInstancePosition || viewBinding.text.readingFraction() == 0f)) {
											viewBinding.text.scrollToFraction(position)
											updateProgress()
										}
									}, 350L)
								}
								persist()
								if (pendingAnchor != null || pendingSearch != null || pendingHighlight != null || viewBinding.text.pagedReading) {
									// Wait for the page's own position restore, which would undo an earlier jump.
									viewBinding.text.postDelayed({
										if (isDestroyed || documentGeneration != generation) return@postDelayed
										// A saved position can fall between two pages.
										if (viewBinding.text.pagedReading) viewBinding.text.scrollToPage(0, viewBinding.text.scrollX, false)
										pendingAnchor?.let { anchor -> pendingAnchor = null; scrollToAnchor(anchor) }
										pendingSearch?.let { query -> pendingSearch = null; openChapterSearch(query) }
										pendingHighlight?.let { highlight -> pendingHighlight = null; revealHighlight(highlight) }
									}, 350L)
								}
							}
						}
					}
				}, 150L)
			}
		}
		viewBinding.text.loadUrl(url)
		invalidateOptionsMenu()
	}

	/** Android closed the page renderer to free memory, and its view is dead. Start again at the saved place. */
	private fun onRendererGone() {
		if (documentReady) {
			restorePosition = position()
			// The last scroll may not be saved yet, and the older saved place would win over it.
			persist()
		}
		documentReady = false
		documentGeneration++
		if (isFinishing || isDestroyed) return
		val now = android.os.SystemClock.elapsedRealtime()
		val isRepeated = lastRendererLoss > 0L && now - lastRendererLoss < 10_000L
		lastRendererLoss = now
		if (isRepeated) {
			// Do not keep reopening a page that the device cannot show.
			toast(R.string.novel_load_failed)
			finish()
		} else recreate()
	}

	private fun followLink(target: Int, anchor: String?) {
		// The tap on a link can also count as a tap on the page, which shows the controls.
		if (!searchMode) showControls(false)
		if (anchor == null) {
			linkOrigin = null
			if (target != chapter) load(target)
			return
		}
		linkOrigin = LinkOrigin(chapter, position(), target)
		if (target == chapter) scrollToAnchor(anchor) else {
			load(target, 0f)
			pendingAnchor = anchor
		}
	}

	private fun scrollToAnchor(anchor: String) {
		val generation = documentGeneration
		viewBinding.text.scrollToAnchor(anchor) {
			if (!isDestroyed && documentGeneration == generation) {
				linkOrigin?.landing = if (viewBinding.text.pagedReading) viewBinding.text.scrollX else viewBinding.text.scrollY
				updateProgress()
			}
		}
	}

	/** Returns from a footnote or cross-reference, unless the reader has since moved on from it. */
	private fun returnFromLink(): Boolean {
		val origin = linkOrigin ?: return false
		linkOrigin = null
		val landing = origin.landing ?: return false
		val text = viewBinding.text
		val moved = kotlin.math.abs((if (text.pagedReading) text.scrollX else text.scrollY) - landing)
		if (!documentReady || chapter != origin.targetChapter || moved > 2 * (if (text.pagedReading) text.width else text.height)) return false
		if (origin.chapter == chapter) text.scrollToFraction(origin.position) else load(origin.chapter, origin.position)
		return true
	}

	private fun confirmExternalLink(uri: Uri) {
		if (uri.scheme?.lowercase() !in setOf("http", "https", "mailto")) return
		if (!searchMode) showControls(false)
		MaterialAlertDialogBuilder(this).setTitle(R.string.novel_open_link).setMessage(uri.toString())
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.novel_open) { _, _ ->
				if (!router.openExternalBrowser(uri.toString())) toast(R.string.novel_no_link_app)
			}.show()
	}

	private fun showBookSearch() {
		val padding = (24 * resources.displayMetrics.density).roundToInt()
		val input = EditText(this).apply {
			hint = getString(R.string.novel_search_whole_book)
			setSingleLine()
			imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
			setText(viewBinding.searchQuery.text)
			setSelection(text.length)
		}
		val container = android.widget.FrameLayout(this).apply { setPadding(padding, 0, padding, 0); addView(input) }
		val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.novel_search_whole_book).setView(container)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.search) { _, _ -> searchBook(input.text.toString().trim()) }
			.create()
		input.setOnEditorActionListener { _, _, _ ->
			dialog.dismiss()
			searchBook(input.text.toString().trim())
			true
		}
		dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
		dialog.show()
		input.requestFocus()
	}

	private fun searchBook(query: String) {
		if (query.isEmpty()) return
		val book = item
		bookSearchJob?.cancel()
		val progress = MaterialAlertDialogBuilder(this).setMessage(R.string.novel_searching_book)
			.setNegativeButton(android.R.string.cancel, null)
			.setOnDismissListener { bookSearchJob?.cancel() }.create()
		bookSearchJob = lifecycleScope.launch {
			progress.show()
			val hits = withContext(Dispatchers.IO) {
				runCatching {
					ZipFile(store.file(book.id)).use { archive ->
						EpubText.search(archive, book.book, query, { zip, path -> chapterHtml(zip, path) }) { coroutineContext[kotlinx.coroutines.Job]?.isActive != false }
					}
				}.getOrDefault(emptyList())
			}
			ensureActive()
			progress.setOnDismissListener(null)
			progress.dismiss()
			showBookSearchResults(query, hits)
		}
	}

	private fun showBookSearchResults(query: String, hits: List<EpubSearchHit>) {
		val dialog = MaterialAlertDialogBuilder(this)
		if (hits.isEmpty()) {
			dialog.setTitle(R.string.nothing_found).setMessage(getString(R.string.novel_book_search_empty, query))
				.setPositiveButton(android.R.string.ok, null).show()
			return
		}
		val rows = hits.map { hit ->
			androidx.core.text.buildSpannedString {
				inSpans(android.text.style.StyleSpan(android.graphics.Typeface.BOLD)) { append(item.book.chapters[hit.chapter].title) }
				append("  ")
				append(resources.getQuantityString(R.plurals.novel_matches, hit.matches, hit.matches))
				append("\n")
				inSpans(android.text.style.RelativeSizeSpan(.85f)) { append(hit.snippet) }
			}
		}
		val adapter = android.widget.ArrayAdapter<CharSequence>(this, R.layout.item_novel_search_result, rows)
		dialog.setTitle(getString(R.string.novel_book_search_results, query)).setAdapter(adapter) { _, which ->
			val target = hits[which].chapter
			linkOrigin = null
			if (target == chapter && documentReady) openChapterSearch(query) else {
				load(target, 0f)
				pendingSearch = query
			}
		}.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun isBookmarked(index: Int): Boolean =
		NovelLibraryRepository.chapterId(item.id, item.book.chapters[index].path) in bookmarkedChapters

	private fun showControls(visible: Boolean) {
		val changed = controlsVisible != visible
		controlsVisible = visible
		ViewCompat.requestApplyInsets(viewBinding.root)
		val settings = store.settings()
		val animate = changed && !settings.getBoolean("pageReaderDisableAnimation", false)
		toggleOverlay(viewBinding.controls, visible, animate)
		toggleOverlay(viewBinding.topChromeScrim, visible, animate)
		toggleOverlay(viewBinding.bottomChromeScrim, visible && !searchMode, animate)
		setImmersiveFooterVisible(footerEnabled && !visible)
		viewBinding.chapterSearch.isVisible = searchMode && visible
		viewBinding.readerActions.isVisible = visible && !searchMode
		updateSpeechBar()
		updateSeekbarVisibility(settings)

		WindowCompat.getInsetsController(window, viewBinding.root).apply {
			systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
			if (visible) {
				isAppearanceLightStatusBars = lightChrome
				show(WindowInsetsCompat.Type.systemBars())
			} else if (store.settings().getBoolean("fullScreenMode", true)) hide(WindowInsetsCompat.Type.systemBars())
			else show(WindowInsetsCompat.Type.systemBars())
		}
		viewBinding.text.post { if (documentReady && !isDestroyed) applyLineGuide() }
	}

	private fun updateSeekbarVisibility(settings: android.content.SharedPreferences = store.settings()) {
		viewBinding.chapterScroll.isVisible = controlsVisible && !searchMode && settings.getBoolean("verticalSeekbar", true)
	}

	private fun chapterEndSection(index: Int): String {
		val title = item.book.chapters[index].title
		val next = item.book.chapters.getOrNull(index + 1)
		val finished = if (next == null) getString(R.string.novel_book_completed)
			else getString(R.string.novel_finished_chapter, title)
		val nextLabel = next?.let { getString(R.string.novel_next_chapter, it.title) }
		return NovelChapterEndMarkup.render(finished, nextLabel, next?.let { chapterUrl(it.path) })
	}

	private fun chapterEndStyles(background: String, foreground: String): String {
		val pageColor = android.graphics.Color.parseColor(background)
		val buttonBackground = if (androidx.core.graphics.ColorUtils.calculateLuminance(pageColor) < .179) "#CCCCCC" else foreground
		val buttonColor = if (androidx.core.graphics.ColorUtils.calculateContrast(
			pageColor, android.graphics.Color.parseColor(buttonBackground),
		) >= 4.5) background else if (androidx.core.graphics.ColorUtils.calculateLuminance(
			android.graphics.Color.parseColor(buttonBackground),
		) > .5) "#111111" else "#FFFFFF"
		return NovelChapterEndMarkup.styles(background, foreground, buttonBackground, buttonColor)
	}

	private fun chapterUrl(path: String) = Uri.Builder().scheme("https").authority(ORIGIN).path("/$path").build().toString()

	private fun toggleOverlay(view: View, visible: Boolean, animate: Boolean) {
		view.animate().cancel()
		view.importantForAccessibility = if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
			else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
		if (!animate) {
			view.alpha = 1f
			view.isVisible = visible
			return
		}
		if (visible && !view.isVisible) {
			view.alpha = 0f
			view.isVisible = true
		}
		if (view.isVisible) {
			view.animate().alpha(if (visible) 1f else 0f).setDuration(150L)
				.withEndAction { if (!visible) view.isVisible = false }.start()
		}
	}

	/** Footer is independent of the controls' fade so its indicators cannot inherit a partial alpha. */
	private fun setImmersiveFooterVisible(visible: Boolean) {
		viewBinding.readingFooter.animate().cancel()
		viewBinding.readingFooter.alpha = 1f
		viewBinding.readingFooter.importantForAccessibility = if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
			else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
		viewBinding.readingFooter.isVisible = visible
	}

	private fun showChapters() {
		if (!::item.isInitialized) return
		val rows = viewBinding.chapterRows
		viewBinding.chapterPanel.layoutParams = viewBinding.chapterPanel.layoutParams.apply {
			width = (viewBinding.root.width * .85f).roundToInt().coerceAtMost((420 * resources.displayMetrics.density).roundToInt())
		}
		rows.adapter = object : RecyclerView.Adapter<ChapterHolder>() {
			override fun getItemCount() = item.book.chapters.size
			override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChapterHolder {
				val row = layoutInflater.inflate(android.R.layout.simple_list_item_1, parent, false) as TextView
				return ChapterHolder(row)
			}

			override fun onBindViewHolder(holder: ChapterHolder, position: Int) {
				val title = item.book.chapters[position].title
				holder.label.text = if (isBookmarked(position)) getString(R.string.novel_bookmarked_indicator, title) else title
				holder.label.isSelected = position == chapter
				holder.label.setBackgroundColor(if (position == chapter) {
					MaterialColors.getColor(holder.label, com.google.android.material.R.attr.colorSecondaryContainer)
				} else android.graphics.Color.TRANSPARENT)
				holder.label.setOnClickListener {
					closeChapters()
					showControls(false)
					if (position != chapter) load(position)
				}
			}
		}
		viewBinding.chapterDrawer.isVisible = true
		fadeIn(viewBinding.chapterDrawer)
		viewBinding.controls.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
		viewBinding.text.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
		(rows.layoutManager as LinearLayoutManager).scrollToPositionWithOffset((chapter - 2).coerceAtLeast(0), 0)
	}

	private fun fadeIn(view: View) {
		view.animate().cancel()
		view.alpha = 0f
		view.animate().alpha(1f).setDuration(150L).start()
	}

	private fun closeChapters() {
		viewBinding.chapterDrawer.isVisible = false
		viewBinding.controls.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
		viewBinding.text.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
	}

	private class ChapterHolder(val label: TextView) : RecyclerView.ViewHolder(label)

	private fun updateProgress() {
		if (!documentReady) return
		val fraction = viewBinding.text.readingFraction()
		viewBinding.chapterScroll.fraction = fraction
		viewBinding.chapterScroll.isEnabled = viewBinding.text.readingRange() > 0
		viewBinding.bookProgress.text = progressModel?.let { model ->
			getString(R.string.percent_string_pattern,
				org.koitharu.kotatsu.list.domain.ReadingProgress.percentToString(model.fraction(chapter, position()), true))
		}.orEmpty()
		viewBinding.bookProgress.isVisible = store.settings().getBoolean("footerProgress", true)
	}

	private fun position(): Float = if (viewBinding.text.readingRange() > 0) {
		viewBinding.text.readingFraction()
	} else if (chapter == item.book.chapters.lastIndex) 1f else 0f

	private fun percent(fraction: Float): String = java.text.NumberFormat.getPercentInstance().format(fraction)

	private fun updateFooter() {
		val battery = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
		viewBinding.battery.text = if (battery in 0..100) percent(battery / 100f) else ""
		viewBinding.clock.text = DateFormat.getTimeFormat(this).format(Date())
		updateProgress()
	}

	private fun clearSearch() {
		searchHandler.removeCallbacks(runChapterSearch)
		searchCount = 0
		viewBinding.searchCounter.text = "0/0"
		viewBinding.text.evaluateJavascript("window.roveliChapterSearch && window.roveliChapterSearch.clear()", null)
		invalidateOptionsMenu()
	}

	private fun openChapterSearch() = openChapterSearch(null)

	private fun openChapterSearch(query: String?) {
		pauseReadingSession()
		searchMode = true
		showControls(true)
		invalidateOptionsMenu()
		if (query != null) {
			// Opened from a result: show the match rather than the keyboard.
			viewBinding.searchQuery.setText(query)
			return
		}
		viewBinding.searchQuery.requestFocus()
		showSearchKeyboard()
	}

	private fun closeChapterSearch() {
		if (!searchMode) return
		searchMode = false
		searchHandler.removeCallbacks(runChapterSearch)
		viewBinding.searchQuery.setText("")
		clearSearch()
		viewBinding.searchQuery.clearFocus()
		(viewBinding.searchQuery.context.getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
			?.hideSoftInputFromWindow(viewBinding.searchQuery.windowToken, 0)
		showControls(true)
		invalidateOptionsMenu()
		beginReadingSession()
	}

	private fun showSearchKeyboard() {
		viewBinding.searchQuery.post {
			(viewBinding.searchQuery.context.getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
				?.showSoftInput(viewBinding.searchQuery, InputMethodManager.SHOW_IMPLICIT)
		}
	}

	private fun runChapterSearch(query: String) {
		if (!documentReady || !searchMode) return
		val script = "window.roveliChapterSearch ? window.roveliChapterSearch.search(${org.json.JSONObject.quote(query)}) : {current:0,total:0}"
		viewBinding.text.evaluateJavascript(script) { raw -> updateSearchResult(raw) }
	}

	private fun navigateSearch(direction: Int) {
		if (searchCount == 0) return
		viewBinding.text.evaluateJavascript("window.roveliChapterSearch.move($direction)") { raw -> updateSearchResult(raw) }
	}

	private fun updateSearchResult(raw: String?) {
		val result = runCatching { org.json.JSONObject(raw ?: "{}") }.getOrNull() ?: return
		val current = result.optInt("current", 0)
		searchCount = result.optInt("total", 0)
		viewBinding.searchCounter.text = "$current/$searchCount"
		updateSearchNavigation()
	}

	private fun updateSearchNavigation() {
		val enabled = searchCount > 0
		viewBinding.searchPrevious.isEnabled = enabled
		viewBinding.searchNext.isEnabled = enabled
		val alpha = if (enabled) 1f else .38f
		viewBinding.searchPrevious.alpha = alpha
		viewBinding.searchNext.alpha = alpha
	}

	private val darkTheme: Boolean
		get() = isDarkAmoledTheme() ||
			(resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
			android.content.res.Configuration.UI_MODE_NIGHT_YES

	private fun applyReaderAppearance() {
		val settings = store.settings()
		NovelTextSettings.migratePalette(settings)
		val (background, foreground) = NovelTextSettings.colors(settings, darkTheme)
		val fill = android.graphics.Color.parseColor(background)
		val text = android.graphics.Color.parseColor(foreground)
		viewBinding.root.setBackgroundColor(fill)
		viewBinding.text.setBackgroundColor(fill)
		chromeInk = if (NovelTextSettings.isAmoled(settings)) android.graphics.Color.WHITE
			else if (androidx.core.graphics.ColorUtils.calculateContrast(text, fill) >= 4.5) text
			else if (androidx.core.graphics.ColorUtils.calculateLuminance(fill) > .179) android.graphics.Color.BLACK
			else android.graphics.Color.WHITE
		lightChrome = androidx.core.graphics.ColorUtils.calculateLuminance(fill) > .179
		viewBinding.toolbar.setBackgroundColor(android.graphics.Color.TRANSPARENT)
		viewBinding.toolbar.setTitleTextColor(chromeInk)
		viewBinding.toolbar.setSubtitleTextColor(androidx.core.graphics.ColorUtils.setAlphaComponent(chromeInk, 204))
		viewBinding.toolbar.navigationIcon?.mutate()?.setTint(chromeInk)
		viewBinding.toolbar.overflowIcon?.mutate()?.setTint(chromeInk)
		val searchHint = androidx.core.graphics.ColorUtils.setAlphaComponent(chromeInk, 179)
		viewBinding.searchQuery.setTextColor(chromeInk)
		viewBinding.searchQuery.setHintTextColor(searchHint)
		viewBinding.searchCounter.setTextColor(searchHint)
		val searchTint = android.content.res.ColorStateList.valueOf(chromeInk)
		viewBinding.searchIcon.imageTintList = searchTint
		viewBinding.searchPrevious.imageTintList = searchTint
		viewBinding.searchNext.imageTintList = searchTint
		viewBinding.searchClear.imageTintList = searchTint
		viewBinding.chapterSearch.setBackgroundColor(fill)
		val topScrim = android.graphics.drawable.GradientDrawable(
			android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
			intArrayOf(fill, fill,
				androidx.core.graphics.ColorUtils.setAlphaComponent(fill, 0)),
		)
		viewBinding.topChromeScrim.background = topScrim
		viewBinding.bottomChromeScrim.background = android.graphics.drawable.GradientDrawable(
			android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
			intArrayOf(fill, fill,
				androidx.core.graphics.ColorUtils.setAlphaComponent(fill, 0)),
		)
		viewBinding.readerActions.setBackgroundColor(android.graphics.Color.TRANSPARENT)
		val tint = android.content.res.ColorStateList(
			arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
			intArrayOf(androidx.core.graphics.ColorUtils.setAlphaComponent(chromeInk, 96), chromeInk),
		)
		for (button in listOf(viewBinding.previousChapter, viewBinding.chapterTop, viewBinding.chapterList,
			viewBinding.readerSettings, viewBinding.nextChapter)) {
			button.imageTintList = tint
		}
		for (button in listOf(viewBinding.speechPrevious, viewBinding.speechToggle, viewBinding.speechNext,
			viewBinding.speechTimer, viewBinding.speechStop)) {
			button.imageTintList = tint
		}
		viewBinding.speechProgress.setTextColor(chromeInk)
		viewBinding.speechBar.background = android.graphics.drawable.GradientDrawable().apply {
			cornerRadius = 16 * resources.displayMetrics.density
			setColor(fill)
			setStroke(resources.displayMetrics.density.roundToInt().coerceAtLeast(1), androidx.core.graphics.ColorUtils.setAlphaComponent(chromeInk, 64))
		}
		viewBinding.chapterScroll.setPalette(chromeInk, fill, NovelTextSettings.isAmoled(settings))
		window.statusBarColor = if (NovelTextSettings.isAmoled(settings)) fill else defaultStatusBarColor
		window.navigationBarColor = if (NovelTextSettings.isAmoled(settings)) fill else defaultNavigationBarColor
		invalidateOptionsMenu()
		viewBinding.readingFooter.setBackgroundColor(fill)
		val indicatorInk = if (NovelTextSettings.isAmoled(settings)) android.graphics.Color.WHITE
			else if (androidx.core.graphics.ColorUtils.calculateLuminance(fill) < .179) {
				if (androidx.core.graphics.ColorUtils.calculateContrast(text, fill) >= 4.5) text
				else android.graphics.Color.rgb(230, 230, 230)
			} else text
		viewBinding.battery.setTextColor(indicatorInk)
		viewBinding.bookProgress.setTextColor(indicatorInk)
		viewBinding.clock.setTextColor(indicatorInk)
		val showBatteryAndTime = settings.getBoolean("showBatteryAndTime", settings.getBoolean("footerBattery", true) || settings.getBoolean("footerClock", true))
		viewBinding.battery.visibility = if (showBatteryAndTime && settings.getBoolean("footerBattery", true)) View.VISIBLE else View.INVISIBLE
		viewBinding.clock.visibility = if (showBatteryAndTime && settings.getBoolean("footerClock", true)) View.VISIBLE else View.INVISIBLE
		viewBinding.bookProgress.visibility = if (settings.getBoolean("footerProgress", true)) View.VISIBLE else View.INVISIBLE
		footerEnabled = settings.getBoolean("footerProgress", true) || showBatteryAndTime && (settings.getBoolean("footerBattery", true) || settings.getBoolean("footerClock", true))
		setImmersiveFooterVisible(footerEnabled && !controlsVisible)
		toggleOverlay(viewBinding.topChromeScrim, controlsVisible, animate = false)
		toggleOverlay(viewBinding.bottomChromeScrim, controlsVisible, animate = false)
		updateSeekbarVisibility(settings)
		val brightness = settings.getInt("brightness", -1)
		window.attributes = window.attributes.apply { screenBrightness = if (brightness < 0) -1f else brightness / 100f }
		applyKeepScreenOn()
	}

	private fun showSettings() {
		pauseReadingSession()
		NovelReaderSettingsSheet(this, store.settings(), { changed ->
			val position = if (documentReady) position() else restorePosition
			when {
				changed.startsWith("reload:") && ::item.isInitialized -> load(chapter, position)
				else -> {
					if (changed in setOf("theme", "showBatteryAndTime", "footerBattery", "footerClock", "footerProgress", "verticalSeekbar", "brightness", "keepScreenOn")) applyReaderAppearance()
					viewBinding.text.pagedReading = store.settings().getBoolean("pageReader", false)
					if (changed in setOf("speechRate", "speechPitch", "ttsVoice", "ttsLanguage")) speech.applyPreferences()
					if (changed == "autoScroll") {
						if (store.settings().getBoolean("autoScroll", false)) startAutoScroll()
						else autoScrollHandler.removeCallbacks(autoScrollTick)
					}
					if (changed == "fullScreenMode") showControls(controlsVisible)
					if (changed in setOf("lineGuideEnabled", "lineGuideLines", "lineGuideFollow")) applyLineGuide()
					if (documentReady && changed !in setOf("lineGuideEnabled", "lineGuideLines", "lineGuideFollow")) queueReaderCss(position)
				}
			}
		}, ::handleTtsAction, ::onReaderSliderChanged).show().setOnDismissListener { beginReadingSession() }
	}

	private fun onReaderSliderChanged(key: String, value: Int, finished: Boolean) {
		val settings = store.settings()
		val position = if (documentReady) position() else restorePosition
		if (key == "lineGuideDim") {
			if (finished) settings.edit().putInt(key, value).apply()
			applyLineGuide(value)
			return
		}
		readerStylePreview[key] = value
		if (finished) {
			settings.edit().putInt(key, value).apply()
			readerStylePreview.remove(key)
		}
		if (key in setOf("fontSize", "lineHeight", "margin")) {
			if (documentReady) queueReaderCss(position)
		} else if (finished && key in setOf("speechRate", "speechPitch")) {
			speech.applyPreferences()
		}
	}

	private fun applyLineGuide(dimOverride: Int? = null) {
		val settings = store.settings()
		val background = NovelTextSettings.colors(settings, darkTheme).first
		val encodedBackground = org.json.JSONObject.quote(background)
		val enabled = settings.getBoolean("lineGuideEnabled", false)
		viewBinding.text.lineGuideEnabled = enabled
		val webLocation = IntArray(2)
		viewBinding.text.getLocationOnScreen(webLocation)
		val webTop = webLocation[1]
		val webBottom = webTop + viewBinding.text.height
		val clearance = (8 * resources.displayMetrics.density).roundToInt()
		fun topOf(view: View): Int {
			val location = IntArray(2)
			view.getLocationOnScreen(location)
			return location[1]
		}
		fun bottomOf(view: View): Int = topOf(view) + view.height
		val safeTop = if (controlsVisible) maxOf(
			if (viewBinding.toolbar.isShown) bottomOf(viewBinding.toolbar) - webTop + clearance else 0,
			if (viewBinding.chapterSearch.isShown) bottomOf(viewBinding.chapterSearch) - webTop + clearance else 0,
		) else 0
		val safeBottom = maxOf(
			if (viewBinding.readerActions.isShown) webBottom - topOf(viewBinding.readerActions) + clearance else 0,
			if (viewBinding.speechBar.isShown) webBottom - topOf(viewBinding.speechBar) + clearance else 0,
			if (viewBinding.readingFooter.isShown) webBottom - topOf(viewBinding.readingFooter) + clearance else 0,
		)
		val safeTopCss = (safeTop / resources.displayMetrics.density).roundToInt()
		val safeBottomCss = (safeBottom / resources.displayMetrics.density).roundToInt()
		viewBinding.text.evaluateJavascript(
			"window.roveliLineGuide&&window.roveliLineGuide.configure($enabled,${dimOverride ?: settings.getInt("lineGuideDim", 75)},${settings.getInt("lineGuideLines", 1)},${settings.getBoolean("lineGuideFollow", true)},$encodedBackground,${!settings.getBoolean("pageReaderDisableAnimation", false)},$safeTopCss,$safeBottomCss)", null,
		)
	}

	private fun saveLineGuideAnchor() {
		if (!::item.isInitialized || !documentReady || isIncognito || !store.settings().getBoolean("lineGuideEnabled", false)) return
		val bookId = item.id
		val index = chapter
		val generation = documentGeneration
		val path = item.book.chapters[index].path
		viewBinding.text.evaluateJavascript("window.roveliLineGuide&&window.roveliLineGuide.getAnchor()") { raw ->
			if (isDestroyed || isFinishing || !documentReady || documentGeneration != generation || chapter != index || item.id != bookId || raw == null || raw == "null") return@evaluateJavascript
			val value = runCatching {
				val encoded = org.json.JSONTokener(raw).nextValue() as String
				org.json.JSONObject(encoded).optInt("offset", -1)
			}.getOrDefault(-1)
			if (value >= 0) store.saveLineGuideLocator(bookId, index, path, value)
		}
	}

	private fun queueReaderCss(position: Float) {
		queuedStylePosition = position
		viewBinding.text.removeCallbacks(readerStyleFrame)
		viewBinding.text.postOnAnimation(readerStyleFrame)
	}

	private fun applyReaderCssLive(position: Float) = applyReaderCssLive(position, emptyMap(), null)

	private fun applyReaderCssLive(position: Float, preview: Map<String, Int>) = applyReaderCssLive(position, preview, null)

	private fun applyReaderCssLive(position: Float, preview: Map<String, Int>, onApplied: (() -> Unit)?) {
		val settings = store.settings()
		val css = NovelTextSettings.css(settings, darkTheme, preview)
		val (background, foreground) = NovelTextSettings.colors(settings, darkTheme)
		currentCss = css
		val script = NovelTextSettings.liveStyleScript(
			css, settings, preview, position, darkTheme, chapterEndStyles(background, foreground),
		)
		viewBinding.text.evaluateJavascript(script) { result ->
			if (result == null || result == "null" || result == "false") {
				if (!isDestroyed && documentReady) load(chapter, position)
				else onApplied?.invoke()
			} else {
				viewBinding.text.evaluateJavascript("window.roveliChapterSearch && window.roveliChapterSearch.refresh()", null)
				viewBinding.text.evaluateJavascript("window.roveliLineGuide && window.roveliLineGuide.relayout()", null)
				viewBinding.text.postOnAnimation {
					viewBinding.text.postOnAnimation {
						if (!isDestroyed && documentReady) { updateProgress(); persist() }
					}
				}
				onApplied?.invoke()
			}
		}
	}

	private fun applyKeepScreenOn() {
		if (store.settings().getBoolean("keepScreenOn", true) && !isFinishing) {
			window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
		} else {
			window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
		}
	}

	private fun startAutoScroll() {
		autoScrollHandler.removeCallbacks(autoScrollTick)
		autoScrollHandler.postDelayed(autoScrollTick, 300L)
	}

	private fun showTimer() {
		val options = intArrayOf(0, 10, 20, 30, 60)
		val labels = options.map { if (it == 0) getString(R.string.novel_no_timer) else getString(R.string.novel_timer_minutes, it) }
		MaterialAlertDialogBuilder(this).setTitle(R.string.novel_sleep_timer)
			.setSingleChoiceItems(labels.toTypedArray(), options.indexOf(speech.sleepMinutes)) { dialog, which ->
				speech.setSleepTimer(options[which])
				dialog.dismiss()
			}.setNegativeButton(android.R.string.cancel, null).show()
	}

	/** Reads aloud from [offset] in the chapter's text, or from the first paragraph on screen. */
	private fun speak(offset: Int? = null) {
		if (!documentReady || !store.settings().getBoolean("TTSEnable", true)) return
		val generation = documentGeneration
		val index = chapter
		lifecycleScope.launch {
			val paragraphs = withContext(Dispatchers.IO) { speech.paragraphs(item, index) }
			if (documentGeneration != generation) return@launch
			if (paragraphs.isEmpty()) {
				toast(R.string.nothing_found)
				return@launch
			}
			val find = if (offset != null) "paragraphAt($offset)" else "firstVisibleParagraph()"
			sendParagraphs(paragraphs)
			viewBinding.text.evaluateJavascript("window.roveliMarks?window.roveliMarks.$find:-1") { result ->
				if (isDestroyed || documentGeneration != generation) return@evaluateJavascript
				val start = result?.toIntOrNull()?.takeIf { it >= 0 } ?: (position() * paragraphs.size).toInt()
				speech.start(item, index, paragraphs, start, isIncognito)
			}
		}
	}

	private fun sendParagraphs(paragraphs: List<String>) {
		if (pageParagraphs === paragraphs) return
		pageParagraphs = paragraphs
		viewBinding.text.evaluateJavascript("window.roveliMarks&&window.roveliMarks.setParagraphs(${org.json.JSONArray(paragraphs)})", null)
	}

	private fun onSpeechChanged(any: NovelSpeechPlayer.State?) {
		if (!::item.isInitialized) return
		val state = any?.takeIf { it.book.id == item.id }
		updateSpeechBar(state)
		if (state != null && state.chapter != chapter) {
			load(state.chapter, 0f)
			return
		}
		if (!documentReady || !marksReady) return
		if (state == null) {
			viewBinding.text.evaluateJavascript("window.roveliMarks.speak(-1,false)", null)
			return
		}
		sendParagraphs(state.paragraphs)
		val follow = store.settings().getBoolean("ttsScrollWithSpeech", true)
		viewBinding.text.evaluateJavascript("window.roveliMarks.speak(${state.paragraph},$follow)", null)
	}

	private fun updateSpeechBar(state: NovelSpeechPlayer.State? = speechState) {
		viewBinding.speechBar.isVisible = state != null && !searchMode
		if (state == null) return
		viewBinding.speechProgress.text = getString(R.string.novel_speech_progress, state.paragraph + 1, state.paragraphs.size)
		viewBinding.speechToggle.setImageResource(if (state.isPlaying) R.drawable.ic_action_pause else R.drawable.ic_play)
		viewBinding.speechToggle.contentDescription =
			getString(if (state.isPlaying) R.string.novel_speech_pause else R.string.novel_speech_play)
	}

	private fun handleTtsAction(action: NovelReaderSettingsSheet.TtsAction) {
		when (action) {
			NovelReaderSettingsSheet.TtsAction.PLAY -> if (speechState == null) speak() else speech.play()
			NovelReaderSettingsSheet.TtsAction.PAUSE -> speech.pause()
			NovelReaderSettingsSheet.TtsAction.STOP -> speech.stop()
			NovelReaderSettingsSheet.TtsAction.PREVIOUS -> speech.skip(-1)
			NovelReaderSettingsSheet.TtsAction.NEXT -> speech.skip(1)
			NovelReaderSettingsSheet.TtsAction.PICK_VOICE -> speech.withEngine { showTtsVoicePicker() }
			NovelReaderSettingsSheet.TtsAction.PICK_LANGUAGE -> speech.withEngine { showTtsLanguagePicker() }
			NovelReaderSettingsSheet.TtsAction.ENGINE_SETTINGS -> runCatching {
				startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS"))
			}.onFailure { Toast.makeText(this, "System TTS settings are unavailable", Toast.LENGTH_SHORT).show() }
		}
	}

	private fun showTtsVoicePicker() {
		if (isDestroyed) return
		val voices = speech.voices
		val choices = listOf("System default") + voices.map { "${it.name} · ${it.locale.displayName}" }
		MaterialAlertDialogBuilder(this).setTitle("TTS voice").setItems(choices.toTypedArray()) { _, index ->
			store.settings().edit().putString("ttsVoice", voices.getOrNull(index - 1)?.name).apply()
			speech.applyPreferences()
		}.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun showTtsLanguagePicker() {
		if (isDestroyed) return
		val locales = speech.languages
		val choices = listOf("System default") + locales.map(Locale::getDisplayName)
		MaterialAlertDialogBuilder(this).setTitle("TTS language").setItems(choices.toTypedArray()) { _, index ->
			store.settings().edit().putString("ttsLanguage", locales.getOrNull(index - 1)?.toLanguageTag()).remove("ttsVoice").apply()
			speech.applyPreferences()
		}.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun onSelectionAction(action: Int) {
		if (!documentReady || !marksReady) return
		val generation = documentGeneration
		viewBinding.text.evaluateJavascript("window.roveliMarks.selection()") { raw ->
			if (isDestroyed || documentGeneration != generation) return@evaluateJavascript
			val selection = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return@evaluateJavascript
			viewBinding.text.evaluateJavascript("window.roveliMarks.clearSelection()", null)
			val start = selection.getInt("start")
			if (action == R.id.novel_action_read) {
				speak(start)
				return@evaluateJavascript
			}
			val existing = store.highlights(item.id)
			val highlight = EpubHighlight(
				id = maxOf(System.currentTimeMillis(), (existing.maxOfOrNull { it.id } ?: 0L) + 1L),
				path = item.book.chapters[chapter].path,
				start = start,
				end = selection.getInt("end"),
				text = selection.getString("text"),
				color = store.settings().getString(HIGHLIGHT_COLOR, null)?.takeIf { it in EpubHighlight.COLORS } ?: EpubHighlight.COLORS.first(),
			)
			if (action == R.id.novel_action_note) showHighlightEditor(highlight, isNew = true) else {
				store.saveHighlight(item.id, highlight)
				applyHighlights()
			}
		}
	}

	private fun applyHighlights() {
		if (!marksReady) return
		val path = item.book.chapters[chapter].path
		val marks = store.highlights(item.id).filter { it.path == path }
		viewBinding.text.hasHighlights = marks.isNotEmpty()
		val values = org.json.JSONArray(marks.map {
			org.json.JSONObject().put("id", it.id).put("start", it.start).put("end", it.end).put("color", it.color)
		})
		viewBinding.text.evaluateJavascript("window.roveliMarks.set($values)", null)
	}

	private fun revealHighlight(highlight: EpubHighlight) {
		val generation = documentGeneration
		viewBinding.text.evaluateJavascript("window.roveliMarks&&window.roveliMarks.reveal(${highlight.start},${highlight.end})") {
			viewBinding.text.postOnAnimation {
				if (isDestroyed || documentGeneration != generation) return@postOnAnimation
				linkOrigin?.landing = if (viewBinding.text.pagedReading) viewBinding.text.scrollX else viewBinding.text.scrollY
				updateProgress()
			}
		}
	}

	private fun showHighlightEditor(highlight: EpubHighlight, isNew: Boolean) {
		val binding = org.koitharu.kotatsu.databinding.DialogNovelHighlightBinding.inflate(layoutInflater)
		binding.quote.text = getString(R.string.novel_quote, highlight.text)
		binding.note.setText(highlight.note)
		var color = highlight.color
		val density = resources.displayMetrics.density
		val names = resources.getStringArray(R.array.novel_highlight_colors)
		val swatches = EpubHighlight.COLORS.mapIndexed { index, name ->
			androidx.appcompat.widget.AppCompatImageButton(this).apply {
				contentDescription = names[index]
				scaleType = android.widget.ImageView.ScaleType.CENTER
				background = android.graphics.drawable.InsetDrawable(android.graphics.drawable.GradientDrawable().apply {
					shape = android.graphics.drawable.GradientDrawable.OVAL
					setColor(HIGHLIGHT_INKS[index])
				}, (6 * density).roundToInt())
				imageTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.BLACK)
				binding.colors.addView(this, (48 * density).roundToInt(), (48 * density).roundToInt())
			} to name
		}
		fun select(name: String) {
			color = name
			for ((view, value) in swatches) {
				view.isSelected = value == name
				if (view.isSelected) view.setImageResource(R.drawable.ic_check) else view.setImageDrawable(null)
			}
		}
		swatches.forEach { (view, name) -> view.setOnClickListener { select(name) } }
		select(color)
		val dialog = MaterialAlertDialogBuilder(this).setView(binding.root)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.save) { _, _ ->
				store.saveHighlight(item.id, highlight.copy(color = color, note = binding.note.text.toString().trim()))
				store.settings().edit().putString(HIGHLIGHT_COLOR, color).apply()
				applyHighlights()
			}
		if (!isNew) dialog.setNeutralButton(R.string.delete) { _, _ ->
			store.deleteHighlight(item.id, highlight.id)
			applyHighlights()
		}
		dialog.show()
	}

	private fun showHighlights() {
		val order = item.book.chapters.withIndex().associate { it.value.path to it.index }
		val marks = store.highlights(item.id).filter { it.path in order }.sortedWith(compareBy({ order[it.path] }, { it.start }))
		val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.novel_highlights)
		if (marks.isEmpty()) {
			dialog.setMessage(R.string.novel_highlights_empty).setPositiveButton(android.R.string.ok, null).show()
			return
		}
		val rows = marks.map { mark ->
			androidx.core.text.buildSpannedString {
				inSpans(android.text.style.RelativeSizeSpan(.85f), android.text.style.StyleSpan(android.graphics.Typeface.BOLD)) {
					append(item.book.chapters[order.getValue(mark.path)].title)
				}
				append("\n")
				val ink = HIGHLIGHT_INKS[EpubHighlight.COLORS.indexOf(mark.color).coerceAtLeast(0)]
				inSpans(android.text.style.BackgroundColorSpan(androidx.core.graphics.ColorUtils.setAlphaComponent(ink, 107))) {
					append(if (mark.text.length > 160) mark.text.take(160).trimEnd() + "…" else mark.text)
				}
				if (mark.note.isNotEmpty()) append("\n").append(mark.note)
			}
		}
		val adapter = android.widget.ArrayAdapter<CharSequence>(this, R.layout.item_novel_search_result, rows)
		dialog.setAdapter(adapter) { _, which ->
			val mark = marks[which]
			val target = order.getValue(mark.path)
			linkOrigin = LinkOrigin(chapter, position(), target)
			showControls(false)
			if (target == chapter && documentReady) revealHighlight(mark) else {
				load(target, 0f)
				pendingHighlight = mark
			}
		}.setNegativeButton(android.R.string.cancel, null).setNeutralButton(R.string.share) { _, _ ->
			val share = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
				.putExtra(android.content.Intent.EXTRA_TEXT, EpubHighlight.export(item.book, marks))
			startActivity(android.content.Intent.createChooser(share, getString(R.string.novel_highlights)))
		}.show()
	}

	private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

	private fun fontStream(name: String): WebResourceResponse {
		if (NovelTextSettings.fonts.none { it.asset == name }) return blocked()
		return runCatching { WebResourceResponse("font/ttf", null, assets.open("fonts/$name")) }.getOrElse { blocked() }
	}

	internal companion object {
		const val ORIGIN = "novel.invalid"
		const val BOOKMARK = 1
		const val SPEAK = 3
		const val STOP = 4
		const val TIMER = 5
		const val EXPORT = 6
		const val ACTIVITY = 7
		const val SEARCH = 8
		const val LINE_GUIDE = 9
		const val SEARCH_BOOK = 10
		const val HIGHLIGHTS = 11
		const val HIGHLIGHT_COLOR = "highlightColor"
		val HIGHLIGHT_INKS = intArrayOf(0xFFFFCA28.toInt(), 0xFF66BB6A.toInt(), 0xFF42A5F5.toInt(), 0xFFEC6090.toInt())
		/** Outlives the screen, which is created again after each loss. */
		private var lastRendererLoss = 0L
		const val MAX_CHAPTER = 8L * 1024 * 1024

		fun blocked() = WebResourceResponse("text/plain", "UTF-8", 404, "Not found", emptyMap(),
			ByteArrayInputStream(byteArrayOf()))

		fun chapterHtml(archive: java.io.File, path: String): String = ZipFile(archive).use { chapterHtml(it, path) }

		fun chapterHtml(zip: ZipFile, path: String): String {
			val entry = requireNotNull(zip.getEntry(path))
			require(entry.size in 1..MAX_CHAPTER)
			return zip.getInputStream(entry).use { input ->
				ByteArrayOutputStream().use { output ->
					input.copyBounded(output, MAX_CHAPTER)
					EpubMarkup.decode(output.toByteArray())
				}
			}
		}

		fun resourceStream(archive: java.io.File, path: String): WebResourceResponse {
			val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(path.substringAfterLast('.', "").lowercase())
				?: "application/octet-stream"
			if (!(mime.startsWith("image/") || mime.startsWith("font/") || mime.startsWith("audio/") ||
					mime == "text/css" || mime in setOf("application/font-woff", "application/vnd.ms-opentype"))) return blocked()
			val zip = ZipFile(archive)
			try {
				val entry = zip.getEntry(path)
				if (entry == null || entry.isDirectory || entry.size !in 1..(48L * 1024 * 1024)) {
					zip.close()
					return blocked()
				}
				return WebResourceResponse(mime, if (mime == "text/css") "UTF-8" else null,
					object : FilterInputStream(zip.getInputStream(entry)) {
						override fun close() {
							try { super.close() } finally { zip.close() }
						}
					})
			} catch (error: IOException) {
				zip.close()
				throw error
			}
		}
	}
}
