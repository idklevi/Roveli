package org.koitharu.kotatsu.readingcompanion

internal object ReadingCompanionClock {
	@Volatile private var testTimeMillis: Long? = null

	fun nowMillis(): Long = testTimeMillis ?: System.currentTimeMillis()

	fun setForTest(epochMillis: Long?) {
		testTimeMillis = epochMillis
	}
}
