package org.koitharu.kotatsu.novels

import org.koitharu.kotatsu.R
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.core.view.isVisible
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt
import javax.inject.Inject
import org.json.JSONObject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class NovelReaderChapterHandoffTest {

	@get:Rule var hiltRule = HiltAndroidRule(this)
	@get:Rule val emulatorStateRule = org.koitharu.kotatsu.EmulatorTestState.rule
	@Inject lateinit var novels: NovelLibraryRepository

	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

	@Test fun continueReadingRestoresSemanticPositionAfterTypographyChangeAndStaleHistory(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Reading position regression ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val prefs = context.getSharedPreferences("novel-reading", android.content.Context.MODE_PRIVATE)
		val previous = prefs.all.toMap()
		var id: String? = null
		try {
			writeCompletionFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			prefs.edit().putBoolean("readerPaletteV1", true).putBoolean("readerFontV1", true)
				.putInt("theme", NovelTextSettings.palettes.size).putInt("fontSize", 18).putInt("lineHeight", 145)
				.putInt("margin", 6).putBoolean("fullScreenMode", true).putBoolean("verticalSeekbar", true).commit()
			val intent = Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)
			val locator: JSONObject
			ActivityScenario.launch<NovelReaderActivity>(intent).use { scenario ->
				awaitCondition { scenarioView(scenario) { it.booleanField("documentReady") } }
				scenario.onActivity { it.viewBinding.text.scrollToFraction(.45f) }
				awaitCondition { scenarioView(scenario) { it.viewBinding.text.readingFraction() > .4f } }
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("persist").apply { isAccessible = true }.invoke(activity)
				}
				awaitCondition {
					val saved = novels.store.readingLocator(book.id, 0, book.book.chapters[0].path) ?: return@awaitCondition false
					JSONObject(saved).optInt("offset") > 2_000
				}
				locator = JSONObject(requireNotNull(novels.store.readingLocator(book.id, 0, book.book.chapters[0].path)))
				assertTrue("Saved anchor has passage context", locator.optString("quote").isNotBlank())
				captureScreenshot("epub-reading-position-before-exit.png")
			}
			// A delayed legacy history write with zero progress must not defeat the durable locator.
			novels.recordHistory(book, 0, 0f, System.currentTimeMillis() + 600_000L, restore = true)
			prefs.edit().putInt("fontSize", 22).putInt("lineHeight", 175).putInt("margin", 18).commit()
			ActivityScenario.launch<NovelReaderActivity>(intent).use { scenario ->
				awaitCondition { scenarioView(scenario) { it.booleanField("documentReady") } }
				val expected = locator.optString("quote")
				val offset = locator.optInt("offset")
				val expectedY = locator.optDouble("y")
				val script = """(function(){function valid(n){return n.parentElement&&!n.parentElement.closest('#roveli-chapter-start-spacer,.kotatsu-chapter-end,script,style,noscript')}var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT),n,t='',ns=[];while(n=w.nextNode())if(valid(n)){ns.push(n);t+=n.nodeValue||''}var q=t.slice($offset,$offset+${expected.length});var at=$offset,base=0,node=null,local=0;for(var i=0;i<ns.length;i++){if(at<=base+ns[i].length){node=ns[i];local=at-base;break}base+=ns[i].length}if(!node)return 'missing';var r=document.createRange();r.setStart(node,Math.min(local,node.length));r.collapse(true);return JSON.stringify({quote:q,y:r.getBoundingClientRect().top/innerHeight,fraction:window.roveliSemanticProgress?window.roveliSemanticProgress():-1})})()"""
				val raw = readerJs(scenario, script)
				val decoded = org.json.JSONTokener("\"$raw\"").nextValue() as String
				val actual = JSONObject(decoded)
				assertEquals("Same passage restored after reflow", expected, actual.optString("quote"))
				assertTrue("Anchor restored near its prior viewport position (actual=${actual.optDouble("y")}, saved=$expectedY)", kotlin.math.abs(actual.optDouble("y") - expectedY) < .12)
				assertTrue("Stale zero history did not reset chapter progress", scenarioView(scenario) { it.viewBinding.text.readingFraction() > .25f })
				captureScreenshot("epub-reading-position-after-resume.png")
			}
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
			val edit = prefs.edit().clear()
			previous.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			edit.commit()
		}
	}

	@Test fun chapterCompletionAndImmersiveSafeAreaIgnorePublisherStyles(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Completion regression ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val prefs = context.getSharedPreferences("novel-reading", android.content.Context.MODE_PRIVATE)
		val previous = prefs.all.toMap()
		var id: String? = null
		try {
			writeCompletionFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			prefs.edit().putBoolean("readerPaletteV1", true).putBoolean("readerFontV1", true)
				.putInt("theme", NovelTextSettings.palettes.size).putInt("fontSize", 18).putInt("alignment", 1)
				.putInt("lineHeight", 155).putBoolean("bionicReading", false).putBoolean("removeExtraParagraphSpacing", false)
				.putBoolean("verticalSeekbar", true).putBoolean("fullScreenMode", true)
				.putBoolean("pageReaderDisableAnimation", true).putInt("margin", 6)
				.remove("backgroundColor").remove("textColor").commit()
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitCondition { scenarioView(scenario) { it.booleanField("documentReady") } }
				val density = context.resources.displayMetrics.density
				val cutoutTop = scenarioView(scenario) {
					ViewCompat.getRootWindowInsets(it.viewBinding.root)
						?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout())?.top ?: 0
				}
				val expectedTop = cutoutTop + (8 * density).roundToInt()
				val expectedSpacer = (expectedTop / density).roundToInt()
				fun assertSafeTop(state: String) = scenario.onActivity { activity ->
					val params = activity.viewBinding.text.layoutParams as android.widget.FrameLayout.LayoutParams
					assertEquals("Viewport top stays edge-to-edge $state", 0, params.topMargin)
					assertEquals("Viewport side stays edge-to-edge $state", 0, params.marginStart)
					val location = IntArray(2)
					activity.viewBinding.text.getLocationOnScreen(location)
					val rootLocation = IntArray(2)
					activity.viewBinding.root.getLocationOnScreen(rootLocation)
					assertEquals("WebView remains aligned with full-height reader $state", rootLocation[1], location[1])
					assertEquals("WebView fills reader height $state", activity.viewBinding.root.height, activity.viewBinding.text.height)
				}
				assertSafeTop("immersive")
				assertEquals("New chapter starts at semantic origin", 0f, scenarioView(scenario) { it.viewBinding.text.readingFraction() }, .001f)
				val openingLayout = readerJs(scenario, "(function(){var s=document.getElementById('roveli-chapter-start-spacer'),e=s.nextElementSibling;return [parseFloat(getComputedStyle(s).height),Math.round(e.getBoundingClientRect().top)].join('|')})()")
				val openingValues = openingLayout.split('|').map(String::toFloat)
				assertTrue("Spacer avoids duplicate publisher spacing", openingValues[0] <= expectedSpacer)
				assertEquals("First content starts below display cutout", expectedSpacer.toFloat(), openingValues[1], 1f)
			captureScreenshot("epub-completion-amoled-start.png")
			scenario.onActivity { it.viewBinding.text.scrollToFraction(.35f) }
			SystemClock.sleep(250)
			assertSafeTop("after scroll")
				assertTrue("Opening spacer scrolls above viewport", readerJs(scenario, "document.getElementById('roveli-chapter-start-spacer').getBoundingClientRect().bottom < 0") == "true")
				assertEquals("Spacer does not skew semantic reading progress", .35f, scenarioView(scenario) { it.viewBinding.text.readingFraction() }, .05f)
			captureScreenshot("epub-completion-amoled-scrolled.png")
			scenario.onActivity { activity ->
				NovelReaderActivity::class.java.getDeclaredMethod("showControls", Boolean::class.javaPrimitiveType)
					.apply { isAccessible = true }.invoke(activity, true)
			}
			assertSafeTop("reader controls shown")
				awaitCondition { scenarioView(scenario) { it.viewBinding.controls.isVisible } }
				SystemClock.sleep(500)
			captureScreenshot("epub-reader-controls.png")
			scenario.onActivity { activity ->
				NovelReaderActivity::class.java.getDeclaredMethod("showControls", Boolean::class.javaPrimitiveType)
					.apply { isAccessible = true }.invoke(activity, false)
			}
			assertTrue("Immersive footer returns after controls hide", scenarioView(scenario) { it.viewBinding.readingFooter.isVisible })
				awaitCondition { !scenarioView(scenario) { it.viewBinding.controls.isVisible } }
				SystemClock.sleep(500)
			captureScreenshot("epub-reader-footer-immersive.png")
				scenario.onActivity { it.viewBinding.text.scrollToFraction(1f) }
			awaitCondition { scenarioView(scenario) { it.viewBinding.text.readingFraction() > .95f } }
			assertSafeTop("at chapter end")
			val style = readerJs(scenario, """(function(){var e=document.getElementById('roveli-chapter-end'),f=document.getElementById('roveli-chapter-finished'),b=document.getElementById('roveli-next-chapter');if(!e||!f||!b)return 'missing';var s=getComputedStyle(b),t=getComputedStyle(f),r=b.getBoundingClientRect();return [getComputedStyle(e).textAlign,t.fontFamily,t.fontSize,t.textAlign,s.display,s.fontFamily,s.fontSize,s.textAlign,s.textDecoration,s.borderTopLeftRadius,s.borderTopWidth,s.backgroundColor,s.color,Math.round(r.height),getComputedStyle(document.querySelector('p')).fontSize].join('|')})()""")
			assertTrue("Completion styles stay isolated from aggressive EPUB rules: $style", style.contains("center|sans-serif|16px|center|flex|sans-serif|16px|center|none solid rgb(0, 0, 0)|999px|0px|rgb(204, 204, 204)|rgb(0, 0, 0)|"))
			assertTrue("Live reader typography remains applied to paragraphs", style.endsWith("|18px"))
			captureScreenshot("epub-completion-amoled-button.png")
			for (theme in 1..NovelTextSettings.palettes.size) {
				scenario.onActivity { activity ->
					prefs.edit().putInt("theme", theme).commit()
					NovelReaderActivity::class.java.getDeclaredMethod("applyReaderAppearance")
						.apply { isAccessible = true }.invoke(activity)
					NovelReaderActivity::class.java.getDeclaredMethod("applyReaderCssLive", Float::class.javaPrimitiveType, Map::class.java)
						.apply { isAccessible = true }.invoke(activity, activity.viewBinding.text.readingFraction(), emptyMap<String, Int>())
				}
				val visibleButton = readerJs(scenario, "getComputedStyle(document.getElementById('roveli-next-chapter')).backgroundColor")
				assertFalse("Completion button remains themed for palette $theme", visibleButton.contains("rgba(0, 0, 0, 0)"))
			}
			prefs.edit().putInt("theme", 3).commit()
			scenario.onActivity { activity ->
				NovelReaderActivity::class.java.getDeclaredMethod("applyReaderAppearance")
					.apply { isAccessible = true }.invoke(activity)
				NovelReaderActivity::class.java.getDeclaredMethod("applyReaderCssLive", Float::class.javaPrimitiveType, Map::class.java)
					.apply { isAccessible = true }.invoke(activity, activity.viewBinding.text.readingFraction(), emptyMap<String, Int>())
			}
			captureScreenshot("epub-completion-sepia.png")
			assertSafeTop("sepia theme")
			clickCompletionNext(scenario, expectedChapter = 1)
			assertEquals("Short heading-only chapter has a next action", "true", readerJs(scenario, "!!document.getElementById('roveli-next-chapter')"))
			captureScreenshot("epub-completion-short-chapter.png")
			clickCompletionNext(scenario, expectedChapter = 2)
			assertEquals("Image-only chapter still has an image", "1", readerJs(scenario, "document.images.length"))
			clickCompletionNext(scenario, expectedChapter = 3)
			assertEquals("Final chapter has no broken next action", "false", readerJs(scenario, "!!document.getElementById('roveli-next-chapter')"))
			assertTrue("Final chapter completion label is present", readerJs(scenario, "document.getElementById('roveli-chapter-finished').textContent").contains("Book completed"))
			assertSafeTop("final chapter")
			}
		}
		finally {
			id?.let(novels.store::delete)
			fixture.delete()
			val edit = prefs.edit().clear()
			previous.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			edit.commit()
		}
	}

	@Test fun inlineChapterSearchHighlightsNavigatesAndStaysInCurrentChapter(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Inline search ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val prefs = context.getSharedPreferences("novel-reading", android.content.Context.MODE_PRIVATE)
		val previous = prefs.all.toMap()
		var id: String? = null
		try {
			writeSearchFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			prefs.edit().putBoolean("readerPaletteV1", true).putBoolean("readerFontV1", true)
				.putInt("theme", 2).remove("backgroundColor").remove("textColor")
				.putBoolean("verticalSeekbar", true).putBoolean("fullScreenMode", false).commit()
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitCondition { var ready = false; scenario.onActivity { ready = it.booleanField("documentReady") }; ready }
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("showControls", Boolean::class.javaPrimitiveType)
						.apply { isAccessible = true }.invoke(activity, true)
				}
				SystemClock.sleep(250)
				captureScreenshot("epub-chapter-search-normal.png")
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("openChapterSearch").apply { isAccessible = true }.invoke(activity)
				}
				awaitCondition { scenarioView(scenario) { it.viewBinding.chapterSearch.isVisible } }
				awaitCondition { scenarioView(scenario) { it.viewBinding.searchQuery.hasFocus() } }
				SystemClock.sleep(250)
				captureScreenshot("epub-chapter-search-empty.png")
				scenario.onActivity { activity ->
					assertFalse("Search mode hides the vertical seekbar", activity.viewBinding.chapterScroll.isVisible)
					assertFalse("Search mode hides bottom controls", activity.viewBinding.readerActions.isVisible)
					activity.viewBinding.searchQuery.setText("c")
					activity.viewBinding.searchQuery.setText("cat")
				}
				awaitCondition { scenarioView(scenario) { it.viewBinding.searchCounter.text == "1/3" } }
				SystemClock.sleep(900)
				val visibleLatch = CountDownLatch(1)
				var activeVisible = false
				scenario.onActivity { activity ->
					activity.viewBinding.text.evaluateJavascript("(function(){var m=document.querySelector('mark.roveli-search-match-active'),r=m&&m.getBoundingClientRect();return !!r&&r.top>=0&&r.bottom<=innerHeight})()") {
						activeVisible = it == "true"; visibleLatch.countDown()
					}
				}
				assertTrue("Active search match should scroll into the keyboard-adjusted viewport", visibleLatch.await(5, TimeUnit.SECONDS) && activeVisible)
				captureScreenshot("epub-chapter-search-results.png")
				val matchCount = CountDownLatch(1)
				var domMatches = -1
				scenario.onActivity { activity ->
					activity.viewBinding.text.evaluateJavascript("new Set(Array.from(document.querySelectorAll('mark.roveli-search-match')).map(x=>x.dataset.match)).size") {
						domMatches = it?.toIntOrNull() ?: -1
						matchCount.countDown()
					}
				}
				assertTrue("Highlighting result timed out", matchCount.await(5, TimeUnit.SECONDS))
				assertEquals("Substrings inside words count as matches", 3, domMatches)
				prefs.edit().putInt("theme", NovelTextSettings.palettes.size).commit()
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("applyReaderAppearance")
						.apply { isAccessible = true }.invoke(activity)
					NovelReaderActivity::class.java.getDeclaredMethod("applyReaderCssLive", Float::class.javaPrimitiveType, Map::class.java)
						.apply { isAccessible = true }.invoke(activity, activity.viewBinding.text.readingFraction(), emptyMap<String, Int>())
				}
				SystemClock.sleep(500)
				val amoledHighlightLatch = CountDownLatch(1)
				var amoledHighlight = ""
				scenario.onActivity { activity ->
					activity.viewBinding.text.evaluateJavascript("JSON.stringify((function(){var m=document.querySelector('mark.roveli-search-match-active');return {background:m&&getComputedStyle(m).backgroundColor,color:m&&getComputedStyle(m).color}})())") {
						amoledHighlight = it.orEmpty(); amoledHighlightLatch.countDown()
					}
				}
				assertTrue("AMOLED search highlight style inspection timed out", amoledHighlightLatch.await(5, TimeUnit.SECONDS))
				assertTrue("Active highlight remains visible in AMOLED theme: $amoledHighlight", amoledHighlight.contains("rgb(255, 179, 0)"))
				captureScreenshot("epub-chapter-search-amoled.png")
				prefs.edit().putInt("theme", 2).commit()
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("applyReaderAppearance")
						.apply { isAccessible = true }.invoke(activity)
					NovelReaderActivity::class.java.getDeclaredMethod("applyReaderCssLive", Float::class.javaPrimitiveType, Map::class.java)
						.apply { isAccessible = true }.invoke(activity, activity.viewBinding.text.readingFraction(), emptyMap<String, Int>())
				}
				SystemClock.sleep(500)
				scenario.onActivity { it.viewBinding.searchNext.performClick() }
				awaitCondition { scenarioView(scenario) { it.viewBinding.searchCounter.text == "2/3" } }
				SystemClock.sleep(700)
				captureScreenshot("epub-chapter-search-next.png")
				scenario.onActivity { it.viewBinding.searchPrevious.performClick() }
				awaitCondition { scenarioView(scenario) { it.viewBinding.searchCounter.text == "1/3" } }
				scenario.onActivity { it.viewBinding.searchQuery.setText("multi word phrase") }
				awaitCondition { scenarioView(scenario) { it.viewBinding.searchCounter.text == "1/1" } }
				val phraseLatch = CountDownLatch(1)
				var phraseGroups = -1
				scenario.onActivity { activity ->
					activity.viewBinding.text.evaluateJavascript("new Set(Array.from(document.querySelectorAll('mark.roveli-search-match')).map(x=>x.dataset.match)).size") {
						phraseGroups = it?.toIntOrNull() ?: -1
						phraseLatch.countDown()
					}
				}
				assertTrue("Formatted phrase search timed out", phraseLatch.await(5, TimeUnit.SECONDS))
				assertEquals("Phrase spanning inline markup is one result", 1, phraseGroups)
				scenario.onActivity { it.viewBinding.searchQuery.setText("not-in-this-chapter") }
				awaitCondition { scenarioView(scenario) { it.viewBinding.searchCounter.text == "0/0" } }
				assertFalse("No-match navigation is disabled", scenarioView(scenario) { it.viewBinding.searchNext.isEnabled })
				captureScreenshot("epub-chapter-search-no-results.png")
				scenario.onActivity { it.viewBinding.searchClear.performClick() }
				awaitCondition { scenarioView(scenario) { it.viewBinding.searchQuery.text.isNullOrEmpty() && it.viewBinding.searchCounter.text == "0/0" } }
				assertFalse("Clear hides itself when the query is empty", scenarioView(scenario) { it.viewBinding.searchClear.isVisible })
				scenario.onActivity { it.viewBinding.searchQuery.setText("not-in-this-chapter") }
				awaitCondition { scenarioView(scenario) { it.viewBinding.searchCounter.text == "0/0" } }
				for (theme in 1..NovelTextSettings.palettes.size) {
					scenario.onActivity { activity ->
						prefs.edit().putInt("theme", theme).commit()
						NovelReaderActivity::class.java.getDeclaredMethod("applyReaderAppearance")
							.apply { isAccessible = true }.invoke(activity)
						val expected = if (NovelTextSettings.isAmoled(prefs)) android.graphics.Color.WHITE
							else android.graphics.Color.parseColor(NovelTextSettings.colors(prefs, dark = false).second)
						assertEquals("Inline search follows palette $theme", expected, activity.viewBinding.searchQuery.currentTextColor)
					}
				}
				prefs.edit().putInt("theme", 2).commit()
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("applyReaderAppearance")
						.apply { isAccessible = true }.invoke(activity)
				}
				InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
				awaitCondition { scenarioView(scenario) { it.booleanField("searchMode") } }
				assertEquals("Keyboard back keeps the query available", "not-in-this-chapter", scenarioView(scenario) { it.viewBinding.searchQuery.text.toString() })
				InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
				awaitCondition { !scenarioView(scenario) { it.booleanField("searchMode") } }
				scenario.onActivity { activity ->
					assertFalse(activity.viewBinding.chapterSearch.isVisible)
					assertTrue(activity.viewBinding.readerActions.isVisible)
					assertTrue(activity.viewBinding.chapterScroll.isVisible)
					assertEquals("Search never navigates to the other chapter", 0, activity.intField("chapter"))
					assertTrue("Closing search keeps the reading location", activity.viewBinding.text.readingFraction() > .2f)
				}
				SystemClock.sleep(250)
				captureScreenshot("epub-chapter-search-restored.png")
			}
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
			val edit = prefs.edit().clear()
			previous.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			edit.commit()
		}
	}

	@Test fun readerNextLoadsSpineItemAndPersistsEndPosition() = runBlocking {
		hiltRule.inject()
		val title = "Reader handoff ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		var id: String? = null
		try {
			writeFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			val intent = Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)
			ActivityScenario.launch<NovelReaderActivity>(intent).use { scenario ->
				awaitCondition {
					var ready = false
					scenario.onActivity { activity -> ready = activity.booleanField("documentReady") }
					ready
				}
				// A late first frame can undo a scroll made within milliseconds of loading. The reader allows 350 ms for it.
				SystemClock.sleep(400)
				scenario.onActivity { activity ->
					activity.viewBinding.text.scrollToFraction(.95f)
					NovelReaderActivity::class.java.getDeclaredMethod("updateProgress")
						.apply { isAccessible = true }.invoke(activity)
				}
				awaitCondition { novels.store.lastPosition(book.id, 0) > .8f }
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("move", Int::class.javaPrimitiveType)
						.apply { isAccessible = true }.invoke(activity, 1)
				}
				awaitCondition {
					var reachedNext = false
					scenario.onActivity { activity ->
						reachedNext = activity.viewBinding.toolbar.subtitle == "Epilogue" && activity.booleanField("documentReady")
					}
					reachedNext
				}
				scenario.onActivity { activity -> assertEquals(1, activity.intField("chapter")) }
			}
			assertTrue(novels.store.lastPosition(book.id, 0) > .8f)
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
		}
	}


	@Test fun highlightsStayOnTheirTextAndSurviveSearchAndReopening(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Highlights ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		var id: String? = null
		try {
			writeCompletionFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			val intent = Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)
			var marked = ""
			ActivityScenario.launch<NovelReaderActivity>(intent).use { scenario ->
				awaitCondition { scenarioView(scenario) { it.booleanField("marksReady") } }
				val selected = javascript(scenario, "(function(){var p=document.querySelector('p');var r=document.createRange();r.selectNodeContents(p);var s=getSelection();s.removeAllRanges();s.addRange(r);return p.textContent.replace(/\\s+/g,' ').trim()})()")
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("onSelectionAction", Int::class.javaPrimitiveType)
						.apply { isAccessible = true }.invoke(activity, R.id.novel_action_highlight)
				}
				awaitCondition { novels.store.highlights(book.id).size == 1 }
				marked = novels.store.highlights(book.id).single().text
				assertEquals(org.json.JSONTokener(selected).nextValue(), marked)
				javascript(scenario, "window.roveliChapterSearch.search(${org.json.JSONObject.quote(marked.take(3))})")
				assertEquals("Search keeps the highlight in place", marked, paintedHighlight(scenario))
				javascript(scenario, "window.roveliChapterSearch.clear()")
				assertEquals("Closing search keeps the highlight in place", marked, paintedHighlight(scenario))
			}
			ActivityScenario.launch<NovelReaderActivity>(intent).use { scenario ->
				awaitCondition { scenarioView(scenario) { it.booleanField("marksReady") } }
				assertEquals("Reopening shows the highlight", marked, paintedHighlight(scenario))
			}
			val backup = novels.store.backupPreferences(book.id)
			novels.store.deleteHighlight(book.id, novels.store.highlights(book.id).single().id)
			novels.store.restorePreferences(book.id, backup)
			assertEquals("A backup brings highlights back", marked, novels.store.highlights(book.id).single().text)
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
		}
	}

	@Test fun losingThePageRendererReopensTheBookAtTheSamePlace(): Unit = runBlocking {
		org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 26)
		hiltRule.inject()
		val title = "Renderer regression ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		var id: String? = null
		try {
			writeCompletionFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitCondition { scenarioView(scenario) { it.booleanField("documentReady") } }
				// The page settles on its saved place first, which would undo an earlier jump.
				SystemClock.sleep(1_000)
				scenario.onActivity { it.viewBinding.text.scrollToFraction(.4f) }
				SystemClock.sleep(500)
				val (before, place) = scenarioView(scenario) { it.viewBinding.text to it.viewBinding.text.readingFraction() }
				assertEquals("Jumped into the chapter", .4f, place, .05f)
				scenario.onActivity { it.viewBinding.text.loadUrl("chrome://crash") }
				awaitCondition { scenarioView(scenario) { it.viewBinding.text !== before && it.booleanField("documentReady") } }
				SystemClock.sleep(1_000)
				assertEquals("Reopened at the same place", place, scenarioView(scenario) { it.viewBinding.text.readingFraction() }, .02f)
			}
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
		}
	}

	@Test fun deeplyNestedPagesDoNotOverflowTheStack() {
		val file = File(context.cacheDir, "nested-${System.nanoTime()}.epub")
		try {
			ZipOutputStream(file.outputStream()).use { zip ->
				fun write(path: String, content: String) {
					zip.putNextEntry(ZipEntry(path)); zip.write(content.toByteArray()); zip.closeEntry()
				}
				write("META-INF/container.xml", """<container><rootfiles><rootfile full-path="b.opf"/></rootfiles></container>""")
				write("b.opf", """<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>Nested</dc:title></metadata>
					<manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>""")
				write("a.xhtml", "<html><head><title>x</title></head><body>${"<div>".repeat(6000)}Story${"</div>".repeat(6000)}</body></html>")
			}
			val error = runCatching { java.util.zip.ZipFile(file).use(EpubParser::parse) }.exceptionOrNull()
			assertTrue("Unexpected $error", error == null || error is Exception)
		} finally {
			file.delete()
		}
	}

	@Test fun jumpsTurnToTheRightPageInPagedMode(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Paged jumps ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val prefs = context.getSharedPreferences("novel-reading", android.content.Context.MODE_PRIVATE)
		val wasPaged = prefs.getBoolean("pageReader", false)
		var id: String? = null
		try {
			prefs.edit().putBoolean("pageReader", true).commit()
			writeCompletionFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitCondition { scenarioView(scenario) { it.booleanField("marksReady") } }
				SystemClock.sleep(500)
				fun isOnPage(paragraph: Int) = javascript(
					scenario,
					"(function(){var r=document.querySelectorAll('p')[$paragraph].getClientRects()[0];return document.body.scrollLeft>0&&r.left>=0&&r.left<innerWidth})()",
				) == "true"
				assertFalse("The far paragraph starts on another page", isOnPage(60))
				javascript(
					scenario,
					"(function(){var p=Array.from(document.querySelectorAll('p')).map(function(p){return p.textContent});roveliMarks.setParagraphs(p);roveliMarks.speak(60,true)})()",
				)
				awaitCondition { isOnPage(60) }
				// Back and the saved position rely on the view seeing the page's own scrolling.
				awaitCondition { scenarioView(scenario) { it.viewBinding.text.scrollX > 0 } }
				javascript(scenario, "document.body.scrollLeft=0;window.roveliChapterSearch.search('paragraph 71.')")
				awaitCondition { isOnPage(70) }
			}
		} finally {
			prefs.edit().putBoolean("pageReader", wasPaged).commit()
			id?.let(novels.store::delete)
			fixture.delete()
		}
	}

	private fun javascript(scenario: ActivityScenario<NovelReaderActivity>, script: String): String {
		val done = java.util.concurrent.CountDownLatch(1)
		var value = ""
		scenario.onActivity { it.viewBinding.text.evaluateJavascript(script) { result -> value = result; done.countDown() } }
		assertTrue("Page script finished", done.await(5, java.util.concurrent.TimeUnit.SECONDS))
		return value
	}

	private fun paintedHighlight(scenario: ActivityScenario<NovelReaderActivity>): Any? = org.json.JSONTokener(
		javascript(scenario, "(function(){var h=CSS.highlights.get('roveli-yellow');return h?Array.from(h)[0].toString().replace(/\\s+/g,' ').trim():''})()"),
	).nextValue()

	@Test fun sleepTimerKeepsItsFirstDeadlineAcrossParagraphs(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Sleep timer ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		var id: String? = null
		try {
			writeShortFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitCondition { scenarioView(scenario) { it.booleanField("documentReady") } }
				scenario.onActivity { activity ->
					val player = activity.speech
					val state = NovelSpeechPlayer::class.java.getDeclaredField("mutableState").apply { isAccessible = true }
						.get(player) as kotlinx.coroutines.flow.MutableStateFlow<NovelSpeechPlayer.State?>
					val deadline = NovelSpeechPlayer::class.java.getDeclaredField("sleepDeadline").apply { isAccessible = true }
					val schedule = NovelSpeechPlayer::class.java.getDeclaredMethod("scheduleSleep").apply { isAccessible = true }
					state.value = NovelSpeechPlayer.State(book, 0, listOf("One", "Two"), 0, isPlaying = true, isPrivate = true)
					player.setSleepTimer(10)
					val first = player.sleepDeadline
					assertTrue("Speech sets a deadline", first > SystemClock.elapsedRealtime())
					SystemClock.sleep(50)
					schedule.invoke(player)
					assertEquals("The next paragraph keeps it", first, player.sleepDeadline)
					// Move the deadline into the past, as if the time ran out during a paragraph.
					deadline.setLong(player, SystemClock.elapsedRealtime() - 1L)
					schedule.invoke(player)
				}
				awaitCondition { scenarioView(scenario) { it.speech.sleepMinutes == 0 && it.speech.state.value?.isPlaying == false } }
				scenario.onActivity { it.speech.stop() }
			}
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
		}
	}

	@Test fun verticalSeekbarDisablesOnShortChapter(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Short seekbar ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val prefs = context.getSharedPreferences("novel-reading", android.content.Context.MODE_PRIVATE)
		val previous = prefs.all.toMap()
		var id: String? = null
		try {
			writeShortFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			prefs.edit().putBoolean("verticalSeekbar", true).putBoolean("fullScreenMode", false).commit()
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitCondition { var ready = false; scenario.onActivity { ready = it.booleanField("documentReady") }; ready }
				awaitCondition { var disabled = false; scenario.onActivity { disabled = !it.viewBinding.chapterScroll.isEnabled }; disabled }
				scenario.onActivity { activity ->
					assertEquals(0f, activity.viewBinding.text.readingFraction(), .001f)
					activity.viewBinding.text.scrollToFraction(.8f)
					assertEquals("Short content stays at origin", 0f, activity.viewBinding.text.readingFraction(), .001f)
				}
			}
		} finally {
			id?.let(novels.store::delete); fixture.delete()
			val edit = prefs.edit().clear()
			previous.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			edit.commit()
		}
	}

	@Test fun readerSettingsSheetShowsThreeTabsAndPersistsControls(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Reader settings ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		var id: String? = null
		try {
			writeFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			val intent = Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)
			ActivityScenario.launch<NovelReaderActivity>(intent).use { scenario ->
				awaitCondition {
					var ready = false
					scenario.onActivity { activity -> ready = activity.booleanField("documentReady") }
					ready
				}
				scenario.onActivity { activity ->
					val prefs = activity.getSharedPreferences("settings-sheet-test", android.content.Context.MODE_PRIVATE)
					prefs.edit().clear().putInt("fontSize", 18).apply()
					val dialog = NovelReaderSettingsSheet(activity, prefs, {}, {}).show()
					val content = dialog.window!!.decorView
					fun find(view: View, description: String): View? {
						if (view.contentDescription == description) return view
						if (view is android.view.ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i), description)?.let { return it }
						return null
					}
					fun text(view: View, value: String): View? {
						if (view is android.widget.TextView && view.text.toString() == value) return view
						if (view is android.view.ViewGroup) for (i in 0 until view.childCount) text(view.getChildAt(i), value)?.let { return it }
						return null
					}
					assertTrue("Reader tab must be visible initially", find(content, "Text size") is NovelDiscreteSlider)
					assertEquals("Page must stay undimmed so changes are visible", 0f, dialog.window!!.attributes.dimAmount, 0f)
					assertTrue("Automatic colors must be marked when no palette is chosen", find(content, "Auto theme, selected") != null)
					find(content, "Sepia theme")!!.performClick()
					assertEquals("Palette must persist", 3, prefs.getInt("theme", -1))
					assertTrue("Chosen palette must be marked", find(content, "Sepia theme, selected") != null)
					find(content, "Auto theme")!!.performClick()
					assertEquals("Automatic colors must be restorable", 0, prefs.getInt("theme", -1))
					val size = find(content, "Text size") as NovelDiscreteSlider
						size.value = 20
					assertEquals(20, size.value)
					assertEquals("LNReader text size must have 39 discrete stops", 39, (size.maximum - size.minimum) / size.interval + 1)
					val lineHeight = find(content, "Line height") as NovelDiscreteSlider
					assertEquals("LNReader line height has eight stops from 1.3× to 2.0×", 8, (lineHeight.maximum - lineHeight.minimum) / lineHeight.interval + 1)
					assertEquals("Legacy 1.55× value normalizes to nearest supported tick", 160, lineHeight.value)
					assertEquals(160, prefs.getInt("lineHeight", 0))
					val padding = find(content, "Padding") as NovelDiscreteSlider
					assertEquals("Padding has 26 stops from 0 to 50px by 2px", 26, (padding.maximum - padding.minimum) / padding.interval + 1)
					listOf("Left" to 0, "Center" to 1, "Justify" to 2, "Right" to 3).forEach { (label, value) ->
						val option = find(content, "Align $label${if (prefs.getInt("alignment", 0) == value) ", selected" else ""}")
							?: find(content, "Align $label")!!
						option.performClick()
						assertEquals("Alignment option must persist", value, prefs.getInt("alignment", -1))
					}
					assertEquals("Slider preview must not persist each drag frame", 18, prefs.getInt("fontSize", 0))
					val general = find(content, "General tab")!!
					(general.parent as View).performClick()
					assertTrue("General settings must be visible", text(content, "Fullscreen") != null)
					val bionic = find(content, "Bionic reading")!!
					(bionic.parent.parent as View).performClick()
					assertTrue("Bionic preference must persist", prefs.getBoolean("bionicReading", false))
					val tts = find(content, "TTS tab")!!
					(tts.parent as View).performClick()
					assertTrue("TTS tab must be available", text(content, "Enable TTS") != null)
					dialog.onBackPressed()
					assertFalse("Back should dismiss the sheet", dialog.isShowing)
					prefs.edit().clear().apply()
				}
			}
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
		}
	}

	@Test fun readerAppliesAmoledTypographyAndPaddingToConflictingEpubMarkup(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Reader computed styles ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val prefs = context.getSharedPreferences("novel-reading", android.content.Context.MODE_PRIVATE)
		val previous = prefs.all.toMap()
		var id: String? = null
		try {
			writeFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			prefs.edit().putBoolean("readerPaletteV1", true).putBoolean("readerFontV1", true)
				.putInt("theme", 6).putInt("font", 1).putInt("fontSize", 28).putInt("lineHeight", 200)
				.putInt("margin", 36).putInt("alignment", 2).putBoolean("pageReader", false)
				.putBoolean("verticalSeekbar", true)
				.putBoolean("fullScreenMode", false).commit()
			val cssWithSeekbar = NovelTextSettings.css(prefs, dark = false)
			prefs.edit().putBoolean("verticalSeekbar", false).commit()
			val cssWithoutSeekbar = NovelTextSettings.css(prefs, dark = false)
			assertEquals("Seekbar preference must not change EPUB CSS or viewport width", cssWithSeekbar, cssWithoutSeekbar)
			prefs.edit().putBoolean("verticalSeekbar", true).commit()
			val intent = Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)
			ActivityScenario.launch<NovelReaderActivity>(intent).use { scenario ->
				awaitCondition {
					var ready = false
					scenario.onActivity { activity -> ready = activity.booleanField("documentReady") }
					ready
				}
				fun computed(): String {
					val latch = CountDownLatch(1)
					var result = ""
					scenario.onActivity { activity ->
						activity.viewBinding.text.evaluateJavascript("JSON.stringify((function(){try{var b=document.body,p=document.querySelector('p'),d=document.querySelector('div'),s=getComputedStyle(p||d||b),bs=getComputedStyle(b);return {html:getComputedStyle(document.documentElement).backgroundColor,body:b&&bs.backgroundColor,color:s.color,size:s.fontSize,line:s.lineHeight,lineRatio:(parseFloat(s.lineHeight)/parseFloat(s.fontSize)).toFixed(1),padding:bs.paddingLeft,paddingRight:bs.paddingRight,align:s.textAlign,font:s.fontFamily,href:location.href,ready:document.readyState,text:b&&b.innerText.slice(0,40)};}catch(e){return {error:String(e),href:location.href,ready:document.readyState,html:document.documentElement&&document.documentElement.outerHTML.slice(0,400)};}})())") {
							result = it.orEmpty(); latch.countDown()
						}
					}
					assertTrue("Computed styles query timed out", latch.await(5, TimeUnit.SECONDS))
					return result
				}
				fun assertComputedStyles(json: String) {
					assertTrue("AMOLED html background missing: $json", json.contains("\\\"html\\\":\\\"rgb(0, 0, 0)\\\""))
					assertTrue("AMOLED body background missing: $json", json.contains("\\\"body\\\":\\\"rgb(0, 0, 0)\\\""))
					assertTrue("Font size not applied: $json", json.contains("\\\"size\\\":\\\"28px\\\""))
					assertTrue("Line height not applied: $json", json.contains("\\\"line\\\":\\\"56px\\\""))
					assertTrue("Padding not applied: $json", json.contains("\\\"padding\\\":\\\"36px\\\""))
					assertTrue("Reader side margins must stay symmetric: $json", json.contains("\\\"paddingRight\\\":\\\"36px\\\""))
					assertTrue("Seekbar must not affect EPUB width: $json", json.contains("\\\"paddingRight\\\":\\\"36px\\\""))
					assertTrue("Alignment not applied: $json", json.contains("\\\"align\\\":\\\"justify\\\""))
					assertTrue("Lora font not applied: $json", json.lowercase().contains("lora"))
				}
				assertComputedStyles(computed())
				captureScreenshot("epub-amoled-lora.png")
				scenario.onActivity { activity ->
					val apply = NovelReaderActivity::class.java.getDeclaredMethod("applyReaderCssLive", Float::class.javaPrimitiveType, Map::class.java)
						.apply { isAccessible = true }
					apply.invoke(activity, .2f, mapOf("fontSize" to 12, "lineHeight" to 130, "margin" to 0))
				}
				SystemClock.sleep(350)
				val minimum = computed()
				assertTrue("Minimum text size not rendered: $minimum", minimum.contains("\\\"size\\\":\\\"12px\\\""))
				assertTrue("Minimum line-height not rendered: $minimum", minimum.contains("\\\"lineRatio\\\":\\\"1.3\\\""))
				assertTrue("Minimum padding not rendered: $minimum", minimum.contains("\\\"padding\\\":\\\"0px\\\""))
				captureScreenshot("epub-padding-0.png")
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("applyReaderCssLive", Float::class.javaPrimitiveType, Map::class.java)
						.apply { isAccessible = true }.invoke(activity, .2f, mapOf("margin" to 6))
				}
				SystemClock.sleep(350)
				assertTrue("6px setting must render equally on each side: ${computed()}", computed().contains("\\\"paddingRight\\\":\\\"6px\\\""))
				captureScreenshot("epub-padding-6.png")
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("applyReaderCssLive", Float::class.javaPrimitiveType, Map::class.java)
						.apply { isAccessible = true }.invoke(activity, .2f, mapOf("fontSize" to 50, "lineHeight" to 200, "margin" to 50))
				}
				SystemClock.sleep(350)
				val maximum = computed()
				assertTrue("Maximum text size not rendered: $maximum", maximum.contains("\\\"size\\\":\\\"50px\\\""))
				assertTrue("Maximum line-height not rendered: $maximum", maximum.contains("\\\"line\\\":\\\"100px\\\""))
				assertTrue("Maximum padding not rendered: $maximum", maximum.contains("\\\"padding\\\":\\\"50px\\\""))
				captureScreenshot("epub-padding-50.png")
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("applyReaderCssLive", Float::class.javaPrimitiveType, Map::class.java)
						.apply { isAccessible = true }.invoke(activity, .2f, mapOf("fontSize" to 28, "lineHeight" to 150, "margin" to 24))
				}
				SystemClock.sleep(350)
				captureScreenshot("epub-line-height-1-5x-padding-24.png")
				prefs.edit().putInt("font", 2).commit()
				scenario.onActivity { activity ->
					val apply = NovelReaderActivity::class.java.getDeclaredMethod("applyReaderCssLive", Float::class.javaPrimitiveType, Map::class.java)
						.apply { isAccessible = true }
					apply.invoke(activity, .2f, emptyMap<String, Int>())
				}
				SystemClock.sleep(350)
				val nunito = computed()
				assertTrue("Nunito font selection failed: $nunito", nunito.lowercase().contains("nunito"))
				captureScreenshot("epub-font-nunito.png")
				var settingsDialog: android.app.Dialog? = null
				scenario.onActivity { activity -> settingsDialog = NovelReaderSettingsSheet(activity, prefs, {}, {}).show() }
				SystemClock.sleep(600)
				captureScreenshot("epub-reader-settings-sheet.png")
				scenario.onActivity { activity ->
					val dialog = settingsDialog!!
					val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)!!
					assertTrue("Reader sheet must leave the page visible above it", sheet.height <= activity.resources.displayMetrics.heightPixels * .55f)
					android.util.Log.i("ReaderSheetMeasure", "Reader=${sheet.height}px")
					val generalTab = dialog.window!!.decorView.findDescription("General tab")!!
					(generalTab.parent as View).performClick()
				}
				SystemClock.sleep(500)
				captureScreenshot("epub-settings-general.png")
				scenario.onActivity { activity ->
					val sheet = settingsDialog!!.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)!!
					android.util.Log.i("ReaderSheetMeasure", "General=${sheet.height}px")
				}
				scenario.onActivity { (settingsDialog!!.window!!.decorView.findDescription("TTS tab")!!.parent as View).performClick() }
				SystemClock.sleep(500)
				captureScreenshot("epub-settings-tts.png")
				scenario.onActivity { activity ->
					val sheet = settingsDialog!!.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)!!
					android.util.Log.i("ReaderSheetMeasure", "TTS=${sheet.height}px screen=${activity.resources.displayMetrics.heightPixels}px")
				}
				scenario.onActivity { activity ->
					settingsDialog?.dismiss()
					prefs.edit().putInt("font", 1).commit()
					val apply = NovelReaderActivity::class.java.getDeclaredMethod("applyReaderCssLive", Float::class.javaPrimitiveType, Map::class.java)
						.apply { isAccessible = true }
					apply.invoke(activity, .2f, emptyMap<String, Int>())
				}
				SystemClock.sleep(350)
				scenario.onActivity { activity ->
					activity.viewBinding.text.scrollToFraction(.4f)
					NovelReaderActivity::class.java.getDeclaredMethod("persist")
						.apply { isAccessible = true }.invoke(activity)
				}
				scenario.onActivity { activity ->
					val apply = NovelReaderActivity::class.java.getDeclaredMethod("applyReaderCssLive", Float::class.javaPrimitiveType, Map::class.java)
						.apply { isAccessible = true }
					apply.invoke(activity, .4f, mapOf("fontSize" to 30, "lineHeight" to 180, "margin" to 24))
				}
				SystemClock.sleep(350)
				val resized = computed()
				assertTrue("Live font size failed: $resized", resized.contains("\\\"size\\\":\\\"30px\\\""))
				assertTrue("Live line height failed: $resized", resized.contains("\\\"line\\\":\\\"54px\\\""))
				assertTrue("Live padding failed: $resized", resized.contains("\\\"padding\\\":\\\"24px\\\""))
				awaitCondition { novels.store.lastPosition(book.id, 0) > .05f }
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("move", Int::class.javaPrimitiveType)
						.apply { isAccessible = true }.invoke(activity, 1)
				}
				awaitCondition {
					var next = false
					scenario.onActivity { activity -> next = activity.intField("chapter") == 1 && activity.booleanField("documentReady") }
					next
				}
				assertComputedStyles(computed())
			}
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
			val edit = prefs.edit().clear()
			previous.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value)
				is Int -> edit.putInt(key, value)
				is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value)
				is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			edit.commit()
		}
	}

	@Test fun structuredEpubKeepsSymmetricPaddingAndCutoutViewport(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Structured EPUB ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val prefs = context.getSharedPreferences("novel-reading", android.content.Context.MODE_PRIVATE)
		val previous = prefs.all.toMap()
		var id: String? = null
		try {
			writeStructuredFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			prefs.edit().putBoolean("readerPaletteV1", true).putBoolean("readerFontV1", true)
				.putInt("theme", NovelTextSettings.palettes.size).putInt("margin", 6)
				.putBoolean("verticalSeekbar", true).putBoolean("fullScreenMode", true).commit()
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitCondition { var ready = false; scenario.onActivity { ready = it.booleanField("documentReady") }; ready }
				val measured = CountDownLatch(1)
				var result = ""
				scenario.onActivity { activity ->
					assertTrue(NovelTextSettings.isAmoled(prefs))
					activity.viewBinding.text.evaluateJavascript("JSON.stringify((function(){var s=getComputedStyle(document.body);return {left:s.paddingLeft,right:s.paddingRight,width:document.body.clientWidth}})())") {
						result = it ?: ""; measured.countDown()
					}
					assertEquals(activity.viewBinding.root.width, activity.viewBinding.text.width)
				}
				assertTrue("Computed WebView styles must return", measured.await(5, TimeUnit.SECONDS))
				assertTrue("6px left EPUB margin expected: $result", result.contains("\\\"left\\\":\\\"6px\\\""))
				assertTrue("6px right EPUB margin expected: $result", result.contains("\\\"right\\\":\\\"6px\\\""))
				SystemClock.sleep(300)
				captureScreenshot("epub-structured-layout.png")
			}
		} finally {
			id?.let(novels.store::delete); fixture.delete()
			val edit = prefs.edit().clear()
			previous.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			edit.commit()
		}
	}

	@Test fun amoledChromeAndSeekbarFollowReaderControls(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Reader control visibility ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val prefs = context.getSharedPreferences("novel-reading", android.content.Context.MODE_PRIVATE)
		val previous = prefs.all.toMap()
		var id: String? = null
		var viewportWidth = 0
		try {
			writeFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			prefs.edit().putBoolean("readerPaletteV1", true).putBoolean("readerFontV1", true)
				.putInt("theme", NovelTextSettings.palettes.size).putInt("margin", 20)
				.putBoolean("verticalSeekbar", true).putBoolean("fullScreenMode", true)
				.putBoolean("pageReaderDisableAnimation", true).commit()
			val intent = Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)
			ActivityScenario.launch<NovelReaderActivity>(intent).use { scenario ->
				awaitCondition {
					var ready = false
					scenario.onActivity { ready = it.booleanField("documentReady") }
					ready
				}
				scenario.onActivity { activity ->
					val show = NovelReaderActivity::class.java.getDeclaredMethod("showControls", Boolean::class.javaPrimitiveType)
						.apply { isAccessible = true }
					show.invoke(activity, false)
					val rootLocation = IntArray(2)
					activity.viewBinding.root.getLocationOnScreen(rootLocation)
					assertEquals("Reader root must start at the physical screen top", 0, rootLocation[1])
					assertEquals("WebView must fill the reader root height", activity.viewBinding.root.height, activity.viewBinding.text.height)
					assertEquals("Reader root must not retain top inset padding", 0, activity.viewBinding.root.paddingTop)
					if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
						val cutout = activity.window.decorView.rootWindowInsets?.displayCutout
						val hasCutoutInset = cutout != null && (cutout.safeInsetTop > 0 || cutout.safeInsetBottom > 0 || cutout.safeInsetLeft > 0 || cutout.safeInsetRight > 0)
						assertTrue("A simulated camera cutout must be active", hasCutoutInset)
					}
					if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
						val screenBounds = activity.windowManager.currentWindowMetrics.bounds
						assertEquals("Reader viewport must span full display width", screenBounds.width(), activity.viewBinding.root.width)
						assertEquals("Reader viewport must span full display height", screenBounds.height(), activity.viewBinding.root.height)
					}
					if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
						assertEquals(android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
							activity.window.attributes.layoutInDisplayCutoutMode)
					} else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
						assertEquals(android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
							activity.window.attributes.layoutInDisplayCutoutMode)
					}
					assertEquals("Immersive mode hides toolbar gradients", View.GONE, activity.viewBinding.topChromeScrim.visibility)
					assertEquals("Immersive mode hides toolbar gradients", View.GONE, activity.viewBinding.bottomChromeScrim.visibility)
					activity.viewBinding.chapterScroll.fraction = .47f
					viewportWidth = activity.viewBinding.text.width
					val scrubber = activity.viewBinding.chapterScroll
					assertTrue("Scrubber overlay should occupy half the viewport", scrubber.height <= activity.viewBinding.root.height / 2 + 1)
					show.invoke(activity, true)
					assertEquals("Seekbar overlay must not resize EPUB viewport", viewportWidth, activity.viewBinding.text.width)
					assertEquals(View.VISIBLE, activity.viewBinding.controls.visibility)
					assertEquals(View.VISIBLE, activity.viewBinding.readerActions.visibility)
					assertEquals(View.GONE, activity.viewBinding.readingFooter.visibility)
					assertEquals(View.VISIBLE, activity.viewBinding.chapterScroll.visibility)
					assertEquals(.47f, activity.viewBinding.chapterScroll.fraction, .001f)
					val updateSeekbar = NovelReaderActivity::class.java.getDeclaredMethod("updateSeekbarVisibility", android.content.SharedPreferences::class.java)
						.apply { isAccessible = true }
					prefs.edit().putBoolean("verticalSeekbar", false).commit()
					updateSeekbar.invoke(activity, prefs)
					assertEquals("Disabled preference hides seekbar", View.GONE, activity.viewBinding.chapterScroll.visibility)
					assertEquals(viewportWidth, activity.viewBinding.text.width)
					prefs.edit().putBoolean("verticalSeekbar", true).commit()
					updateSeekbar.invoke(activity, prefs)
					assertEquals("Enabled preference shows seekbar with controls", View.VISIBLE, activity.viewBinding.chapterScroll.visibility)
					assertEquals(viewportWidth, activity.viewBinding.text.width)
					assertEquals(android.graphics.Color.WHITE, activity.intField("chromeInk"))
					assertEquals("AMOLED footer indicators stay full-bright white", android.graphics.Color.WHITE, activity.viewBinding.bookProgress.currentTextColor)
					assertEquals(android.graphics.Color.WHITE, activity.viewBinding.battery.currentTextColor)
					assertEquals(android.graphics.Color.WHITE, activity.viewBinding.clock.currentTextColor)
					assertTrue("Bottom gradient must sit above EPUB and below footer", activity.viewBinding.root.indexOfChild(activity.viewBinding.text) < activity.viewBinding.root.indexOfChild(activity.viewBinding.bottomChromeScrim) && activity.viewBinding.root.indexOfChild(activity.viewBinding.bottomChromeScrim) < activity.viewBinding.root.indexOfChild(activity.viewBinding.readingFooter))
					assertTrue("Top gradient must sit above EPUB and below controls", activity.viewBinding.root.indexOfChild(activity.viewBinding.text) < activity.viewBinding.root.indexOfChild(activity.viewBinding.topChromeScrim) && activity.viewBinding.root.indexOfChild(activity.viewBinding.topChromeScrim) < activity.viewBinding.root.indexOfChild(activity.viewBinding.controls))
					assertEquals(View.VISIBLE, activity.viewBinding.topChromeScrim.visibility)
					assertEquals(View.VISIBLE, activity.viewBinding.bottomChromeScrim.visibility)
					assertEquals(0, (activity.viewBinding.topChromeScrim.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin)
					assertEquals(0, (activity.viewBinding.bottomChromeScrim.layoutParams as android.widget.FrameLayout.LayoutParams).bottomMargin)
					assertEquals(android.graphics.Color.TRANSPARENT, (activity.viewBinding.toolbar.background as android.graphics.drawable.ColorDrawable).color)
					assertEquals(android.graphics.Color.TRANSPARENT, (activity.viewBinding.readerActions.background as android.graphics.drawable.ColorDrawable).color)
				}
				awaitCondition {
					var laidOut = false
					scenario.onActivity { laidOut = it.viewBinding.text.readingRange() > 0 }
					laidOut
				}
				scenario.onActivity { activity ->
					activity.viewBinding.text.scrollToFraction(.65f)
					activity.viewBinding.chapterScroll.fraction = .65f
					NovelReaderActivity::class.java.getDeclaredMethod("updateProgress")
						.apply { isAccessible = true }.invoke(activity)
				}
				awaitCondition {
					var reachedPosition = false
					scenario.onActivity { reachedPosition = it.viewBinding.text.readingFraction() >= .63f }
					reachedPosition
				}
				SystemClock.sleep(500)
				captureScreenshot("epub-amoled-controls-visible.png")
				scenario.onActivity { activity ->
					val show = NovelReaderActivity::class.java.getDeclaredMethod("showControls", Boolean::class.javaPrimitiveType)
						.apply { isAccessible = true }
					show.invoke(activity, false)
					assertEquals(View.GONE, activity.viewBinding.chapterScroll.visibility)
					assertEquals("Hiding seekbar must not resize EPUB viewport", viewportWidth, activity.viewBinding.text.width)
					assertEquals(.65f, activity.viewBinding.text.readingFraction(), .02f)
					assertEquals("Seekbar tracks chapter-local WebView progress", .65f, activity.viewBinding.chapterScroll.fraction, .02f)
					assertEquals(View.GONE, activity.viewBinding.chapterScroll.visibility)
				}
				SystemClock.sleep(3_500)
				captureScreenshot("epub-amoled-immersive.png")
				scenario.onActivity { activity ->
					val show = NovelReaderActivity::class.java.getDeclaredMethod("showControls", Boolean::class.javaPrimitiveType)
						.apply { isAccessible = true }
					show.invoke(activity, true)
					assertEquals(.65f, activity.viewBinding.text.readingFraction(), .02f)
				}
				SystemClock.sleep(500)
				captureScreenshot("epub-amoled-controls-restored.png")
				scenario.onActivity { activity ->
					val show = NovelReaderActivity::class.java.getDeclaredMethod("showControls", Boolean::class.javaPrimitiveType)
						.apply { isAccessible = true }
					show.invoke(activity, false)
					assertEquals("Toggle must preserve the same reading position", .65f, activity.viewBinding.text.readingFraction(), .02f)
					val appearance = NovelReaderActivity::class.java.getDeclaredMethod("applyReaderAppearance")
						.apply { isAccessible = true }
					for (theme in listOf(6, 5, 2, 6)) {
						prefs.edit().putInt("theme", theme).commit()
						appearance.invoke(activity)
						val paletteBackground = android.graphics.Color.parseColor(NovelTextSettings.palettes[theme - 1].background)
						assertEquals("Top gradient follows selected reading background", paletteBackground,
							(activity.viewBinding.topChromeScrim.background as android.graphics.drawable.GradientDrawable).colors?.first())
						assertEquals("Bottom gradient follows selected reading background", paletteBackground,
							(activity.viewBinding.bottomChromeScrim.background as android.graphics.drawable.GradientDrawable).colors?.first())
						for (iteration in 0..2) {
							show.invoke(activity, true)
							show.invoke(activity, false)
							assertEquals("Footer visible after repeated immersive toggle", View.VISIBLE, activity.viewBinding.readingFooter.visibility)
							assertEquals("Footer alpha resets after toolbar animation", 1f, activity.viewBinding.readingFooter.alpha)
							val expectedInk = if (theme == NovelTextSettings.palettes.size) android.graphics.Color.WHITE
								else android.graphics.Color.parseColor(NovelTextSettings.palettes[theme - 1].foreground)
							assertEquals("Footer has opaque theme-correct foreground", expectedInk, activity.viewBinding.battery.currentTextColor)
						}
					}
					prefs.edit().putInt("theme", NovelTextSettings.palettes.size).commit()
					appearance.invoke(activity)
					prefs.edit().putBoolean("pageReaderDisableAnimation", false).commit()
					show.invoke(activity, true)
					assertEquals(View.VISIBLE, activity.viewBinding.chapterScroll.visibility)
					assertEquals("Showing seekbar must not resize EPUB viewport", viewportWidth, activity.viewBinding.text.width)
					show.invoke(activity, false)
				}
				SystemClock.sleep(250)
				scenario.onActivity { activity ->
					assertEquals(View.GONE, activity.viewBinding.controls.visibility)
					assertEquals("Footer remains fully opaque in immersive mode", 1f, activity.viewBinding.readingFooter.alpha)
					assertEquals(View.VISIBLE, activity.viewBinding.readingFooter.visibility)
					assertEquals("Toolbar gradients disappear in immersive mode", View.GONE, activity.viewBinding.topChromeScrim.visibility)
					assertEquals("Toolbar gradients disappear in immersive mode", View.GONE, activity.viewBinding.bottomChromeScrim.visibility)
					assertEquals(View.GONE, activity.viewBinding.chapterScroll.visibility)
					prefs.edit().putBoolean("pageReaderDisableAnimation", true).commit()
					NovelReaderActivity::class.java.getDeclaredMethod("move", Int::class.javaPrimitiveType)
						.apply { isAccessible = true }.invoke(activity, 1)
				}
				awaitCondition {
					var ready = false
					scenario.onActivity { ready = it.intField("chapter") == 1 && it.booleanField("documentReady") }
					ready
				}
				scenario.onActivity { activity ->
					val show = NovelReaderActivity::class.java.getDeclaredMethod("showControls", Boolean::class.javaPrimitiveType)
						.apply { isAccessible = true }
					show.invoke(activity, true)
					assertEquals(View.VISIBLE, activity.viewBinding.chapterScroll.visibility)
					prefs.edit().putBoolean("verticalSeekbar", false).commit()
					NovelReaderActivity::class.java.getDeclaredMethod("applyReaderAppearance")
						.apply { isAccessible = true }.invoke(activity)
					assertEquals(View.GONE, activity.viewBinding.chapterScroll.visibility)
					val showControls = NovelReaderActivity::class.java.getDeclaredMethod("showControls", Boolean::class.javaPrimitiveType)
						.apply { isAccessible = true }
					showControls.invoke(activity, false)
					assertEquals(View.GONE, activity.viewBinding.chapterScroll.visibility)
				}
			}
			ActivityScenario.launch<NovelReaderActivity>(intent).use { reopened ->
				awaitCondition {
					var ready = false
					reopened.onActivity { ready = it.booleanField("documentReady") }
					ready
				}
				reopened.onActivity { activity ->
					assertTrue(NovelTextSettings.isAmoled(prefs))
					assertEquals(View.GONE, activity.viewBinding.chapterScroll.visibility)
				}
			}
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
			val edit = prefs.edit().clear()
			previous.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value)
				is Int -> edit.putInt(key, value)
				is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value)
				is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			edit.commit()
		}
	}

	@Test fun verticalSeekbarDragAndTrackTapMoveWebViewAndStayInSync(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Seekbar gesture ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val prefs = context.getSharedPreferences("novel-reading", android.content.Context.MODE_PRIVATE)
		val previous = prefs.all.toMap()
		var id: String? = null
		try {
			writeFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			prefs.edit().putBoolean("verticalSeekbar", true).putBoolean("fullScreenMode", true)
				.putBoolean("pageReader", false).putBoolean("pageReaderDisableAnimation", true).commit()
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitCondition { var ready = false; scenario.onActivity { ready = it.booleanField("documentReady") }; ready }
				scenario.onActivity { it.viewBinding.text.onCenterTap?.invoke() }
				awaitCondition { var shown = false; scenario.onActivity { shown = it.viewBinding.chapterScroll.isShown }; shown }
				for ((fraction, screenshot) in listOf(
					0f to "epub-seekbar-beginning.png",
					.5f to "epub-seekbar-middle.png",
					1f to "epub-seekbar-end.png",
				)) {
					scenario.onActivity { activity ->
						activity.viewBinding.text.scrollToFraction(fraction)
						activity.viewBinding.chapterScroll.fraction = fraction
					}
					SystemClock.sleep(250)
					captureScreenshot(screenshot)
				}
				scenario.onActivity { activity ->
					val top = activity.viewBinding.chapterScroll.top
					val metrics = intArrayOf(activity.viewBinding.text.height, activity.viewBinding.text.readingRange())
					assertTrue("Long chapter fixture must scroll", metrics[1] > metrics[0])
					activity.viewBinding.text.scrollToFraction(.47f)
					activity.viewBinding.chapterScroll.fraction = .47f
					assertTrue("Toolbar and chapter seekbar are laid out", top >= 0)
				}
				SystemClock.sleep(300)
				captureScreenshot("epub-controls-and-seekbar.png")
				val scrubber = scenarioView(scenario) { it.viewBinding.chapterScroll }
				val viewScreen = IntArray(2)
				scrubber.getLocationOnScreen(viewScreen)
				val x = viewScreen[0] + scrubber.width / 2f
				val trackInset = scrubber.height * .125f
				val top = viewScreen[1] + trackInset
				val bottom = viewScreen[1] + scrubber.height - trackInset
				val inject = InstrumentationRegistry.getInstrumentation().uiAutomation::injectInputEvent
				for (fraction in listOf(.25f, .50f, .75f, 1f, .75f, .50f, .25f)) {
					val eventTime = SystemClock.uptimeMillis()
					val down = android.view.MotionEvent.obtain(eventTime, eventTime, android.view.MotionEvent.ACTION_DOWN, x, top, 0)
					assertTrue("Seekbar must accept ACTION_DOWN", inject(down, true)); down.recycle()
					val target = top + (bottom - top) * fraction
					val move = android.view.MotionEvent.obtain(eventTime, eventTime + 100, android.view.MotionEvent.ACTION_MOVE, x, target, 0)
					assertTrue("Seekbar must accept ACTION_MOVE", inject(move, true)); move.recycle()
					val up = android.view.MotionEvent.obtain(eventTime, eventTime + 140, android.view.MotionEvent.ACTION_UP, x, target, 0)
					assertTrue("Seekbar must accept ACTION_UP", inject(up, true)); up.recycle()
					SystemClock.sleep(120)
					scenario.onActivity { activity ->
						val actual = activity.viewBinding.text.readingFraction()
						assertEquals("WebView must reach dragged position $fraction", fraction, actual, .04f)
						assertEquals("Seekbar must track WebView after drag", actual, activity.viewBinding.chapterScroll.fraction, .02f)
						assertEquals("Control visibility must not resize WebView", activity.viewBinding.root.height, activity.viewBinding.text.height)
					}
				}
			// Track tap must seek too; input lands at 40% of the control.
				val tapTime = SystemClock.uptimeMillis()
				val tapY = top + (bottom - top) * .4f
				val tapDown = android.view.MotionEvent.obtain(tapTime, tapTime, android.view.MotionEvent.ACTION_DOWN, x, tapY, 0)
				inject(tapDown, true); tapDown.recycle()
				val tapUp = android.view.MotionEvent.obtain(tapTime, tapTime + 80, android.view.MotionEvent.ACTION_UP, x, tapY, 0)
				inject(tapUp, true); tapUp.recycle()
				SystemClock.sleep(150)
				scenario.onActivity { activity -> assertEquals(.4f, activity.viewBinding.text.readingFraction(), .04f) }
				captureScreenshot("epub-seekbar-drag-40-percent.png")
				scenario.onActivity { activity -> activity.viewBinding.text.scrollToFraction(.62f) }
				awaitCondition {
					var synced = false
					scenario.onActivity { synced = kotlin.math.abs(it.viewBinding.chapterScroll.fraction - .62f) < .03f }
					synced
				}
				scenario.onActivity { activity ->
					activity.viewBinding.chapterScroll.fraction = .62f
					activity.viewBinding.text.pagedReading = true
					activity.viewBinding.text.scrollToFraction(.75f)
					activity.viewBinding.chapterScroll.isEnabled = false
					activity.viewBinding.text.pagedReading = false
					activity.viewBinding.chapterScroll.isEnabled = true
					activity.viewBinding.text.scrollToFraction(.9f)
					activity.viewBinding.chapterScroll.fraction = .9f
					activity.viewBinding.text.setBackgroundColor(android.graphics.Color.BLACK)
				}
			}
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
			val edit = prefs.edit().clear()
			previous.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			edit.commit()
		}
	}

	@Test fun lineGuideUsesRenderedTextGeometryAndRestoresItsSettings(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Line guide regression ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val prefs = context.getSharedPreferences("novel-reading", android.content.Context.MODE_PRIVATE)
		val previous = prefs.all.toMap()
		var id: String? = null
		try {
			writeCompletionFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			prefs.edit().putBoolean("readerPaletteV1", true).putBoolean("readerFontV1", true)
				.putInt("theme", NovelTextSettings.palettes.size).remove("lineGuideEnabled")
				.putInt("lineGuideDim", 75).putInt("lineGuideLines", 1).putBoolean("lineGuideFollow", false)
				.putBoolean("fullScreenMode", true).commit()
			assertFalse("Line Guide defaults to disabled", prefs.getBoolean("lineGuideEnabled", false))
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitCondition { scenarioView(scenario) { it.booleanField("documentReady") } }
				captureScreenshot("epub-line-guide-disabled.png")
				scenario.onActivity { it.viewBinding.readerSettings.performClick() }
				awaitCondition { accessibilityNode("General") != null }
				clickAccessibilityText("General")
				awaitCondition { accessibilityNode("Dim text outside the selected reading line") != null }
				clickAccessibilityText("Auto-scroll")
				awaitCondition { accessibilityNode("Auto-scroll") != null && accessibilityNode("Text size") == null }
				clickAccessibilityText("Paged reading (Experimental)")
				awaitCondition { accessibilityNode("Paged reading (Experimental)") != null && accessibilityNode("Text size") == null }
				clickAccessibilityText("Paged reading (Experimental)")
				awaitCondition { accessibilityNode("Paged reading (Experimental)") != null && accessibilityNode("Text size") == null }
				clickAccessibilityText("Dim text outside the selected reading line")
				awaitCondition { prefs.getBoolean("lineGuideEnabled", false) }
				awaitCondition { accessibilityNode("Dim text outside the selected reading line") != null && accessibilityNode("Text size") == null }
				awaitCondition {
					val raw = readerJs(scenario, "window.roveliLineGuide&&window.roveliLineGuide.geometry()")
					runCatching { JSONObject(org.json.JSONTokener("\"$raw\"").nextValue() as String).optJSONObject("region") != null }.getOrDefault(false)
				}
				clickAccessibilityText("Dim text outside the selected reading line")
				awaitCondition { !prefs.getBoolean("lineGuideEnabled", true) }
				clickAccessibilityText("Dim text outside the selected reading line")
				awaitCondition { prefs.getBoolean("lineGuideEnabled", false) }
				awaitCondition {
					val raw = readerJs(scenario, "window.roveliLineGuide&&window.roveliLineGuide.geometry()")
					runCatching { JSONObject(org.json.JSONTokener("\"$raw\"").nextValue() as String).optJSONObject("region") != null }.getOrDefault(false)
				}
				InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
				awaitCondition { accessibilityNode("Follow reading position") == null }
				readerJs(scenario, "window.roveliLineGuide.configure(true,75,1,true,'#000000');window.roveliLineGuide.diagnostics(true); 'ok'")
				fun geometry(): JSONObject {
					val raw = readerJs(scenario, "window.roveliLineGuide.geometry()")
					return JSONObject(org.json.JSONTokener("\"$raw\"").nextValue() as String)
				}
				val single = geometry()
				val firstRegion = requireNotNull(single.optJSONObject("region"))
				assertTrue("Single guide follows an actual DOM text line", firstRegion.optDouble("lineBottom") > firstRegion.optDouble("lineTop"))
				assertEquals(1, single.optInt("lines"))
				fun visibleOffsets(value: JSONObject): List<Int> {
					val array = requireNotNull(value.optJSONArray("visibleLineOffsets"))
					return List(array.length()) { array.getInt(it) }
				}
				fun focusedIndex(value: JSONObject): Int {
					val offset = value.optInt("offset", -1)
					return visibleOffsets(value).indexOfLast { it <= offset }
				}
				fun tapReader(xCss: Float, yCss: Float) {
					scenario.onActivity { activity ->
						val density = context.resources.displayMetrics.density
						val x = xCss * density
						val y = yCss * density
						val time = SystemClock.uptimeMillis()
						val down = android.view.MotionEvent.obtain(time, time, android.view.MotionEvent.ACTION_DOWN, x, y, 0)
							.apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }
						assertTrue("Reader accepts tap down", activity.viewBinding.text.dispatchTouchEvent(down)); down.recycle()
						val up = android.view.MotionEvent.obtain(time, time + 80, android.view.MotionEvent.ACTION_UP, x, y, 0)
							.apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }
						assertTrue("Reader accepts tap up", activity.viewBinding.text.dispatchTouchEvent(up)); up.recycle()
					}
				}
				val bridgeTapResults = java.util.concurrent.CopyOnWriteArrayList<String>()
				scenario.onActivity { activity ->
					val original = activity.viewBinding.text.onLineGuideTap
					activity.viewBinding.text.onLineGuideTap = { result ->
						bridgeTapResults += result
						original?.invoke(result)
					}
				}
				fun controlsVisible(scenario: ActivityScenario<NovelReaderActivity>): Boolean =
					scenarioView(scenario) { it.booleanField("controlsVisible") }
				fun focusedTapY(value: JSONObject): Float {
					val region = requireNotNull(value.optJSONObject("region"))
					return ((region.optDouble("top") + region.optDouble("bottom")) / 2).toFloat()
				}
				scenario.onActivity { activity ->
					activity.viewBinding.text.lineGuideEnabled = false
					NovelReaderActivity::class.java.getDeclaredMethod("showControls", Boolean::class.javaPrimitiveType)
						.apply { isAccessible = true }.invoke(activity, true)
				}
				val disabledGuideOffset = geometry().optInt("offset")
				tapReader(2f, focusedTapY(geometry()))
				awaitCondition { !controlsVisible(scenario) }
				SystemClock.sleep(300)
				tapReader(2f, focusedTapY(geometry()))
				awaitCondition { controlsVisible(scenario) }
				SystemClock.sleep(300)
				assertEquals("Original immersive tap remains when Line Guide is disabled", disabledGuideOffset, geometry().optInt("offset"))
				scenario.onActivity { it.viewBinding.text.lineGuideEnabled = true }
				val initialOffsets = visibleOffsets(single)
				val initialIndex = focusedIndex(single)
				assertTrue("Focused line has visible neighbors", initialIndex > 0 && initialIndex < initialOffsets.lastIndex)
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("showControls", Boolean::class.javaPrimitiveType)
						.apply { isAccessible = true }.invoke(activity, true)
				}
				assertTrue("Reader controls start visible", controlsVisible(scenario))
				for (lineCount in 1..3) {
					readerJs(scenario, "window.roveliLineGuide.configure(true,75,$lineCount,false,'#000000'); 'ok'")
					val beforeFocusedTap = geometry().optInt("offset")
					tapReader(2f, focusedTapY(geometry()))
					awaitCondition { !controlsVisible(scenario) }
					awaitCondition {
						scenarioView(scenario) { activity ->
							activity.viewBinding.controls.visibility == View.GONE
						}
					}
					SystemClock.sleep(300)
					awaitCondition { geometry().optInt("offset") == beforeFocusedTap }
					assertEquals("Immersive tap preserves focused semantic line", beforeFocusedTap, geometry().optInt("offset"))
					if (lineCount == 1) captureScreenshot("line-guide-controls-hidden-immersive.png")
					tapReader(2f, focusedTapY(geometry()))
					awaitCondition { controlsVisible(scenario) }
					awaitCondition {
						scenarioView(scenario) { activity ->
							activity.viewBinding.controls.isVisible
						}
					}
					SystemClock.sleep(300)
					awaitCondition { geometry().optInt("offset") == beforeFocusedTap }
					assertEquals("Controls return without moving guide", beforeFocusedTap, geometry().optInt("offset"))
				}
				captureScreenshot("line-guide-controls-visible.png")
				val firstVisibleLine = requireNotNull(single.optJSONArray("visibleLineRects")).optJSONObject(0)
				val farAboveY = (((requireNotNull(firstVisibleLine).optDouble("center") + firstRegion.optDouble("top")) / 2).toFloat())
				val beforeAboveTap = bridgeTapResults.size
				tapReader(2f, farAboveY)
				awaitCondition { geometry().optInt("offset") == initialOffsets[initialIndex - 1] }
				awaitCondition { bridgeTapResults.size > beforeAboveTap }
				assertEquals("Native bridge classifies above tap as a successful move", "moved", bridgeTapResults.last())
				var navigated = geometry()
				assertEquals(initialOffsets[initialIndex - 1], navigated.optInt("offset"))
				val lastVisibleLine = requireNotNull(single.optJSONArray("visibleLineRects")).optJSONObject(initialOffsets.lastIndex)
				val farBelowY = requireNotNull(lastVisibleLine).optDouble("center").toFloat()
				tapReader(2f, farBelowY)
				awaitCondition { geometry().optInt("offset") == initialOffsets[initialIndex] }
				navigated = geometry()
				val inside = requireNotNull(navigated.optJSONObject("region"))
				assertEquals("Tap inside focused region does not move", "focused", readerJs(scenario, "window.roveliLineGuide.navigateAt(0,${(inside.optDouble("top") + inside.optDouble("bottom")) / 2})"))
				assertEquals(initialOffsets[initialIndex], geometry().optInt("offset"))
				val beforeFarBelow = geometry()
				assertEquals("Tap far below in horizontal margin advances one line", "moved", readerJs(scenario, "window.roveliLineGuide.navigateAt(innerWidth-1,innerHeight-1)"))
				navigated = geometry()
				assertEquals(focusedIndex(beforeFarBelow) + 1, focusedIndex(navigated))
				val justAbove = requireNotNull(navigated.optJSONObject("region")).optDouble("top") - 1
				assertEquals("Tap immediately above advances exactly one rendered line", "moved", readerJs(scenario, "window.roveliLineGuide.navigateAt(innerWidth-1,$justAbove)"))
				assertEquals(initialOffsets[initialIndex], geometry().optInt("offset"))
				val beforeReturnBelow = geometry()
				val returnBelow = requireNotNull(geometry().optJSONObject("region")).optDouble("bottom") + 1
				assertEquals("One tap below returns one line", "moved", readerJs(scenario, "window.roveliLineGuide.navigateAt(0,$returnBelow)"))
				navigated = geometry()
				assertEquals(focusedIndex(beforeReturnBelow) + 1, focusedIndex(navigated))
				val beforeNextFarBelow = navigated
				assertEquals("Tap far below in horizontal margin advances exactly one line", "moved", readerJs(scenario, "window.roveliLineGuide.navigateAt(0,innerHeight-1)"))
				assertEquals(focusedIndex(beforeNextFarBelow) + 1, focusedIndex(geometry()))
				var rapidExpected = geometry().optInt("offset")
				repeat(3) {
					val before = geometry()
					val index = focusedIndex(before)
					val offsets = visibleOffsets(before)
					assertTrue("Repeated down tap has visible next line", index >= 0 && index < offsets.lastIndex)
					rapidExpected = offsets[index + 1]
					val region = requireNotNull(before.optJSONObject("region"))
					val resultCount = bridgeTapResults.size
					tapReader(2f, (region.optDouble("bottom") + 2).toFloat())
					awaitCondition { bridgeTapResults.size > resultCount && geometry().optInt("offset") == rapidExpected }
					SystemClock.sleep(180)
					assertEquals("Down tap remains on requested line after passive frame", rapidExpected, geometry().optInt("offset"))
					assertEquals("Down tap reaches native callback", "moved", bridgeTapResults.last())
				}
				repeat(3) {
					val before = geometry()
					val index = focusedIndex(before)
					val offsets = visibleOffsets(before)
					assertTrue("Repeated up tap has visible previous line", index > 0)
					rapidExpected = offsets[index - 1]
					val region = requireNotNull(before.optJSONObject("region"))
					val resultCount = bridgeTapResults.size
					tapReader(2f, (region.optDouble("top") - 2).toFloat())
					awaitCondition { bridgeTapResults.size > resultCount && geometry().optInt("offset") == rapidExpected }
					SystemClock.sleep(180)
					assertEquals("Up tap remains on requested line after passive frame", rapidExpected, geometry().optInt("offset"))
					assertEquals("Up tap reaches native callback", "moved", bridgeTapResults.last())
				}
				val diagnosticRaw = readerJs(scenario, "window.roveliLineGuide.diagnosticFrames()")
				val diagnosticFrames = org.json.JSONArray(org.json.JSONTokener("\"$diagnosticRaw\"").nextValue() as String)
				val successfulTaps = (0 until diagnosticFrames.length()).map { diagnosticFrames.getJSONObject(it) }.filter { it.optString("type") == "tap" && it.optString("result") == "moved" }
				assertTrue("Diagnostics include successful explicit downward navigation", successfulTaps.any { it.optInt("requestedDirection") == 1 && it.optInt("target") != it.optInt("p") })
				assertTrue("Diagnostics include successful explicit upward navigation", successfulTaps.any { it.optInt("requestedDirection") == -1 && it.optInt("target") != it.optInt("p") })
				android.util.Log.i("LineGuideNavigationTrace", "native=${bridgeTapResults.joinToString(",")};explicit=${successfulTaps.joinToString(",") { "${it.optInt("requestedDirection")}:${it.optInt("p")}->${it.optInt("target")}:${it.optString("result")}" }}")
				readerJs(scenario, "window.roveliLineGuide.diagnostics(false); 'ok'")
				captureScreenshot("line-guide-repeated-bidirectional-navigation.png")
				captureScreenshot("epub-line-guide-dark-single.png")
				readerJs(scenario, "window.roveliLineGuide.configure(true,75,3,true,'#000000'); 'ok'")
				val triple = geometry()
				val tripleRegion = requireNotNull(triple.optJSONObject("region"))
				assertEquals(3, triple.optInt("lines"))
				assertTrue("Three-line guide includes neighboring rendered lines", tripleRegion.optDouble("bottom") - tripleRegion.optDouble("top") >= firstRegion.optDouble("bottom") - firstRegion.optDouble("top"))
				val tripleOffsets = visibleOffsets(triple)
				val tripleIndex = focusedIndex(triple)
				assertTrue("Three-line guide has a following line", tripleIndex >= 0 && tripleIndex < tripleOffsets.lastIndex)
				assertEquals("Multi-line guide advances by one line, not three", "moved", readerJs(scenario, "window.roveliLineGuide.navigateAt(0,innerHeight-1)"))
				assertEquals(tripleOffsets[tripleIndex + 1], geometry().optInt("offset"))
				var multiBefore = geometry()
				var multiIndex = focusedIndex(multiBefore)
				var multiOffsets = visibleOffsets(multiBefore)
				var multiRegion = requireNotNull(multiBefore.optJSONObject("region"))
				var multiResultCount = bridgeTapResults.size
				tapReader(2f, (multiRegion.optDouble("bottom") + 2).toFloat())
				awaitCondition { bridgeTapResults.size > multiResultCount && geometry().optInt("offset") == multiOffsets[multiIndex + 1] }
				assertEquals("Three-line actual down tap advances exactly one line", multiOffsets[multiIndex + 1], geometry().optInt("offset"))
				multiBefore = geometry()
				multiIndex = focusedIndex(multiBefore)
				multiOffsets = visibleOffsets(multiBefore)
				multiRegion = requireNotNull(multiBefore.optJSONObject("region"))
				multiResultCount = bridgeTapResults.size
				tapReader(2f, (multiRegion.optDouble("top") - 2).toFloat())
				awaitCondition { bridgeTapResults.size > multiResultCount && geometry().optInt("offset") == multiOffsets[multiIndex - 1] }
				assertEquals("Three-line actual up tap retreats exactly one line", multiOffsets[multiIndex - 1], geometry().optInt("offset"))
				readerJs(scenario, "window.roveliLineGuide.configure(true,75,2,true,'#000000'); 'ok'")
				multiBefore = geometry()
				multiIndex = focusedIndex(multiBefore)
				multiOffsets = visibleOffsets(multiBefore)
				multiRegion = requireNotNull(multiBefore.optJSONObject("region"))
				multiResultCount = bridgeTapResults.size
				tapReader(2f, (multiRegion.optDouble("bottom") + 2).toFloat())
				awaitCondition { bridgeTapResults.size > multiResultCount && geometry().optInt("offset") == multiOffsets[multiIndex + 1] }
				assertEquals("Two-line actual down tap advances exactly one line", multiOffsets[multiIndex + 1], geometry().optInt("offset"))
				multiBefore = geometry()
				multiIndex = focusedIndex(multiBefore)
				multiOffsets = visibleOffsets(multiBefore)
				multiRegion = requireNotNull(multiBefore.optJSONObject("region"))
				multiResultCount = bridgeTapResults.size
				tapReader(2f, (multiRegion.optDouble("top") - 2).toFloat())
				awaitCondition { bridgeTapResults.size > multiResultCount && geometry().optInt("offset") == multiOffsets[multiIndex - 1] }
				assertEquals("Two-line actual up tap retreats exactly one line", multiOffsets[multiIndex - 1], geometry().optInt("offset"))
				scenario.onActivity { it.viewBinding.text.scrollToFraction(.5f) }
				awaitCondition { scenarioView(scenario) { it.viewBinding.text.readingFraction() in .45f..55f } }
				readerJs(scenario, "window.roveliLineGuide.configure(true,75,1,true,'#000000',false);window.roveliLineGuide.refresh();'ok'")
				val lineRects = requireNotNull(geometry().optJSONArray("visibleLineRects"))
				assertTrue("Long fixture exposes visible text lines", lineRects.length() > 2)
				val bottomLine = requireNotNull(lineRects.optJSONObject(lineRects.length() - 1))
				val bottomVisibleCenter = bottomLine.optDouble("center")
				val bottomVisibleX = bottomLine.optDouble("left") + 1
				assertEquals("Last safe viewport line can anchor guide", "true", readerJs(scenario, "window.roveliLineGuide.selectAt($bottomVisibleX,$bottomVisibleCenter)"))
				val boundaryAnchor = geometry().optInt("offset")
				val scrollBeforeNavigation = readerJs(scenario, "String(scrollY)").toDouble().roundToInt()
				val boundaryResult = readerJs(scenario, "window.roveliLineGuide.navigateAt(0,innerHeight-1)")
				assertEquals("Boundary tap starts smooth viewport advance; scroll=${readerJs(scenario, "(function(){var s=document.scrollingElement||document.documentElement||document.body;return [scrollY,s.scrollHeight,s.clientHeight].join(',')})()")}", "scrolling", boundaryResult)
				repeat(3) { readerJs(scenario, "window.roveliLineGuide.navigateAt(0,innerHeight-1)") }
				awaitCondition { readerJs(scenario, "String(window.roveliLineGuide.isNavigating())") == "false" }
				val afterBoundaryNavigation = geometry()
				assertTrue("Repeated taps advance sequentially across viewport", afterBoundaryNavigation.optInt("offset") > boundaryAnchor)
				assertTrue("Boundary navigation scrolls within current chapter", readerJs(scenario, "String(scrollY)").toDouble().roundToInt() > scrollBeforeNavigation)
				val visibleAfterScroll = requireNotNull(afterBoundaryNavigation.optJSONObject("region"))
				assertTrue("Focused line remains visible after auto-scroll", visibleAfterScroll.optDouble("top") >= 0 && visibleAfterScroll.optDouble("bottom") <= readerJs(scenario, "String(innerHeight)").toDouble())
				captureScreenshot("epub-line-guide-dark-three-lines.png")
				readerJs(scenario, "window.roveliLineGuide.configure(true,35,2,true,'#000000'); 'ok'")
				val double = geometry()
				assertEquals(35, double.optInt("dim"))
				assertEquals(2, double.optInt("lines"))
				assertTrue("Dimming masks stay outside active text region", double.optString("topMask").endsWith("px") && double.optString("bottomMask").endsWith("px"))
				val target = readerJs(scenario, "(function(){var g=JSON.parse(window.roveliLineGuide.geometry()),b=g.visibleLineRects[0];return String(window.roveliLineGuide.selectAt(b.left+1,b.center))})()")
				assertEquals("Tapping valid text selects a rendered line", "true", target)
				val currentGuideRaw = readerJs(scenario, "window.roveliLineGuide.getAnchor()")
				val currentGuide = JSONObject(org.json.JSONTokener("\"$currentGuideRaw\"").nextValue() as String)
				val savedGuideOffset = currentGuide.optInt("offset")
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod("saveLineGuideAnchor")
						.apply { isAccessible = true }.invoke(activity)
				}
				awaitCondition { novels.store.lineGuideLocator(book.id, 0, book.book.chapters[0].path) == savedGuideOffset }
				assertEquals("Guide semantic offset persists per chapter", savedGuideOffset, prefs.getInt("${book.id}.0.lineGuide", -1))
				captureScreenshot("epub-line-guide-tap-selection.png")
				val generation = scenarioView(scenario) { it.intField("documentGeneration") }
				scenario.onActivity { activity ->
					NovelReaderActivity::class.java.getDeclaredMethod(
						"load", Int::class.javaPrimitiveType, Float::class.javaObjectType, String::class.java, Boolean::class.javaPrimitiveType,
					).apply { isAccessible = true }.invoke(activity, 0, null, null, false)
				}
				awaitCondition { scenarioView(scenario) { it.intField("documentGeneration") > generation && it.booleanField("documentReady") } }
				awaitCondition {
					val raw = readerJs(scenario, "window.roveliLineGuide&&window.roveliLineGuide.getAnchor()")
					runCatching { JSONObject(org.json.JSONTokener("\"$raw\"").nextValue() as String).optInt("offset") == savedGuideOffset }.getOrDefault(false)
				}
				val restoredRaw = readerJs(scenario, "window.roveliLineGuide.getAnchor()")
				val restored = JSONObject(org.json.JSONTokener("\"$restoredRaw\"").nextValue() as String)
				assertEquals("Guide restores to its saved semantic line after chapter reload", savedGuideOffset, restored.optInt("offset"))
				captureScreenshot("epub-line-guide-restored.png")
				fun applyTheme(theme: Int, expected: String) {
					prefs.edit().putInt("theme", theme).apply()
					scenario.onActivity { activity ->
						NovelReaderActivity::class.java.getDeclaredMethod("applyReaderAppearance").apply { isAccessible = true }.invoke(activity)
						val fraction = activity.viewBinding.text.readingFraction()
						NovelReaderActivity::class.java.getDeclaredMethod("applyReaderCssLive", Float::class.javaPrimitiveType)
							.apply { isAccessible = true }.invoke(activity, fraction)
						NovelReaderActivity::class.java.getDeclaredMethod("applyLineGuide", Int::class.javaObjectType)
							.apply { isAccessible = true }.invoke(activity, null)
					}
					awaitCondition { readerJs(scenario, "getComputedStyle(document.body).backgroundColor") == expected }
				}
				applyTheme(1, "rgb(245, 245, 250)")
				captureScreenshot("epub-line-guide-light-single.png")
				applyTheme(3, "rgb(247, 223, 198)")
				captureScreenshot("epub-line-guide-sepia-single.png")
				applyTheme(NovelTextSettings.palettes.size, "rgb(0, 0, 0)")
			var settingsDialog: com.google.android.material.bottomsheet.BottomSheetDialog? = null
			scenario.onActivity { activity -> settingsDialog = NovelReaderSettingsSheet(activity, prefs, {}, {}).show() }
			awaitCondition {
				var found = false
				scenario.onActivity { found = settingsDialog?.window?.decorView?.findText("General")?.isShown == true }
				found
			}
			scenario.onActivity {
				(settingsDialog?.window?.decorView?.findText("General")?.parent as? View)?.performClick()
			}
			awaitCondition {
				var found = false
				scenario.onActivity { found = settingsDialog?.window?.decorView?.findText("Follow reading position")?.isShown == true }
				found
			}
				captureScreenshot("epub-line-guide-settings.png")
				settingsDialog?.dismiss()
			}
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
			val edit = prefs.edit().clear()
			previous.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			edit.commit()
		}
	}

	@Test fun lineGuideTracksEveryFrameDuringContinuousScroll(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Line guide scroll regression ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val prefs = context.getSharedPreferences("novel-reading", android.content.Context.MODE_PRIVATE)
		val previous = prefs.all.toMap()
		var id: String? = null
		try {
			writeCompletionFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			prefs.edit().putBoolean("readerPaletteV1", true).putBoolean("readerFontV1", true)
				.putInt("theme", NovelTextSettings.palettes.size).putBoolean("fullScreenMode", true)
				.putBoolean("lineGuideEnabled", true).putInt("lineGuideDim", 75).putInt("lineGuideLines", 1)
				.putBoolean("lineGuideFollow", true).commit()
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitCondition { scenarioView(scenario) { it.booleanField("documentReady") } }
				scenario.onActivity { it.viewBinding.text.scrollToFraction(.35f) }
				awaitCondition { scenarioView(scenario) { it.viewBinding.text.readingFraction() in .32f..38f } }
				readerJs(scenario, "window.roveliLineGuide.refresh(); 'ready'")
				val start = """(function(){var trace=window.__lineGuideScrollTrace={done:false,samples:[]},steps=[innerHeight*.32,-innerHeight*.18,innerHeight*.25,-innerHeight*.12,innerHeight*.22];function next(i){if(i===steps.length){trace.done=true;return}window.scrollBy({top:steps[i],behavior:'smooth'});var last=scrollY,quiet=0;function frame(){var g=JSON.parse(window.roveliLineGuide.geometry()),r=g.region;trace.samples.push({y:scrollY,top:r&&r.top,bottom:r&&r.bottom,maskTop:g.maskTop,maskBottom:g.maskBottom,overlay:g.overlay,overlays:g.overlayCount});if(scrollY===last)quiet++;else quiet=0;last=scrollY;if(quiet>=6)setTimeout(function(){next(i+1)},50);else requestAnimationFrame(frame)}requestAnimationFrame(frame)}next(0);return 'started'})()"""
				readerJs(scenario, start)
				repeat(10) { frame -> SystemClock.sleep(65); captureScreenshot("line-guide-scroll-frame-${frame + 1}.png") }
				awaitCondition { readerJs(scenario, "String(window.__lineGuideScrollTrace.done)") == "true" }
				val raw = readerJs(scenario, "JSON.stringify(window.__lineGuideScrollTrace)")
				val trace = JSONObject(org.json.JSONTokener("\"$raw\"").nextValue() as String)
				val samples = requireNotNull(trace.optJSONArray("samples"))
				assertTrue("Scroll trace samples frames while content moves", samples.length() > 40)
				val viewportHeight = readerJs(scenario, "String(innerHeight)").toDouble()
				var movingFrames = 0
				var previousY = samples.optJSONObject(0).optDouble("y")
				for (index in 0 until samples.length()) {
					val frame = requireNotNull(samples.optJSONObject(index))
					val y = frame.optDouble("y")
					if (y != previousY) movingFrames++
					previousY = y
					assertEquals("One persistent overlay per frame", 1, frame.optInt("overlays"))
					val top = frame.optDouble("top", Double.NaN)
					val bottom = frame.optDouble("bottom", Double.NaN)
					assertTrue("Followed line stays inside viewport during motion (frame=$index, y=$y, region=$top..$bottom)", top.isFinite() && bottom.isFinite() && top >= 0 && bottom <= viewportHeight)
					assertEquals("Upper mask edge matches region in same frame", top.coerceAtMost(viewportHeight), frame.optDouble("maskTop"), 1.0)
					assertEquals("Lower mask edge matches region in same frame", bottom.coerceAtMost(viewportHeight), frame.optDouble("maskBottom"), 1.0)
					assertTrue("Overlay remains painted during motion", frame.optString("overlay").startsWith("linear-gradient"))
				}
				assertTrue("Trace includes many moving frames", movingFrames > 20)
			}
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
			val edit = prefs.edit().clear()
			previous.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			edit.commit()
		}
	}

	@Test fun lineGuideSmallStepDiagnostic(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Line guide oscillation diagnostic ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val prefs = context.getSharedPreferences("novel-reading", android.content.Context.MODE_PRIVATE)
		val previous = prefs.all.toMap()
		var id: String? = null
		try {
			writeCompletionFixture(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			val book = novels.store.list().single { it.book.title == title }
			id = book.id
			prefs.edit().putBoolean("readerPaletteV1", true).putBoolean("readerFontV1", true)
				.putInt("theme", NovelTextSettings.palettes.size).putBoolean("fullScreenMode", true)
				.putBoolean("lineGuideEnabled", true).putInt("lineGuideDim", 75).putInt("lineGuideLines", 1)
				.putBoolean("lineGuideFollow", true).commit()
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitCondition { scenarioView(scenario) { it.booleanField("documentReady") } }
				scenario.onActivity { it.viewBinding.text.scrollToFraction(.3f) }
				awaitCondition { scenarioView(scenario) { it.viewBinding.text.readingFraction() in .27f..33f } }
				readerJs(scenario, "window.roveliLineGuide.refresh();'ready'")
				for (lineCount in 1..3) {
					readerJs(scenario, "window.roveliLineGuide.configure(true,75,$lineCount,true,'#000000',false);window.roveliLineGuide.diagnostics(true);'ready'")
					readerJs(scenario, "(function(){var i=0,total=380;window.__lineGuideDiagnosticDone=false;function step(){if(i>=total){window.__lineGuideDiagnosticDone=true;return}var delta;if(i<180)delta=.45;else if(i<220)delta=(i%2===0?.35:-.35);else delta=-.45;i++;window.scrollBy(0,delta);requestAnimationFrame(step)}requestAnimationFrame(step);return 'started'})()")
					repeat(5) { frame -> SystemClock.sleep(100); captureScreenshot("line-guide-focus-${lineCount}-frame-${frame + 1}.png") }
					awaitCondition { readerJs(scenario, "String(window.__lineGuideDiagnosticDone)") == "true" }
					SystemClock.sleep(200)
					val raw = readerJs(scenario, "window.roveliLineGuide.diagnosticFrames()")
					val allEvents = org.json.JSONArray(org.json.JSONTokener("\"$raw\"").nextValue() as String)
					val frames = org.json.JSONArray()
					for (index in 0 until allEvents.length()) if (allEvents.getJSONObject(index).optString("type") == "scroll-frame") frames.put(allEvents.getJSONObject(index))
					val ids = mutableListOf<String>()
					var priorId = -1
					var priorDirection = 0
					var priorFrame: org.json.JSONObject? = null
					var forwardTransitions = 0
					var reverseTransitions = 0
					val transitionTrace = mutableListOf<String>()
					for (index in 0 until frames.length()) {
						val frame = frames.getJSONObject(index)
						val direction = frame.optInt("d")
						val line = frame.optInt("a", -1)
						if (frame.optInt("p", -1) != line) transitionTrace += "${frame.optLong("t")}:${frame.optDouble("y")}:${frame.optInt("d")}:${frame.optInt("p")}->$line[c=${frame.optInt("c", -1)},${frame.optString("r")}]"
						if (line < 0) continue
						if (priorId >= 0 && direction == 0) assertEquals("Subpixel/no-scroll frame keeps active line (mode=$lineCount, previous=$priorFrame, current=$frame)", priorId, line)
						if (priorId >= 0 && direction == priorDirection && direction != 0 && line != priorId) {
							if (direction > 0) { assertTrue("Active line only advances during continuous downward scroll (mode=$lineCount, frame=$index)", line > priorId); forwardTransitions++ }
							else { assertTrue("Active line only retreats during continuous upward scroll (mode=$lineCount, frame=$index)", line < priorId); reverseTransitions++ }
						}
						if (direction != 0) priorDirection = direction
						priorId = line
						priorFrame = frame
						if (ids.lastOrNull() != "$direction:$line") ids += "$direction:$line"
					}
					android.util.Log.i("LineGuideTrace", "lines=$lineCount frames=${frames.length()} transitions=${ids.joinToString(",")} reasons=${transitionTrace.joinToString(";")}")
					assertTrue("Small-step and boundary-jitter scroll records active-line frames (mode=$lineCount)", frames.length() > 100)
					assertTrue("Slow forward scroll crosses lines (mode=$lineCount)", forwardTransitions > 0)
					assertTrue("Intentional reverse scroll crosses lines (mode=$lineCount)", reverseTransitions > 0)
					readerJs(scenario, "window.roveliLineGuide.diagnostics(false);'done'")
				}
			}
		} finally {
			id?.let(novels.store::delete)
			fixture.delete()
			val edit = prefs.edit().clear()
			previous.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			edit.commit()
		}
	}

	private fun <T> scenarioView(scenario: ActivityScenario<NovelReaderActivity>, select: (NovelReaderActivity) -> T): T {
		var view: T? = null
		scenario.onActivity { view = select(it) }
		return view!!
	}

	private fun awaitCondition(condition: () -> Boolean) {
		val deadline = SystemClock.elapsedRealtime() + 15_000L
		while (SystemClock.elapsedRealtime() < deadline) {
			if (condition()) return
			SystemClock.sleep(100)
		}
		throw AssertionError("Timed out waiting for the EPUB reader")
	}

	private fun accessibilityNode(text: String) = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
		?.findAccessibilityNodeInfosByText(text)?.firstOrNull()

	private fun clickAccessibilityText(text: String) {
		var target = accessibilityNode(text)
		while (target != null && !target.isClickable) target = target.parent
		assertTrue("No clickable reader control found for $text", target?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true)
	}

	private fun readerJs(scenario: ActivityScenario<NovelReaderActivity>, script: String): String {
		val latch = CountDownLatch(1)
		var result = ""
		scenario.onActivity { activity ->
			activity.viewBinding.text.evaluateJavascript(script) { value -> result = value.orEmpty(); latch.countDown() }
		}
		assertTrue("Reader JavaScript inspection timed out", latch.await(5, TimeUnit.SECONDS))
		return result.trim('"')
	}

	private fun clickCompletionNext(scenario: ActivityScenario<NovelReaderActivity>, expectedChapter: Int) {
		readerJs(scenario, "document.getElementById('roveli-next-chapter').click(); 'clicked'")
		awaitCondition { scenarioView(scenario) { it.intField("chapter") == expectedChapter && it.booleanField("documentReady") } }
	}

	private fun captureScreenshot(name: String) {
		val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
		val setup = automation.executeShellCommand("mkdir -p /sdcard/Download/reader-stabilization")
		android.os.ParcelFileDescriptor.AutoCloseInputStream(setup).use { it.readBytes() }
		val screenshot = automation.executeShellCommand("screencap -p /sdcard/Download/reader-stabilization/$name")
		android.os.ParcelFileDescriptor.AutoCloseInputStream(screenshot).use { it.readBytes() }
	}

	private fun NovelReaderActivity.booleanField(name: String) =
		NovelReaderActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.getBoolean(this)

	private fun NovelReaderActivity.intField(name: String) =
		NovelReaderActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.getInt(this)

	private fun writeFixture(file: File, title: String) {
		ZipOutputStream(file.outputStream()).use { zip ->
			fun entry(path: String, content: String) {
				zip.putNextEntry(ZipEntry(path))
				zip.write(content.toByteArray())
				zip.closeEntry()
			}
			entry("mimetype", "application/epub+zip")
			entry("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/book.opf"/></rootfiles></container>""")
			entry("OEBPS/book.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">$title</dc:identifier><dc:title>$title</dc:title></metadata><manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/><item id="two" href="two.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="one"/><itemref idref="two"/></spine></package>""")
			val paragraphs = (1..100).joinToString("") { "<p>First chapter paragraph $it. Text keeps the reading page long enough to test end navigation.</p>" }
			val hostileCss = "<style>html,body{background:#fff!important;color:#111!important}p,div{font-size:11px!important;line-height:1.1!important;text-align:left!important;font-family:serif!important}</style>"
			entry("OEBPS/one.xhtml", "<html><head>$hostileCss</head><body style='background:#fff!important'><h1>First named chapter</h1>$paragraphs</body></html>")
			entry("OEBPS/two.xhtml", "<html><head>$hostileCss</head><body><h1>Epilogue</h1><section><div style='font-size:10px!important;line-height:1!important;text-align:left!important'>The final chapter text without paragraph tags.</div></section></body></html>")
		}
	}

	private fun writeCompletionFixture(file: File, title: String) {
		ZipOutputStream(file.outputStream()).use { zip ->
			fun entry(path: String, content: String) { zip.putNextEntry(ZipEntry(path)); zip.write(content.toByteArray()); zip.closeEntry() }
			entry("mimetype", "application/epub+zip")
			entry("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/book.opf"/></rootfiles></container>""")
			entry("OEBPS/book.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">$title</dc:identifier><dc:title>$title</dc:title></metadata><manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/><item id="two" href="two.xhtml" media-type="application/xhtml+xml"/><item id="three" href="three.xhtml" media-type="application/xhtml+xml"/><item id="four" href="four.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="one"/><itemref idref="two"/><itemref idref="three"/><itemref idref="four"/></spine></package>""")
			val paragraphs = (1..80).joinToString("") { "<p>Chapter paragraph $it. Aggressive publisher formatting must not override reader completion controls.</p>" }
			val hostile = "<style>*{font-family:serif!important;font-size:40px!important;line-height:.8!important;text-align:left!important;text-indent:25px!important}a{display:inline!important;text-decoration:underline!important;border:8px solid red!important;border-radius:0!important;background:red!important;color:blue!important}</style>"
			entry("OEBPS/one.xhtml", "<html><head>$hostile</head><body><h1>Opening</h1>$paragraphs</body></html>")
			entry("OEBPS/two.xhtml", "<html><head>$hostile</head><body><h1>${"A very long short chapter heading ".repeat(5)}</h1></body></html>")
			entry("OEBPS/three.xhtml", "<html><head>$hostile</head><body><img alt='Test image' src='data:image/gif;base64,R0lGODlhAQABAAD/ACwAAAAAAQABAAACADs='/></body></html>")
			entry("OEBPS/four.xhtml", "<html><head>$hostile</head><body><h1>Last Chapter</h1><p>End of book.</p></body></html>")
		}
	}

	private fun writeSearchFixture(file: File, title: String) {
		ZipOutputStream(file.outputStream()).use { zip ->
			fun entry(path: String, content: String) { zip.putNextEntry(ZipEntry(path)); zip.write(content.toByteArray()); zip.closeEntry() }
			entry("mimetype", "application/epub+zip")
			entry("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/book.opf"/></rootfiles></container>""")
			entry("OEBPS/book.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">$title</dc:identifier><dc:title>$title</dc:title></metadata><manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/><item id="two" href="two.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="one"/><itemref idref="two"/></spine></package>""")
			val before = (1..16).joinToString("") { "<p>Opening passage $it gives the chapter enough readable context to scroll naturally.</p>" }
			val after = (1..16).joinToString("") { "<p>Closing passage $it keeps the chapter long after its inline search examples.</p>" }
			entry("OEBPS/one.xhtml", "<html><body>$before<p><b>Communi</b><i>cation</i> and catapult.</p><p>Cat.</p><p>multi <em>word</em> phrase</p>$after</body></html>")
			entry("OEBPS/two.xhtml", "<html><body><p>communication catapult Cat.</p></body></html>")
		}
	}

	private fun writeStructuredFixture(file: File, title: String) {
		ZipOutputStream(file.outputStream()).use { zip ->
			fun entry(path: String, content: String) {
				zip.putNextEntry(ZipEntry(path)); zip.write(content.toByteArray()); zip.closeEntry()
			}
			entry("mimetype", "application/epub+zip")
			entry("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="EPUB/package.opf"/></rootfiles></container>""")
			entry("EPUB/package.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">$title</dc:identifier><dc:title>$title</dc:title><dc:language>en</dc:language></metadata><manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="chapter"/></spine></package>""")
			entry("EPUB/chapter.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>$title</title></head><body><h1>A Structured Chapter</h1><blockquote><p>Block quote paragraph with a distinct element tree.</p></blockquote><ul><li>First list item</li><li>Second list item</li></ul><table><tbody><tr><th>Term</th><th>Value</th></tr><tr><td>Alpha</td><td>One</td></tr></tbody></table></body></html>""")
		}
	}

	private fun writeShortFixture(file: File, title: String) {
		ZipOutputStream(file.outputStream()).use { zip ->
			fun entry(path: String, content: String) { zip.putNextEntry(ZipEntry(path)); zip.write(content.toByteArray()); zip.closeEntry() }
			entry("mimetype", "application/epub+zip")
			entry("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/book.opf"/></rootfiles></container>""")
			entry("OEBPS/book.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">$title</dc:identifier><dc:title>$title</dc:title></metadata><manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="one"/></spine></package>""")
			entry("OEBPS/one.xhtml", "<html><body><p>Short chapter.</p></body></html>")
		}
	}
}

private fun View.findText(value: String): View? {
	if (this is android.widget.TextView && text.toString() == value) return this
	if (this is android.view.ViewGroup) for (index in 0 until childCount) getChildAt(index).findText(value)?.let { return it }
	return null
}

private fun View.findDescription(value: String): View? {
	if (contentDescription == value) return this
	if (this is android.view.ViewGroup) for (index in 0 until childCount) getChildAt(index).findDescription(value)?.let { return it }
	return null
}
