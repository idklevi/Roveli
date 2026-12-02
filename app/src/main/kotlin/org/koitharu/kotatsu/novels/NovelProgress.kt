package org.koitharu.kotatsu.novels

import kotlin.math.roundToInt

internal class NovelProgress(lengths: List<Int>) {
	private val offsets = LongArray(lengths.size + 1).apply {
		lengths.forEachIndexed { index, length -> this[index + 1] = this[index] + length.coerceAtLeast(1) }
	}

	fun fraction(chapter: Int, position: Float): Float {
		val index = chapter.coerceIn(0, offsets.lastIndex - 1)
		val within = encodePosition(position) / 10_000.0
		if (index == offsets.lastIndex - 1 && within == 1.0) return 1f
		return ((offsets[index] + (offsets[index + 1] - offsets[index]) * within) / offsets.last())
			.toFloat().coerceIn(0f, .99998f)
	}

	companion object {
		fun encodePosition(value: Float) = if (!value.isFinite()) 0 else if (value >= 1f) 10_000
			else (value.coerceAtLeast(0f) * 10_000).roundToInt().coerceAtMost(9_999)
	}
}
