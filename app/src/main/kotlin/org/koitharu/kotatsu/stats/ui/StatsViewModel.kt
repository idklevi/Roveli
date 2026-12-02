package org.koitharu.kotatsu.stats.ui

import dagger.hilt.android.lifecycle.HiltViewModel
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.take
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.core.ui.BaseViewModel
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.stats.data.StatsRepository
import org.koitharu.kotatsu.stats.domain.StatsPeriod
import org.koitharu.kotatsu.stats.domain.StatsRecord
import org.koitharu.kotatsu.stats.domain.DashboardContentType
import org.koitharu.kotatsu.stats.domain.ReadingDashboard
import org.koitharu.kotatsu.stats.domain.ReadingDashboardCalculator
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.readingcompanion.ReadingAchievementRepository
import org.koitharu.kotatsu.readingcompanion.ReadingGoalOverview
import javax.inject.Inject

@HiltViewModel
class StatsViewModel @Inject constructor(
	savedStateHandle: SavedStateHandle,
	private val repository: StatsRepository,
	private val achievements: ReadingAchievementRepository,
	favouritesRepository: FavouritesRepository,
) : BaseViewModel() {

	val period = MutableStateFlow(
		savedStateHandle.get<Int>(AppRouter.EXTRA_STATS_PERIOD)
			?.let { StatsPeriod.entries.getOrNull(it) } ?: StatsPeriod.WEEK,
	)
	val selectedMangaId = MutableStateFlow(savedStateHandle.get<Long>(AppRouter.EXTRA_STATS_MANGA_ID))
	val onActionDone = MutableEventFlow<ReversibleAction>()
	val selectedCategories = MutableStateFlow<Set<Long>>(emptySet())
	val contentType = MutableStateFlow(DashboardContentType.ALL)
	val favoriteCategories = favouritesRepository.observeCategories()
		.take(1)

	val readingStats = MutableStateFlow<List<StatsRecord>>(emptyList())
	val dashboard = MutableStateFlow<ReadingDashboard?>(null)
	val dashboardTitles = MutableStateFlow<List<StatsRepository.DashboardTitle>>(emptyList())
	val selectedTitle = MutableStateFlow<StatsRepository.DashboardTitle?>(null)
	val goalOverview = MutableStateFlow<ReadingGoalOverview?>(null)

	init {
		launchJob(Dispatchers.Default) {
			goalOverview.value = achievements.overview()
		}
		launchJob(Dispatchers.Default) {
			combine(period, selectedCategories, contentType, selectedMangaId) { p, categories, type, mangaId ->
				Quadruple(p, categories, type, mangaId)
			}.collectLatest { (selectedPeriod, categories, selectedType, mangaId) ->
					withLoading {
						val snapshot = repository.getDashboardSnapshot(categories, mangaId)
						selectedTitle.value = mangaId?.let(snapshot.titles::get)
						val calculated = ReadingDashboardCalculator.calculate(snapshot.sessions, selectedPeriod, selectedType)
						dashboard.value = calculated
						dashboardTitles.value = calculated.titleDurations.entries
							.sortedByDescending { it.value }
							.mapNotNull { (id, duration) -> snapshot.titles[id]?.copy(duration = duration) }
					}
				}
		}
	}

	private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

	fun setCategoryChecked(category: FavouriteCategory, checked: Boolean) {
		val snapshot = selectedCategories.value.toMutableSet()
		if (checked) {
			snapshot.add(category.id)
		} else {
			snapshot.remove(category.id)
		}
		selectedCategories.value = snapshot
	}

	fun clearStats() {
		launchLoadingJob(Dispatchers.Default) {
			repository.clearStats()
			readingStats.value = emptyList()
			dashboard.value = ReadingDashboardCalculator.calculate(emptyList(), period.value, contentType.value)
			dashboardTitles.value = emptyList()
			onActionDone.call(ReversibleAction(R.string.stats_cleared, null))
		}
	}
}
