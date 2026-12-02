package org.koitharu.kotatsu.backups.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RestoreJournalTest {
	@Test
	fun persistsPhasesAcrossInstancesAndClearsByOperationId() {
		val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "restore-journal-test")
		root.deleteRecursively()
		try {
			val first = RestoreJournal(root)
			val state = first.begin(listOf(RestoreJournal.Entry("epub:book.epub", "abc")))
			val second = RestoreJournal(root)
			try {
				second.begin(emptyList())
				throw AssertionError("Concurrent restore was accepted")
			} catch (_: IllegalStateException) {
				// Existing operation must be recovered or cleared first.
			}
			try {
				second.advance(state, RestoreJournal.Phase.METADATA_COMMITTED)
				throw AssertionError("Skipped restore phases")
			} catch (_: IllegalStateException) {
				// Phase changes must be adjacent.
			}
			assertEquals(state, second.read())
			val updated = second.advance(state, RestoreJournal.Phase.FILES_INSTALLED)
			assertEquals(updated, first.read())
			assertNotNull(first.read())
			first.clear(updated)
			assertNull(second.read())
		} finally {
			root.deleteRecursively()
		}
	}
}
