package org.koitharu.kotatsu.readingcompanion

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalTime

@RunWith(AndroidJUnit4::class)
class ReadingCompanionAndroidCompatibilityTest {

	@Test
	fun androidRegexEngineRendersDynamicNotificationText() {
		assertEquals(
			"12 unread titles and 3 unfinished",
			CompanionTemplates.render(CompanionKind.BACKLOG, CompanionTone.MINIMAL, false, 0, mapOf("unread" to "12", "unfinished" to "3"),
				resolve = { androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.resources.getStringArray(it).toList() }),
		)
	}

	@Test
	fun quietHoursCrossMidnightOnAndroid() {
		assertTrue(ReadingCompanionPolicy.inQuietHours(LocalTime.of(23, 30), LocalTime.of(22, 0), LocalTime.of(7, 0)))
	}
}
