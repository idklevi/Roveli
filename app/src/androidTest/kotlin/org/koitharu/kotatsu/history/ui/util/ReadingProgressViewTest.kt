package org.koitharu.kotatsu.history.ui.util

import android.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.prefs.ProgressIndicatorMode
import org.koitharu.kotatsu.list.domain.ReadingProgress

@RunWith(AndroidJUnit4::class)
class ReadingProgressViewTest {
	@Test fun animatedChangeShowsTheTargetPercentage() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		instrumentation.runOnMainSync {
			val context = ContextThemeWrapper(instrumentation.targetContext, com.google.android.material.R.style.Theme_Material3_DayNight)
			val view = ReadingProgressView(context)
			val initial = ReadingProgress(0f, 2, ProgressIndicatorMode.PERCENT_READ, isNovel = true)
			val target = initial.copy(percent = .38f)
			view.setProgress(initial, animate = false)
			view.setProgress(target, animate = true)
			assertEquals(target, view.progress)
			assertEquals(context.getString(R.string.percent_string_pattern, "38"), (view.background as ReadingProgressDrawable).text)
		}
	}
}
