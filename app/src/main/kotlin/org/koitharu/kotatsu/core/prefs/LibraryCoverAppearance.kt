package org.koitharu.kotatsu.core.prefs

import androidx.annotation.Keep

@Keep
enum class LibraryCoverScale {
	FILL,
	FIT,
}

@Keep
enum class LibraryCoverCorners {
	ORIGINAL,
	SQUARE,
	ROUNDED,
	ROUND,
}
