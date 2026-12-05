package org.koitharu.kotatsu.novels

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.ui.util.RecyclerViewOwner
import org.koitharu.kotatsu.image.ui.CoverImageView
import org.koitharu.kotatsu.databinding.ItemMangaGridBinding
import org.koitharu.kotatsu.list.ui.adapter.applyLibraryCardAppearance
import org.koitharu.kotatsu.list.ui.adapter.applyLibraryCoverAppearance
import org.koitharu.kotatsu.list.ui.size.DynamicItemSizeResolver
import org.koitharu.kotatsu.parsers.model.Manga
import kotlin.math.roundToInt

@AndroidEntryPoint
class NovelSeriesFragment : Fragment(), RecyclerViewOwner {

	@Inject lateinit var novels: NovelLibraryRepository
	@Inject lateinit var settings: AppSettings

	private lateinit var database: NovelSeriesDatabase
	private lateinit var list: RecyclerView
	private lateinit var header: LinearLayout
	private lateinit var empty: TextView
	private lateinit var manager: GridLayoutManager
	private var currentId = -1L
	private var series = emptyList<NovelSeriesDatabase.Series>()
	@Inject lateinit var mangaData: org.koitharu.kotatsu.core.parser.MangaDataRepository
	private var overrides = emptyMap<String, org.koitharu.kotatsu.core.ui.model.MangaOverride?>()
	private var covers = emptyMap<String, Manga>()
	private var refreshJob: Job? = null
	private lateinit var detailBack: OnBackPressedCallback

	companion object {
		const val ARG_SERIES_ID = "roveli.series_id"
	}

