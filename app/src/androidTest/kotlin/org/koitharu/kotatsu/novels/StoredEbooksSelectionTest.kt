package org.koitharu.kotatsu.novels

import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.network.BaseHttpClient
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import okhttp3.OkHttpClient
import javax.inject.Inject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class StoredEbooksSelectionTest {

	@get:Rule val hiltRule = HiltAndroidRule(this)
	@get:Rule val emulatorStateRule = org.koitharu.kotatsu.EmulatorTestState.rule

	@Inject lateinit var novels: NovelLibraryRepository
	@Inject lateinit var localManga: LocalMangaRepository
	@Inject @BaseHttpClient lateinit var baseHttpClient: OkHttpClient

	private val importedIds = mutableListOf<String>()
	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

	@Before fun setUp() {
		hiltRule.inject()
		baseHttpClient
		runBlocking {
			repeat(4) { index ->
				val file = File(context.cacheDir, "selection-${System.nanoTime()}-$index.epub")
				writeEpub(file, "Selection fixture $index")
				novels.importEpub(Uri.fromFile(file))
				importedIds += novels.store.list().first { it.book.title == "Selection fixture $index" }.id
				file.delete()
			}
		}
	}

	@After fun tearDown() = runBlocking {
		importedIds.forEach { id ->
			runCatching { localManga.delete(novels.mangaForBookId(id)) }
		}
	}

	@Test fun longPressThenImmediateTapsAndDeselectKeepStableSelection() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		ActivityScenario.launch(StoredEbooksActivity::class.java).use { scenario ->
			var rowCount = 0
			repeat(60) {
				instrumentation.waitForIdleSync()
				scenario.onActivity { rowCount = it.findViewById<RecyclerView>(R.id.recyclerView).childCount }
				if (rowCount < 4) Thread.sleep(100)
			}
			assertTrue("Expected at least four visible EPUB rows", rowCount >= 4)
			val rowPoints = mutableListOf<Pair<Float, Float>>()
			val ids = mutableListOf<Long>()
			scenario.onActivity { activity ->
				val recycler = activity.findViewById<RecyclerView>(R.id.recyclerView)
				val rows = (0 until 4).map { recycler.getChildAt(it) }
				rows.forEach { row ->
					val location = IntArray(2)
					row.getLocationOnScreen(location)
					rowPoints += (location[0] + row.width / 2f) to (location[1] + row.height / 2f)
					ids += recycler.getChildViewHolder(row).itemId
				}
			}

			longPress(instrumentation, rowPoints[0])
			assertSelection(scenario, setOf(ids[0]))
			tap(instrumentation, rowPoints[1])
			tap(instrumentation, rowPoints[2])
			assertSelection(scenario, setOf(ids[0], ids[1], ids[2]))
			tap(instrumentation, rowPoints[1])
			assertSelection(scenario, setOf(ids[0], ids[2]))
			tap(instrumentation, rowPoints[3])
			assertSelection(scenario, setOf(ids[0], ids[2], ids[3]))
		}
	}

	private fun assertSelection(scenario: ActivityScenario<StoredEbooksActivity>, expected: Set<Long>) {
		scenario.onActivity { assertEquals(expected, selectionController(it).snapshot()) }
	}

	private fun longPress(instrumentation: android.app.Instrumentation, point: Pair<Float, Float>) {
		val downTime = SystemClock.uptimeMillis()
		inject(instrumentation, downTime, downTime, MotionEvent.ACTION_DOWN, point)
		Thread.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 100L)
		inject(instrumentation, downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, point)
	}

	private fun tap(instrumentation: android.app.Instrumentation, point: Pair<Float, Float>) {
		val downTime = SystemClock.uptimeMillis()
		inject(instrumentation, downTime, downTime, MotionEvent.ACTION_DOWN, point)
		inject(instrumentation, downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, point)
	}

	private fun inject(
		instrumentation: android.app.Instrumentation,
		downTime: Long,
		eventTime: Long,
		action: Int,
		point: Pair<Float, Float>,
	) {
		val event = MotionEvent.obtain(downTime, eventTime, action, point.first, point.second, 0)
		try {
			assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
		} finally {
			event.recycle()
		}
	}

	private fun selectionController(activity: StoredEbooksActivity): ListSelectionController {
		val field = StoredEbooksActivity::class.java.getDeclaredField("selectionController")
		field.isAccessible = true
		return field.get(activity) as ListSelectionController
	}

	private fun writeEpub(file: File, title: String) {
		ZipOutputStream(file.outputStream()).use { zip ->
			fun entry(path: String, content: String) {
				zip.putNextEntry(ZipEntry(path))
				zip.write(content.toByteArray())
				zip.closeEntry()
			}
			entry("mimetype", "application/epub+zip")
			entry("META-INF/container.xml", """<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/book.opf"/></rootfiles></container>""")
			entry("OEBPS/book.opf", """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">$title</dc:identifier><dc:title>$title</dc:title></metadata><manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="one"/></spine></package>""")
			entry("OEBPS/one.xhtml", "<html><body><h1>$title</h1><p>Selection test content.</p></body></html>")
		}
	}
}
