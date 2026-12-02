package org.koitharu.kotatsu.readingcompanion

import android.content.Context
import org.koitharu.kotatsu.R
import kotlin.math.roundToInt

internal object ReadingCompanionText {
	fun continueReading(
		context: Context,
		progress: Float,
		title: String,
		estimate: PaceEstimate,
		chapterPage: Int? = null,
		chapterPageCount: Int? = null,
		remainingChapterPages: Int? = null,
	): String {
		val percent = (progress * 100).toInt().coerceIn(0, 99)
		val safeTitle = title.trim().ifEmpty { context.getString(R.string.reading_companion_current_title) }
		val lines = mutableListOf(context.getString(R.string.reading_companion_progress, percent, safeTitle))
		if (chapterPage != null && chapterPageCount != null && chapterPageCount > 0) {
			lines += context.getString(R.string.reading_companion_chapter_progress, chapterPage.coerceIn(1, chapterPageCount), chapterPageCount)
		}
		remainingChapterPages?.takeIf { it > 0 }?.let {
			lines += context.resources.getQuantityString(R.plurals.reading_companion_pages_remaining, it, it)
		}
		estimate.remainingMillis?.takeIf { it > 0 }?.let { millis ->
			val minutes = (millis / 60_000.0).roundToInt().coerceAtLeast(1)
			lines += if (minutes >= 90) {
				val hours = ((minutes / 60.0).roundToInt()).coerceAtLeast(1)
				context.resources.getQuantityString(R.plurals.reading_companion_hours_remaining, hours, hours)
			} else {
				context.resources.getQuantityString(R.plurals.reading_companion_minutes_remaining, minutes, minutes)
			}
		}
		estimate.days?.takeIf { it > 0 }?.let {
			lines += context.resources.getQuantityString(R.plurals.reading_companion_days_at_pace, it, it)
		}
		return lines.joinToString(" ")
	}
}