	override val recyclerView: RecyclerView? get() = if (view != null) list else null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		database = novels.series
		currentId = savedInstanceState?.getLong("series", -1L)
			?: arguments?.getLong(ARG_SERIES_ID, -1L) ?: -1L
	}

	override fun onSaveInstanceState(outState: Bundle) {
		outState.putLong("series", currentId)
		super.onSaveInstanceState(outState)
	}

	override fun onCreateView(inflater: android.view.LayoutInflater, container: ViewGroup?, state: Bundle?): View {
		val context = inflater.context
		return LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			header = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
			addView(header)
			empty = TextView(context).apply {
				setText(R.string.series_empty)
				gravity = android.view.Gravity.CENTER
				isVisible = false
			}
			addView(empty, LinearLayout.LayoutParams(-1, -2))
			list = RecyclerView(context)
			manager = GridLayoutManager(context, 1)
			list.layoutManager = manager
			addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
		}
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		detailBack = object : OnBackPressedCallback(false) {
			override fun handleOnBackPressed() = select(-1L)
		}
		requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, detailBack)
		list.clipToPadding = false
		ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
			val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
			val spacing = resources.getDimensionPixelSize(R.dimen.list_spacing_normal)
			list.setPadding(bars.left + spacing, spacing, bars.right + spacing, bars.bottom + spacing)
			insets
		}
		list.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> list.post { updateSpan() } }
		refresh()
	}

	override fun onResume() {
		super.onResume()
		if (::list.isInitialized) refresh()
	}

	private fun refresh() {
		refreshJob?.cancel()
		refreshJob = viewLifecycleOwner.lifecycleScope.launch {
			val (groups, images, edits) = withContext(Dispatchers.IO) {
				val existing = novels.store.list()
				val images = existing.associate { it.id to novels.asManga(it, false) }
				Triple(database.synchronize(existing), images, images.mapValues { mangaData.getOverride(it.value.id) })
			}
			overrides = edits
			series = groups
			covers = images
			if (currentId >= 0 && series.none { it.id == currentId }) currentId = -1L
			renderHeader()
			renderRows()
		}
	}

	private fun select(id: Long) {
		currentId = id
		requireActivity().findViewById<com.google.android.material.appbar.AppBarLayout>(R.id.appbar)
			?.setExpanded(true, false)
		renderHeader()
		renderRows()
		list.scrollToPosition(0)
	}

	internal fun openSeries(id: Long) {
		if (series.none { it.id == id }) {
			refresh()
			return
		}
		if (::list.isInitialized) select(id)
	}

	private fun renderHeader() {
		header.removeAllViews()
		val group = series.find { it.id == currentId }
		detailBack.isEnabled = group != null
		if (group == null) return
		header.addView(TextView(requireContext()).apply {
			text = group.name
			textSize = 22f
			gravity = android.view.Gravity.CENTER
			minHeight = (48 * resources.displayMetrics.density).roundToInt()
			ViewCompat.setAccessibilityHeading(this, true)
		})
	}

	private data class Row(
		val title: String,
		val subtitle: String,
		val cover: Manga?,
		val coverUrl: String?,
		val open: () -> Unit,
		val manage: () -> Unit,
		val author: String = "",
		val detail: String = "",
	)

	private fun renderRows() {
		val group = series.find { it.id == currentId }
		val rows = if (group == null) {
			series.map { entry ->
				val cover = entry.books.firstOrNull { it.book.id == entry.cover } ?: entry.books.firstOrNull()
				val count = resources.getQuantityString(R.plurals.series_book_count, entry.books.size, entry.books.size)
				Row(entry.name, count,
					covers[cover?.book?.id], cover?.book?.id?.let(::coverUrl), { select(entry.id) }, { manage(entry) }, detail = count)
			}
		} else {
			group.books.map { entry ->
				val manga = covers[entry.book.id]
				val subtitle = entry.number?.let { getString(R.string.series_volume, formatVolume(it)) }.orEmpty()
				Row(
					title = overrides[entry.book.id]?.title?.takeIf(String::isNotBlank) ?: entry.book.book.title,
					subtitle = subtitle,
					cover = manga,
					coverUrl = coverUrl(entry.book.id),
					open = { manga?.let(router::openDetails) },
					manage = { manageVolume(group, entry) },
					author = manga?.authors?.joinToString(", ").orEmpty(),
					detail = subtitle,
				)
			}
		}
		empty.isVisible = rows.isEmpty()
		updateSpan()
		list.adapter = object : RecyclerView.Adapter<SeriesHolder>() {
			override fun getItemCount() = rows.size
			override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SeriesHolder {
				val layout = when (settings.listMode) {
					ListMode.GRID -> R.layout.item_manga_grid
					ListMode.LIST -> R.layout.item_manga_list
					ListMode.DETAILED_LIST -> R.layout.item_manga_list_details
				}
				return SeriesHolder(layoutInflater.inflate(layout, parent, false), settings.showLibraryGridTitles)
			}

			override fun onBindViewHolder(holder: SeriesHolder, position: Int) {
				val row = rows[position]
				holder.title.text = row.title
				holder.subtitle?.apply {
					text = row.subtitle
					isVisible = row.subtitle.isNotEmpty()
				}
				holder.author?.text = row.author
				holder.author?.isVisible = row.author.isNotEmpty()
				holder.detail?.text = row.detail
				holder.detail?.isVisible = row.detail.isNotEmpty()
				holder.itemView.findViewById<View>(R.id.layout_indicators)?.isVisible = false
				holder.cover.applyLibraryCoverAppearance(settings, if (settings.listMode == ListMode.GRID) 12f else if (settings.listMode == ListMode.LIST) 4f else 8f)
				holder.cover.setImageAsync(row.coverUrl, row.cover)
				holder.itemView.contentDescription = listOf(row.title, row.author, row.detail).filter(String::isNotBlank).joinToString(", ")
				holder.itemView.setOnClickListener { row.open() }
				holder.itemView.setOnLongClickListener { row.manage(); true }
			}
		}
	}

	private fun updateSpan() {
		val width = DynamicItemSizeResolver(resources, viewLifecycleOwner, settings, false).cellWidth.coerceAtLeast(1)
		val available = list.width - list.paddingLeft - list.paddingRight
		val span = if (settings.listMode == ListMode.GRID) (available / width).coerceAtLeast(1) else 1
		if (manager.spanCount != span) manager.spanCount = span
	}

	private class SeriesHolder(view: View, showGridTitles: Boolean) : RecyclerView.ViewHolder(view) {
		val title: TextView = if (view.findViewById<View>(R.id.textView_series_subtitle) != null) {
			ItemMangaGridBinding.bind(view).applyLibraryCardAppearance(showGridTitles)
		} else view.findViewById(R.id.textView_title)
		val subtitle: TextView? = view.findViewById<TextView>(R.id.textView_series_subtitle)
			?: view.findViewById(R.id.textView_subtitle)
		val author: TextView? = view.findViewById(R.id.textView_author)
		val detail: TextView? = view.findViewById(R.id.textView_tags)
		val cover: CoverImageView = view.findViewById(R.id.imageView_cover)
	}

	private fun manage(group: NovelSeriesDatabase.Series) = menu(group.name, listOf(
		R.string.series_rename to {
			input(R.string.series_rename, group.name) { name ->
				if (name.isBlank()) return@input false
				change { database.rename(group.id, name) }
				true
			}
		},
		R.string.series_cover to { chooseCover(group) },
		R.string.series_delete to {
			MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.series_delete)
				.setMessage(getString(R.string.series_delete_message, group.name))
				.setPositiveButton(R.string.delete) { _, _ -> change { database.delete(group.id) } }
				.setNegativeButton(android.R.string.cancel, null).show()
			Unit
		},
	))

	private fun coverUrl(id: String): String? = overrides[id]?.coverUrl?.takeIf(String::isNotBlank) ?: covers[id]?.coverUrl

	private fun chooseCover(group: NovelSeriesDatabase.Series) {
		val candidates = group.books.filter { coverUrl(it.book.id)?.isNotBlank() == true }
		val labels = listOf(getString(R.string.series_default_cover)) + candidates.map { it.book.book.title }
		MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.series_cover)
			.setItems(labels.toTypedArray()) { _, index -> change { database.cover(group.id, candidates.getOrNull(index - 1)?.book?.id) } }
			.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun manageVolume(group: NovelSeriesDatabase.Series, entry: NovelSeriesDatabase.Volume) {
		val index = group.books.indexOf(entry)
		menu(entry.book.book.title, buildList {
			add(R.string.series_open_reader to { covers[entry.book.id]?.let { router.openReader(it) }; Unit })
			if (index > 0) add(R.string.series_move_up to { reorder(group, index, index - 1) })
			if (index < group.books.lastIndex) add(R.string.series_move_down to { reorder(group, index, index + 1) })
		})
	}

	private fun reorder(group: NovelSeriesDatabase.Series, from: Int, to: Int) {
		val order = group.books.map { it.book.id }.toMutableList()
		order.add(to, order.removeAt(from))
		change { database.reorder(group.id, order) }
	}

	private fun formatVolume(number: Double): String = java.math.BigDecimal.valueOf(number).stripTrailingZeros().toPlainString()

	private fun input(title: Int, value: String, save: (String) -> Boolean) {
		val input = EditText(requireContext()).apply {
			setSingleLine()
			setText(value)
			selectAll()
		}
		val dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(title).setView(input)
			.setPositiveButton(android.R.string.ok, null).setNegativeButton(android.R.string.cancel, null).show()
		dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
			if (save(input.text.toString().trim())) dialog.dismiss()
			else input.error = getString(R.string.error_occurred)
		}
	}

	private fun menu(title: String, actions: List<Pair<Int, () -> Unit>>) {
		MaterialAlertDialogBuilder(requireContext()).setTitle(title)
			.setItems(actions.map { getString(it.first) }.toTypedArray()) { _, index -> actions[index].second() }
			.setNegativeButton(android.R.string.cancel, null).show()
	}

	private fun change(action: () -> Unit) {
		viewLifecycleOwner.lifecycleScope.launch {
			try {
				withContext(Dispatchers.IO) { action() }
				refresh()
			} catch (e: android.database.sqlite.SQLiteException) {
				com.google.android.material.snackbar.Snackbar.make(list, R.string.error_occurred,
					com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
			}
		}
	}
}
