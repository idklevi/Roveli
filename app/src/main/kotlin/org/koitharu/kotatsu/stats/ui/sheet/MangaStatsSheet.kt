package org.koitharu.kotatsu.stats.ui.sheet

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.collection.IntList
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.viewModels
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.sheet.BaseAdaptiveSheet
import org.koitharu.kotatsu.core.util.KotatsuColors
import org.koitharu.kotatsu.core.util.ext.consume
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.textAndVisible
import org.koitharu.kotatsu.databinding.SheetStatsMangaBinding
import org.koitharu.kotatsu.parsers.util.format
import org.koitharu.kotatsu.stats.ui.views.BarChartView
import org.koitharu.kotatsu.stats.domain.StatsPeriod
import org.koitharu.kotatsu.stats.data.StatsRepository
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.TimeUnit

@AndroidEntryPoint
class MangaStatsSheet : BaseAdaptiveSheet<SheetStatsMangaBinding>(), View.OnClickListener {

	private val viewModel: MangaStatsViewModel by viewModels()

	override fun onCreateViewBinding(inflater: LayoutInflater, container: ViewGroup?): SheetStatsMangaBinding {
		return SheetStatsMangaBinding.inflate(inflater, container, false)
	}

	override fun onViewBindingCreated(binding: SheetStatsMangaBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		binding.textViewTitle.text = viewModel.manga.title
		binding.chartView.barColor = KotatsuColors.ofManga(binding.root.context, viewModel.manga)
		if (viewModel.isEpub) {
			binding.epubSummary.visibility = View.VISIBLE
			binding.epubActivityHeader.visibility = View.VISIBLE
			binding.textViewPages.visibility = View.GONE
			binding.textViewStart.visibility = View.GONE
			binding.textViewEpubDetails.visibility = View.VISIBLE
			binding.buttonPeriod.setOnClickListener { showPeriodMenu() }
			viewModel.period.observe(viewLifecycleOwner) { binding.buttonPeriod.setText(it.titleResId) }
			viewModel.epubStats.observe(viewLifecycleOwner, ::onEpubStatsChanged)
		} else {
			viewModel.stats.observe(viewLifecycleOwner, ::onStatsChanged)
			viewModel.startDate.observe(viewLifecycleOwner) {
				binding.textViewStart.textAndVisible = it?.format(binding.root.context)
			}
			viewModel.totalPagesRead.observe(viewLifecycleOwner) {
				binding.textViewPages.text = getString(R.string.pages_read_s, it.format())
			}
		}
		binding.buttonOpen.setOnClickListener(this)
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val typeMask = WindowInsetsCompat.Type.systemBars()
		viewBinding?.scrollView?.updatePadding(
			bottom = insets.getInsets(typeMask).bottom,
		)
		return insets.consume(v, typeMask, bottom = true)
	}

	override fun onClick(v: View) {
		router.openStatistic(viewModel.manga, viewModel.period.value)
	}

	private fun showPeriodMenu() {
		val button = viewBinding?.buttonPeriod ?: return
		val menu = PopupMenu(requireContext(), button)
		StatsPeriod.entries.forEachIndexed { index, period ->
			menu.menu.add(0, index, index, period.titleResId).isChecked = period == viewModel.period.value
		}
		menu.setOnMenuItemClickListener { item ->
			StatsPeriod.entries.getOrNull(item.itemId)?.let { viewModel.period.value = it }
			true
		}
		menu.show()
	}

	private fun onEpubStatsChanged(snapshot: StatsRepository.EpubStatsSnapshot?) {
		val binding = viewBinding ?: return
		snapshot ?: return
		val dashboard = snapshot.dashboard
		binding.textViewEpubTime.text = formatDuration(dashboard.totalDuration)
		binding.textViewEpubProgress.text = snapshot.progress?.let {
			getString(R.string.dashboard_progress_percent, (it.coerceIn(0f, 1f) * 100).toInt())
		} ?: getString(R.string.not_available)
		val details = buildList {
			when {
				snapshot.currentChapter != null && snapshot.chapterCount != null -> add(getString(R.string.chapter_d_of_d, snapshot.currentChapter, snapshot.chapterCount))
				snapshot.currentChapter != null -> add(getString(R.string.epub_stats_current_chapter, snapshot.currentChapter))
				snapshot.chapterCount != null -> add(getString(R.string.epub_stats_chapter_count, snapshot.chapterCount))
			}
			snapshot.progress?.let { progress ->
				add(getString(if (progress >= 1f) R.string.epub_stats_completed else if (progress > 0f) R.string.epub_stats_in_progress else R.string.epub_stats_not_started))
			}
			if (snapshot.lifetimeReadingDays > 0) add(getString(R.string.epub_stats_reading_days, snapshot.lifetimeReadingDays))
			snapshot.firstRead?.let { add(getString(R.string.epub_stats_first_read, formatDate(it.toEpochDay()))) }
			snapshot.lastRead?.let { add(getString(R.string.epub_stats_last_read, formatDate(it.toEpochDay()))) }
			add(getString(if (snapshot.isOnDevice) R.string.epub_stats_on_device else R.string.epub_stats_not_on_device))
		}
		binding.textViewEpubDetails.text = details.joinToString(" · ")
		binding.textViewEpubEmpty.visibility = if (dashboard.totalDuration == 0L) View.VISIBLE else View.GONE
		binding.textViewEpubEmpty.text = getString(R.string.epub_stats_no_activity_period, getString(viewModel.period.value.titleResId))
		binding.chartView.visibility = if (dashboard.totalDuration > 0L) View.VISIBLE else View.GONE
		if (dashboard.totalDuration > 0L) {
			val bars = dashboard.bins.map { bin ->
				BarChartView.Bar(
					value = if (bin.duration <= 0L) 0 else bin.duration.coerceAtLeast(1L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
					label = bin.label,
				)
			}
			binding.chartView.setData(bars)
			binding.chartView.layoutParams = binding.chartView.layoutParams.apply { height = resources.getDimensionPixelSize(R.dimen.novel_stats_chart_height) }
		}
	}

	private fun formatDuration(duration: Long): String {
		if (duration < 60_000L) return getString(R.string.dashboard_seconds, TimeUnit.MILLISECONDS.toSeconds(duration))
		val minutes = TimeUnit.MILLISECONDS.toMinutes(duration)
		val hours = minutes / 60
		return if (hours > 0) getString(R.string.dashboard_hours_minutes, hours, minutes % 60)
		else getString(R.string.dashboard_minutes, minutes)
	}

	private fun formatDate(epochDay: Long): String = java.time.LocalDate.ofEpochDay(epochDay)
		.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault()))

	private fun onStatsChanged(stats: IntList) {
		val chartView = viewBinding?.chartView ?: return
		if (stats.isEmpty()) {
			chartView.setData(emptyList())
			return
		}
		val bars = ArrayList<BarChartView.Bar>(stats.size)
		stats.forEach { pages ->
			bars.add(
				BarChartView.Bar(
					value = pages,
					label = pages.toString(),
				),
			)
		}
		chartView.setData(bars)
	}
}
