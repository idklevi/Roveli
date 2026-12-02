package org.koitharu.kotatsu.readingcompanion

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import org.koitharu.kotatsu.core.db.MangaDatabase

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReadingAchievementEntryPoint {
	fun achievementRepository(): ReadingAchievementRepository
	fun mangaDatabase(): MangaDatabase
}
