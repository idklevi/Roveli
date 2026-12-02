package org.koitharu.kotatsu.stats.ui

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePaddingRelative
import androidx.core.graphics.Insets
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.FavouriteCategory
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.image.CoilImageView
import org.koitharu.kotatsu.core.util.ext.end
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.start
import org.koitharu.kotatsu.databinding.ActivityStatsBinding
import org.koitharu.kotatsu.stats.data.StatsRepository
import org.koitharu.kotatsu.stats.domain.DashboardActivityBin
import org.koitharu.kotatsu.stats.domain.DashboardContentType
import org.koitharu.kotatsu.stats.domain.ReadingDashboard
import org.koitharu.kotatsu.stats.domain.StatsPeriod
import org.koitharu.kotatsu.readingcompanion.ReadingGoalOverview
import org.koitharu.kotatsu.stats.ui.views.DashboardBarChartView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

@AndroidEntryPoint
class StatsActivity : BaseActivity<ActivityStatsBinding>() {

	private val viewModel: StatsViewModel by viewModels()
	private var categories = emptyList<FavouriteCategory>()
	private var showAllTitles = false
	private var latestDashboard: ReadingDashboard? = null
	private var latestTitles = emptyList<StatsRepository.DashboardTitle>()
	private var latestGoalOverview: ReadingGoalOverview? = null
	private lateinit var filterPeriod: MaterialButton
	private lateinit var filterType: MaterialButton
	private lateinit var filterCategories: ImageButton

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityStatsBinding.inflate(layoutInflater))
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		viewBinding.progressBar.isIndeterminate = true
		filterPeriod = filterButton()
		filterType = filterButton()
		filterCategories = ImageButton(this).apply {
			setImageResource(R.drawable.ic_filter_menu)
			background = selectableItemBackgroundBorderless
			contentDescription = getString(R.string.dashboard_categories)
			setOnClickListener { showCategoryFilter() }
		}
		val filters = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = android.view.Gravity.CENTER_VERTICAL
			addView(filterPeriod, weightedParams())
			addView(filterType, weightedParams())
			addView(filterCategories, LinearLayout.LayoutParams(dp(48), dp(48)))
		}
		viewBinding.dashboardContent.addView(filters)
		filterPeriod.setOnClickListener { showPeriodFilter() }
		filterType.setOnClickListener { showContentTypeFilter() }
		viewModel.isLoading.observe(this) { viewBinding.progressBar.visibility = if (it) View.VISIBLE else View.GONE }
		viewModel.period.observe(this) { filterPeriod.text = getString(it.titleResId) }
		viewModel.contentType.observe(this) { filterType.text = contentTypeLabel(it) }
		viewModel.favoriteCategories.observe(this) { categories = it; refreshDashboard() }
		viewModel.dashboard.observe(this) { latestDashboard = it; refreshDashboard() }
		viewModel.dashboardTitles.observe(this) { latestTitles = it; refreshDashboard() }
		viewModel.selectedTitle.observe(this) { refreshDashboard() }
		viewModel.goalOverview.observe(this) { latestGoalOverview = it; refreshDashboard() }
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.appbar.updatePaddingRelative(start = bars.start(v), top = bars.top, end = bars.end(v))
		viewBinding.dashboardScroll.updatePaddingRelative(start = bars.start(v), end = bars.end(v), bottom = bars.bottom)
		return WindowInsetsCompat.Builder(insets)
			.setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE)
			.build()
	}

	override fun onCreateOptionsMenu(menu: Menu?): Boolean {
		menuInflater.inflate(R.menu.opt_stats, menu)
		return super.onCreateOptionsMenu(menu)
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
		R.id.action_clear -> { showClearConfirmDialog(); true }
		else -> super.onOptionsItemSelected(item)
	}

	private fun refreshDashboard() {
		if (!::filterPeriod.isInitialized || !::filterType.isInitialized) return
		val data = latestDashboard ?: return
		val container = viewBinding.dashboardContent
		while (container.childCount > 1) container.removeViewAt(1)
		viewModel.selectedTitle.value?.let { addTitleFilter(container, it) }
		addSummaryGrid(container, data)
		addActivitySection(container, data)
		addConsistencySection(container, data)
		latestGoalOverview?.let { addGoalProgressSection(container, it) }
		if (viewModel.contentType.value == DashboardContentType.ALL) addContentTypeSection(container, data)
		addMostReadSection(container, data)
	}

	private fun addGoalProgressSection(parent: LinearLayout, goal: ReadingGoalOverview) {
		addSectionHeader(parent, getString(R.string.dashboard_goal_progress), null)
		val card = surfaceCard()
		val content = verticalCardContent(card)
		if (goal.dailyGoalMinutes > 0) content.addView(labelRow("Today", "${formatDuration(goal.todayMillis)} / ${formatDuration(TimeUnit.MINUTES.toMillis(goal.dailyGoalMinutes.toLong()))}"))
		if (goal.weeklyGoalMinutes > 0) content.addView(labelRow("This week", "${formatDuration(goal.weekMillis)} / ${formatDuration(TimeUnit.MINUTES.toMillis(goal.weeklyGoalMinutes.toLong()))}"))
		content.addView(labelRow(getString(R.string.dashboard_reading_streak), "${goal.currentStreak} days · best ${goal.longestStreak}"))
		if (goal.monthlyBookGoal > 0) content.addView(labelRow(getString(R.string.reading_companion_monthly_goal), "${goal.monthCompletions} / ${goal.monthlyBookGoal}"))
		parent.addView(card, sectionTopParams(18))
	}

	private fun addTitleFilter(parent: LinearLayout, title: StatsRepository.DashboardTitle) {
		val row = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = android.view.Gravity.CENTER_VERTICAL
			addView(TextView(this@StatsActivity).apply {
				text = getString(R.string.dashboard_title_filter, title.manga.title)
				textSize = 14f
				typeface = Typeface.DEFAULT_BOLD
				setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
			}, LinearLayout.LayoutParams(0, -2, 1f))
			addView(MaterialButton(this@StatsActivity).apply {
				text = getString(R.string.clear)
				setOnClickListener { viewModel.selectedMangaId.value = null }
			})
		}
		parent.addView(row, sectionTopParams(4))
	}

	private fun addSummaryGrid(parent: LinearLayout, data: ReadingDashboard) {
		val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		val cards = listOf(
			Triple(R.drawable.ic_history, getString(R.string.dashboard_reading_time), formatDuration(data.totalDuration)) to getString(viewModel.period.value.titleResId),
			Triple(R.drawable.ic_chart, getString(R.string.dashboard_daily_average), formatDuration(data.dailyAverage)) to getString(R.string.dashboard_per_day),
			Triple(R.drawable.ic_book_page, getString(R.string.dashboard_titles_read), data.titleCount.toString()) to getString(if (viewModel.contentType.value == DashboardContentType.ALL) R.string.dashboard_across_content else R.string.dashboard_type_only, contentTypeLabel(viewModel.contentType.value)),
			Triple(R.drawable.ic_flash, getString(R.string.dashboard_reading_streak), resources.getQuantityString(R.plurals.dashboard_streak_days, data.currentStreak, data.currentStreak)) to resources.getQuantityString(R.plurals.dashboard_best_streak, data.bestStreak, data.bestStreak),
		)
		for (row in 0..1) {
			val rowLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
			for (column in 0..1) {
				val index = row * 2 + column
				val (metric, subtitle) = cards[index]
				val (icon, label, value) = metric
				val card = MaterialCardView(this).apply {
					radius = dp(18).toFloat()
					cardElevation = 0f
					setCardBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerLow))
					isClickable = index == 2
					if (index == 2) setOnClickListener { openAllTitles() }
				}
				val content = LinearLayout(this).apply {
					orientation = LinearLayout.VERTICAL
					setPadding(dp(14), dp(12), dp(14), dp(12))
				}
				content.addView(TextView(this).apply {
					setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
					compoundDrawablePadding = dp(7)
					text = label
					textSize = 13f
					setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
				})
				content.addView(TextView(this).apply {
					text = value
					textSize = 25f
					typeface = Typeface.DEFAULT_BOLD
					setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface))
					maxLines = 1
					setPadding(0, dp(8), 0, 0)
				})
				content.addView(TextView(this).apply {
					text = subtitle
					textSize = 12f
					setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
					maxLines = 1
				})
				card.addView(content)
				val params = LinearLayout.LayoutParams(0, dp(112), 1f).apply {
					if (column == 0) marginEnd = dp(6) else marginStart = dp(6)
					if (row == 0) bottomMargin = dp(12)
				}
				rowLayout.addView(card, params)
			}
			grid.addView(rowLayout)
		}
		parent.addView(grid, sectionTopParams(12))
	}

	private fun addActivitySection(parent: LinearLayout, data: ReadingDashboard) {
		addSectionHeader(parent, getString(R.string.dashboard_reading_activity), getString(viewModel.period.value.titleResId))
		val card = surfaceCard()
		val content = verticalCardContent(card)
		val chart = DashboardBarChartView(this).apply {
			bins = data.bins
			contentDescription = getString(R.string.dashboard_reading_activity)
			onBinSelected = { bin -> showBin(bin) }
		}
		content.addView(chart, LinearLayout.LayoutParams(-1, dp(188)))
		data.mostActiveDay?.let { date ->
			val divider = View(this).apply { setBackgroundColor(themeColor(com.google.android.material.R.attr.colorOutlineVariant)) }
			content.addView(divider, LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(12); bottomMargin = dp(10) })
			val duration = data.dayDurations[date] ?: 0L
			content.addView(labelRow(getString(R.string.dashboard_most_active_day), "${date.format(DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.getDefault()))} · ${formatDuration(duration)}"))
		}
		parent.addView(card, sectionTopParams(18))
	}

	private fun addConsistencySection(parent: LinearLayout, data: ReadingDashboard) {
		addSectionHeader(parent, getString(R.string.dashboard_reading_consistency), null)
		val card = surfaceCard()
		val content = verticalCardContent(card)
		val percent = if (data.elapsedDays == 0) 0 else (data.readingDays * 100 / data.elapsedDays)
		content.addView(labelRow(getString(R.string.dashboard_days_read), getString(R.string.dashboard_days_percent, data.readingDays, data.elapsedDays, percent)))
		content.addView(TextView(this).apply {
			text = if (viewModel.period.value == StatsPeriod.WEEK) getString(R.string.dashboard_days_read_this_week) else getString(R.string.dashboard_days_read_period)
			textSize = 12f
			setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
			setPadding(0, dp(3), 0, dp(12))
		})
		when (viewModel.period.value) {
			StatsPeriod.DAY -> addDayIndicator(content, data.through, data)
			StatsPeriod.WEEK -> addDateIndicators(content, data.from, 7, data, weekLabels = true)
			StatsPeriod.MONTH, StatsPeriod.MONTHS_3 -> {
				val first = data.from.minusDays((data.from.dayOfWeek.value - 1).toLong())
				val last = data.through.plusDays((7 - data.through.dayOfWeek.value).toLong())
				addDateIndicators(content, first, java.time.temporal.ChronoUnit.DAYS.between(first, last).toInt() + 1, data)
			}
			StatsPeriod.YEAR -> addMonthIndicators(content, data)
			StatsPeriod.ALL -> addDateIndicators(content, data.through.minusDays(6), 7, data)
		}
		parent.addView(card, sectionTopParams(18))
	}

	private fun addDateIndicators(parent: LinearLayout, first: LocalDate, count: Int, data: ReadingDashboard, weekLabels: Boolean = false) {
		val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		val columns = 7
		for (rowIndex in 0 until (count + columns - 1) / columns) {
			val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
			for (column in 0 until columns) {
				val offset = rowIndex * columns + column
				if (offset >= count) break
				val date = first.plusDays(offset.toLong())
				row.addView(dayIndicator(date, data, if (weekLabels) listOf("M", "T", "W", "T", "F", "S", "S")[column] else date.dayOfMonth.toString()), LinearLayout.LayoutParams(0, -2, 1f))
			}
			grid.addView(row)
		}
		parent.addView(grid)
	}

	private fun addDayIndicator(parent: LinearLayout, date: LocalDate, data: ReadingDashboard) {
		parent.addView(dayIndicator(date, data, date.dayOfMonth.toString()))
	}

	private fun dayIndicator(date: LocalDate, data: ReadingDashboard, label: String): View {
			val duration = data.dayDurations[date] ?: 0L
			val future = date.isAfter(data.through)
			val marker = TextView(this).apply {
				text = when { future -> "·"; duration > 0 -> "✓"; else -> "−" }
				textSize = 13f
				gravity = android.view.Gravity.CENTER
				setTextColor(themeColor(if (duration > 0) com.google.android.material.R.attr.colorOnPrimary else com.google.android.material.R.attr.colorOnSurfaceVariant))
				background = roundedBackground(
					if (duration > 0) themeColor(com.google.android.material.R.attr.colorSecondaryContainer)
					else themeColor(com.google.android.material.R.attr.colorSurfaceVariant), 100f,
				)
				contentDescription = "${date.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault()))}: ${formatDuration(duration)}"
				setOnClickListener { Toast.makeText(this@StatsActivity, "$date · ${formatDuration(duration)}", Toast.LENGTH_SHORT).show() }
			}
			return LinearLayout(this).apply {
				orientation = LinearLayout.VERTICAL
				gravity = android.view.Gravity.CENTER
				addView(marker, LinearLayout.LayoutParams(dp(30), dp(30)))
				addView(TextView(this@StatsActivity).apply {
					text = label
					textSize = 11f
					gravity = android.view.Gravity.CENTER
					setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
				})
			}
	}

	private fun addMonthIndicators(parent: LinearLayout, data: ReadingDashboard) {
		val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		for (rowIndex in 0..3) {
			val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
			for (column in 0..2) {
				val month = rowIndex * 3 + column + 1
				val first = LocalDate.of(data.through.year, month, 1)
				val last = first.withDayOfMonth(first.lengthOfMonth()).coerceAtMost(data.through)
				val totalDays = if (first.isAfter(data.through)) 0 else java.time.temporal.ChronoUnit.DAYS.between(first, last).toInt() + 1
				val activeDays = (0 until totalDays).count { data.dayDurations.containsKey(first.plusDays(it.toLong())) }
				val cell = LinearLayout(this).apply {
					orientation = LinearLayout.VERTICAL
					setPadding(dp(4), dp(5), dp(4), dp(5))
					addView(TextView(this@StatsActivity).apply { text = first.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.getDefault()); gravity = android.view.Gravity.CENTER; textSize = 12f; setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)) })
					addView(TextView(this@StatsActivity).apply { text = if (totalDays == 0) "—" else "$activeDays/$totalDays"; gravity = android.view.Gravity.CENTER; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface)) })
					addView(ProgressBar(this@StatsActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
						max = 100
						progress = if (totalDays == 0) 0 else activeDays * 100 / totalDays
						progressTintList = android.content.res.ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorSecondaryContainer))
						progressBackgroundTintList = android.content.res.ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorSurfaceVariant))
					}, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(4) })
				}
				row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
			}
			grid.addView(row)
		}
		parent.addView(grid)
	}

	private fun addContentTypeSection(parent: LinearLayout, data: ReadingDashboard) {
		if (data.totalDuration <= 0) return
		addSectionHeader(parent, getString(R.string.dashboard_content_type), null)
		val card = surfaceCard()
		val content = verticalCardContent(card)
		val entries = data.contentDurations.entries.filter { it.value > 0 }.sortedByDescending { it.value }
		val percentages = contentTypePercentages(entries)
		entries.forEach { (type, duration) ->
			val percent = percentages[type] ?: 0
			val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; if (content.childCount > 0) setPadding(0, dp(12), 0, 0) }
			val heading = labelRow(contentTypeLabel(type), "$percent%")
			(heading.getChildAt(0) as? TextView)?.apply {
				setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_book_page, 0, 0, 0)
				compoundDrawablePadding = dp(6)
			}
			row.addView(heading)
			val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
				max = 100
				this.progress = percent.coerceIn(0, 100)
				progressTintList = android.content.res.ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorSecondaryContainer))
				progressBackgroundTintList = android.content.res.ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorSurfaceVariant))
			}
			row.addView(progress, LinearLayout.LayoutParams(-1, dp(5)).apply { topMargin = dp(6); bottomMargin = dp(4) })
			row.addView(TextView(this).apply { text = formatDuration(duration); textSize = 12f; setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)) })
			content.addView(row)
		}
		parent.addView(card, sectionTopParams(18))
	}

	private fun contentTypePercentages(entries: List<Map.Entry<DashboardContentType, Long>>): Map<DashboardContentType, Int> {
		val total = entries.sumOf { it.value }
		if (total <= 0L) return emptyMap()
		val shares = entries.associate { it.key to it.value.toDouble() * 100.0 / total }
		val result = shares.mapValues { it.value.toInt() }.toMutableMap()
		val remainder = 100 - result.values.sum()
		shares.entries.sortedByDescending { it.value - it.value.toInt() }.take(remainder).forEach { entry ->
			result[entry.key] = (result[entry.key] ?: 0) + 1
		}
		return result
	}

	private fun addMostReadSection(parent: LinearLayout, data: ReadingDashboard) {
		addSectionHeader(parent, getString(R.string.dashboard_most_read), getString(R.string.dashboard_by_reading_time))
		val card = surfaceCard()
		val content = verticalCardContent(card)
		val visible = if (showAllTitles) latestTitles else latestTitles.take(5)
		visible.forEachIndexed { index, title ->
			if (index > 0) content.addView(View(this).apply { setBackgroundColor(themeColor(com.google.android.material.R.attr.colorOutlineVariant)) }, LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(12); bottomMargin = dp(12) })
			content.addView(titleRow(title))
		}
		if (latestTitles.size > 5 && !showAllTitles) {
			val button = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
				text = getString(R.string.dashboard_view_all_titles, latestTitles.size)
				setOnClickListener { openAllTitles() }
			}
			content.addView(button, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
		}
		if (latestTitles.isEmpty()) {
			content.addView(TextView(this).apply { text = getString(R.string.dashboard_no_titles); setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)) })
		}
		parent.addView(card, sectionTopParams(18))
	}

	private fun openAllTitles() {
		showAllTitles = true
		refreshDashboard()
		viewBinding.dashboardContent.post {
			val sectionHeader = viewBinding.dashboardContent.getChildAt(viewBinding.dashboardContent.childCount - 2)
			viewBinding.dashboardScroll.smoothScrollTo(0, sectionHeader.top)
		}
	}

	private fun titleRow(title: StatsRepository.DashboardTitle): View {
		val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; isClickable = true; background = selectableItemBackground; setOnClickListener { router.openDetails(title.manga) } }
		val cover = CoilImageView(this).apply {
			scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
			setImageAsync(title.manga.coverUrl)
			contentDescription = title.manga.title
		}
		row.addView(cover, LinearLayout.LayoutParams(dp(54), dp(76)).apply { marginEnd = dp(12) })
		val detailsColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
		detailsColumn.addView(TextView(this).apply { text = title.manga.title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface)) })
		val typeAndAuthor = listOfNotNull(contentTypeLabel(title.type), title.manga.authors.joinToString(", ").takeIf(String::isNotBlank)).joinToString(" · ")
		detailsColumn.addView(TextView(this).apply { text = typeAndAuthor; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; textSize = 12f; setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)) })
		detailsColumn.addView(TextView(this).apply { text = formatDuration(title.duration); textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(4), 0, 0); setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface)) })
		title.progress?.takeIf { it in 0f..1f }?.let { value ->
			val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
				max = 100
				this.progress = (value * 100).toInt()
				progressTintList = android.content.res.ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorSecondaryContainer))
				progressBackgroundTintList = android.content.res.ColorStateList.valueOf(themeColor(com.google.android.material.R.attr.colorSurfaceVariant))
			}
			detailsColumn.addView(progress, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(6) })
			detailsColumn.addView(TextView(this).apply { text = getString(R.string.dashboard_progress_percent, (value * 100).toInt()); textSize = 11f; setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)) })
		}
		row.addView(detailsColumn)
		row.addView(TextView(this).apply { text = "›"; textSize = 25f; setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)); setPadding(dp(8), 0, 0, 0) })
		return row
	}

	private fun addSectionHeader(parent: LinearLayout, title: String, trailing: String?) {
		val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(10)) }
		row.addView(TextView(this).apply { text = title; textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface)) }, LinearLayout.LayoutParams(0, -2, 1f))
		if (trailing != null) row.addView(TextView(this).apply { text = trailing; textSize = 12f; setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)) })
		parent.addView(row, sectionTopParams(18))
	}

	private fun showPeriodFilter() {
		val menu = PopupMenu(this, filterPeriod)
		StatsPeriod.entries.forEachIndexed { i, period -> menu.menu.add(Menu.NONE, i, i, period.titleResId).isChecked = period == viewModel.period.value }
		menu.setOnMenuItemClickListener { item -> StatsPeriod.entries.getOrNull(item.itemId)?.let { viewModel.period.value = it }; true }
		menu.show()
	}

	private fun showContentTypeFilter() {
		val menu = PopupMenu(this, filterType)
		DashboardContentType.entries.forEachIndexed { i, type -> menu.menu.add(Menu.NONE, i, i, contentTypeLabel(type)).isChecked = type == viewModel.contentType.value }
		menu.setOnMenuItemClickListener { item -> DashboardContentType.entries.getOrNull(item.itemId)?.let { viewModel.contentType.value = it }; true }
		menu.show()
	}

	private fun showCategoryFilter() {
		val menu = PopupMenu(this, filterCategories)
		categories.forEachIndexed { index, category ->
			menu.menu.add(Menu.NONE, index, index, category.title).apply { isCheckable = true; isChecked = category.id in viewModel.selectedCategories.value }
		}
		menu.menu.setGroupCheckable(Menu.NONE, true, false)
		menu.setOnMenuItemClickListener { item -> categories.getOrNull(item.itemId)?.let { category -> viewModel.setCategoryChecked(category, category.id !in viewModel.selectedCategories.value) }; true }
		menu.show()
	}

	private fun showBin(bin: DashboardActivityBin) {
		val formatter = DateTimeFormatter.ofPattern("EEE, MMM d · h:mm a", Locale.getDefault())
		val date = java.time.Instant.ofEpochMilli(bin.start).atZone(java.time.ZoneId.systemDefault()).format(formatter)
		Toast.makeText(this, "$date · ${formatDuration(bin.duration)}", Toast.LENGTH_SHORT).show()
	}

	private fun showClearConfirmDialog() {
		buildAlertDialog(this, isCentered = true) {
			setMessage(R.string.clear_stats_confirm)
			setTitle(R.string.clear_stats)
			setIcon(R.drawable.ic_delete_all)
			setNegativeButton(android.R.string.cancel, null)
			setPositiveButton(R.string.clear) { _, _ -> viewModel.clearStats() }
		}.show()
	}

	private fun filterButton() = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
		isAllCaps = false
		textSize = 13f
		insetTop = 0
		insetBottom = 0
		setPadding(dp(8), 0, dp(6), 0)
		icon = getDrawable(R.drawable.ic_expand_more)
		iconGravity = MaterialButton.ICON_GRAVITY_END
		iconPadding = dp(5)
		maxLines = 1
	}

	private fun surfaceCard() = MaterialCardView(this).apply {
		radius = dp(18).toFloat()
		cardElevation = 0f
		setCardBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerLow))
	}

	private fun verticalCardContent(card: MaterialCardView) = LinearLayout(this).apply {
		orientation = LinearLayout.VERTICAL
		setPadding(dp(16), dp(14), dp(16), dp(14))
		card.addView(this)
	}

	private fun labelRow(left: String, right: String) = LinearLayout(this).apply {
		orientation = LinearLayout.HORIZONTAL
		gravity = android.view.Gravity.CENTER_VERTICAL
		addView(TextView(this@StatsActivity).apply { text = left; textSize = 13f; setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant)) }, LinearLayout.LayoutParams(0, -2, 1f))
		addView(TextView(this@StatsActivity).apply { text = right; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface)) })
	}

	private fun roundedBackground(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius.toInt()).toFloat() }
	private val selectableItemBackground: android.graphics.drawable.Drawable? get() { val out = android.util.TypedValue(); theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true); return getDrawable(out.resourceId) }
	private val selectableItemBackgroundBorderless: android.graphics.drawable.Drawable? get() { val out = android.util.TypedValue(); theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, out, true); return getDrawable(out.resourceId) }
	private fun weightedParams() = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(6) }
	private fun sectionTopParams(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
	private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
	private fun themeColor(attribute: Int) = MaterialColors.getColor(viewBinding.root, attribute)

	private fun contentTypeLabel(type: DashboardContentType): String = when (type) {
		DashboardContentType.ALL -> getString(R.string.dashboard_all_content)
		DashboardContentType.EPUB -> getString(R.string.novel_collection)
		DashboardContentType.MANGA -> getString(R.string.content_type_manga)
		DashboardContentType.MANHWA -> getString(R.string.content_type_manhwa)
		DashboardContentType.MANHUA -> getString(R.string.content_type_manhua)
		DashboardContentType.COMICS -> getString(R.string.content_type_comics)
		DashboardContentType.OTHER -> getString(R.string.content_type_other)
	}

	private fun formatDuration(duration: Long): String {
		if (duration <= 0L) return getString(R.string.dashboard_minutes, 0)
		val seconds = TimeUnit.MILLISECONDS.toSeconds(duration)
		if (duration < 60_000L) return getString(R.string.dashboard_seconds, seconds)
		val minutes = TimeUnit.MILLISECONDS.toMinutes(duration)
		val hours = minutes / 60
		return if (hours > 0) getString(R.string.dashboard_hours_minutes, hours, minutes % 60)
		else getString(R.string.dashboard_minutes, minutes)
	}
}
