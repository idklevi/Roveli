package org.koitharu.kotatsu.novels

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.view.ActionMode
import androidx.appcompat.widget.PopupMenu
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.target.ImageViewTarget
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.db.entity.toManga
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.ui.list.RecyclerScrollKeeper
import org.koitharu.kotatsu.core.util.FileSize
import org.koitharu.kotatsu.databinding.ActivityStoredEbooksBinding
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.parsers.model.Manga
import javax.inject.Inject

@AndroidEntryPoint
class StoredEbooksActivity : BaseActivity<ActivityStoredEbooksBinding>(), ListSelectionController.Callback {

	companion object {
		const val EXTRA_SHOW_RECORDS = "show_reading_records"
	}

	private data class EbookRow(
		val manga: Manga,
		val subtitle: String,
		val cover: File?,
		val bytes: Long = 0L,
		val progress: Float = 0f,
		val lastRead: Long = 0L,
		val importedAt: Long = 0L,
		val duration: Long = 0L,
		val stored: Boolean = true,
	)

	@Inject lateinit var novels: NovelLibraryRepository
	@Inject lateinit var localManga: LocalMangaRepository
	@Inject lateinit var imageLoader: ImageLoader
	@Inject lateinit var database: MangaDatabase

	private lateinit var adapter: EbookAdapter
	private lateinit var selectionController: ListSelectionController
	private var allRows = emptyList<EbookRow>()
	private var filterIndex = 0
	private var sortIndex = 0
	private var recordsMode = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityStoredEbooksBinding.inflate(layoutInflater))
		viewBinding.toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
		viewBinding.toolbar.setNavigationOnClickListener { onSupportNavigateUp() }
		setDisplayHomeAsUp(isEnabled = true, showUpAsClose = false)
		adapter = EbookAdapter(imageLoader, ::onRowClick, ::onRowLongClick)
		selectionController = ListSelectionController(
			appCompatDelegate = delegate,
			decoration = EpubSelectionDecoration(this),
			registryOwner = this,
			callback = this,
		)
		viewBinding.recyclerView.apply {
			layoutManager = LinearLayoutManager(this@StoredEbooksActivity)
			setHasFixedSize(true)
			adapter = this@StoredEbooksActivity.adapter
			selectionController.attachToRecyclerView(this)
			RecyclerScrollKeeper(this).attach()
		}
		if (intent.getBooleanExtra(EXTRA_SHOW_RECORDS, false)) showReadingRecords() else loadBooks()
	}

	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		menuInflater.inflate(R.menu.menu_stored_books, menu)
		menu.findItem(R.id.action_cancel_selection)?.isVisible = false
		menu.findItem(R.id.action_remove_books)?.isVisible = false
		menu.findItem(R.id.action_remove_records)?.isVisible = false
		return true
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
		R.id.action_reading_records -> { showReadingRecords(); true }
		R.id.action_select_books -> {
			adapter.currentList.firstOrNull()?.let { selectionController.startSelection(it.manga.id) }
			true
		}
		R.id.action_sort_books -> {
			val choices = if (recordsMode) arrayOf(
				getString(R.string.reading_records_sort_longest), getString(R.string.reading_records_sort_shortest),
				getString(R.string.reading_records_sort_most_progress), getString(R.string.reading_records_sort_least_progress),
				getString(R.string.reading_records_sort_title),
			) else arrayOf(
				getString(R.string.sort_largest_first), getString(R.string.sort_smallest_first), getString(R.string.sort_recently_read),
				getString(R.string.sort_least_recently_read), getString(R.string.sort_recently_imported), getString(R.string.sort_title),
			)
			showChoices(choices, false)
			true
		}
		R.id.action_filter_books -> {
			showChoices(arrayOf(getString(R.string.filter_all), getString(R.string.stored_book_complete), getString(R.string.stored_book_in_progress), getString(R.string.stored_book_unread)), true)
			true
		}
		else -> super.onOptionsItemSelected(item)
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		viewBinding.recyclerView.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
		viewBinding.appbar.updatePadding(left = bars.left, right = bars.right, top = bars.top)
		return WindowInsetsCompat.Builder(insets).setInsets(WindowInsetsCompat.Type.systemBars(), Insets.NONE).build()
	}

	private fun onRowClick(row: EbookRow) {
		if (!selectionController.onItemClick(row.manga.id)) {
			AppRouter.detailsIntent(this, row.manga).let(::startActivity)
		}
	}

	private fun onRowLongClick(row: EbookRow, view: View): Boolean =
		selectionController.onItemLongClick(view, row.manga.id)

	private fun loadBooks() {
		recordsMode = false
		setTitle(R.string.stored_books_title)
		viewBinding.toolbar.title = getString(R.string.stored_books_title)
		lifecycleScope.launch {
			allRows = withContext(Dispatchers.IO) {
				novels.store.list().map { item ->
					val manga = novels.mangaForBookId(item.id)
					val history = novels.history(item)
					val archive = novels.store.file(item.id)
					val cover = novels.store.cover(item)
					val bytes = archive.length() + (cover?.length() ?: 0L)
					val progress = history?.percent ?: 0f
					val subtitle = "${manga.authors.firstOrNull().orEmpty()} · ${FileSize.BYTES.format(this@StoredEbooksActivity, bytes)}\n${getString(R.string.stored_book_progress, (progress * 100).toInt().coerceIn(0, 100))}"
					EbookRow(manga, subtitle, cover, bytes, progress,
						history?.updatedAt?.toEpochMilli() ?: 0L, archive.lastModified())
				}
			}
			displayRows()
		}
	}

	private fun showReadingRecords() {
		lifecycleScope.launch {
			recordsMode = true
			setTitle(R.string.reading_records_title)
			viewBinding.toolbar.title = getString(R.string.reading_records_title)
			allRows = withContext(Dispatchers.IO) {
				val mangas = database.getMangaDao().findAllBySource(LocalMangaSource.name).map { it.toManga() }.filter { it.epubId() != null }
				val durations = database.getStatsDao().getDurationStats(0L, null, emptySet()).mapKeys { it.key.id }
				mangas.map { manga ->
					val id = requireNotNull(manga.epubId())
					val progress = database.getHistoryDao().findProgress(manga.id) ?: 0f
					val duration = durations[manga.id] ?: 0L
					val stored = novels.store.file(id).isFile
					val minutes = TimeUnit.MILLISECONDS.toMinutes(duration)
					val time = if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"
					val availability = if (stored) getString(R.string.stored_books_on_device) else getString(R.string.reading_records_not_stored)
					val subtitle = "${manga.authors.firstOrNull().orEmpty()} · ${getString(R.string.stored_book_progress, (progress * 100).toInt().coerceIn(0, 100))}\n$time · $availability"
					EbookRow(manga, subtitle, novels.store.historicalCover(id), progress = progress, duration = duration, stored = stored)
				}
			}
			filterIndex = 0
			sortIndex = if (recordsMode) 4 else 5
			displayRows()
		}
	}

	private fun displayRows() {
		val filtered = when (filterIndex) {
			1 -> allRows.filter { it.progress >= 0.99999f }
			2 -> allRows.filter { it.progress > 0f && it.progress < 0.99999f }
			3 -> allRows.filter { it.progress <= 0f }
			else -> allRows
		}
		val rows = if (recordsMode) when (sortIndex) {
			0 -> filtered.sortedByDescending { it.duration }
			1 -> filtered.sortedBy { it.duration }
			2 -> filtered.sortedByDescending { it.progress }
			3 -> filtered.sortedBy { it.progress }
			else -> filtered.sortedBy { it.manga.title.lowercase() }
		} else when (sortIndex) {
			0 -> filtered.sortedByDescending { it.bytes }
			1 -> filtered.sortedBy { it.bytes }
			2 -> filtered.sortedByDescending { it.lastRead }
			3 -> filtered.sortedBy { if (it.lastRead == 0L) Long.MIN_VALUE else it.lastRead }
			4 -> filtered.sortedByDescending { it.importedAt }
			else -> filtered.sortedBy { it.manga.title.lowercase() }
		}
		adapter.submitList(rows)
		if (rows.isEmpty()) {
			viewBinding.emptyView.setText(if (recordsMode) R.string.reading_records_empty else R.string.stored_books_empty)
			viewBinding.emptyView.visibility = View.VISIBLE
			viewBinding.recyclerView.visibility = View.GONE
		} else {
			viewBinding.emptyView.visibility = View.GONE
			viewBinding.recyclerView.visibility = View.VISIBLE
		}
	}

	private fun showChoices(choices: Array<String>, isFilter: Boolean) {
		val toolbar = viewBinding.toolbar
		val popup = PopupMenu(this, toolbar)
		choices.forEachIndexed { index, label -> popup.menu.add(Menu.NONE, index, index, label) }
		popup.setOnMenuItemClickListener { item ->
			if (isFilter) filterIndex = item.itemId else sortIndex = item.itemId
			displayRows()
			true
		}
		popup.show()
	}

	private fun confirmRemoval(mode: ActionMode?) {
		val ids = selectionController.snapshot()
		val chosen = allRows.filter { it.manga.id in ids }
		if (chosen.isEmpty()) return
		val size = FileSize.BYTES.format(this, chosen.sumOf { it.bytes })
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.stored_books_remove_title)
			.setMessage(getString(R.string.stored_books_remove_message, chosen.size, size))
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.remove) { _, _ ->
				mode?.finish()
				lifecycleScope.launch {
					withContext(Dispatchers.IO) { chosen.forEach { localManga.delete(it.manga) } }
					Toast.makeText(this@StoredEbooksActivity, R.string.stored_books_removed, Toast.LENGTH_SHORT).show()
					loadBooks()
				}
			}.show()
	}

	private fun confirmRecordDeletion(mode: ActionMode?) {
		val ids = selectionController.snapshot()
		val chosen = allRows.filter { it.manga.id in ids }
		if (chosen.isEmpty()) return
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.reading_records_delete_title)
			.setMessage(getString(R.string.reading_records_delete_message, chosen.joinToString { it.manga.title }))
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(R.string.reading_records_delete) { _, _ ->
				mode?.finish()
				lifecycleScope.launch {
					chosen.forEach { novels.permanentlyDeleteRecord(it.manga) }
					Toast.makeText(this@StoredEbooksActivity, R.string.reading_records_deleted, Toast.LENGTH_SHORT).show()
					showReadingRecords()
				}
			}.show()
	}

	override fun onSelectionChanged(controller: ListSelectionController, count: Int) {
		viewBinding.recyclerView.invalidateItemDecorations()
	}

	override fun onCreateActionMode(controller: ListSelectionController, menuInflater: MenuInflater, menu: Menu): Boolean {
		menuInflater.inflate(R.menu.mode_epub_selection, menu)
		return true
	}

	override fun onPrepareActionMode(controller: ListSelectionController, mode: ActionMode?, menu: Menu): Boolean {
		val selectedRows = allRows.filter { it.manga.id in controller.peekCheckedIds() }
		mode?.title = if (recordsMode) getString(R.string.reading_records_selected, selectedRows.size)
		else getString(R.string.stored_books_selected, selectedRows.size, FileSize.BYTES.format(this, selectedRows.sumOf { it.bytes }))
		menu.findItem(R.id.action_remove_epub_books)?.isVisible = !recordsMode
		menu.findItem(R.id.action_delete_epub_records)?.isVisible = recordsMode
		menu.findItem(R.id.action_select_all)?.isVisible = adapter.currentList.any { it.manga.id !in controller.peekCheckedIds() }
		return true
	}

	override fun onActionItemClicked(controller: ListSelectionController, mode: ActionMode?, item: MenuItem): Boolean = when (item.itemId) {
		R.id.action_select_all -> {
			controller.addAll(adapter.currentList.map { it.manga.id })
			true
		}
		R.id.action_remove_epub_books -> { confirmRemoval(mode); true }
		R.id.action_delete_epub_records -> { confirmRecordDeletion(mode); true }
		else -> false
	}

	private class EbookAdapter(
		private val imageLoader: ImageLoader,
		private val onClick: (EbookRow) -> Unit,
		private val onLongClick: (EbookRow, View) -> Boolean,
	) : ListAdapter<EbookRow, EbookAdapter.Holder>(DIFF) {

		init {
			setHasStableIds(true)
		}

		override fun getItemId(position: Int): Long = getItem(position).manga.id

		override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): Holder {
			val row = android.view.LayoutInflater.from(parent.context).inflate(R.layout.item_epub_record, parent, false)
			return Holder(row)
		}

		override fun onBindViewHolder(holder: Holder, position: Int) {
			val row = getItem(position)
			holder.title.text = row.manga.title
			holder.subtitle.text = row.subtitle
			holder.cover.setImageDrawable(null)
			row.cover?.let { file -> imageLoader.enqueue(ImageRequest.Builder(holder.itemView.context).data(file).target(ImageViewTarget(holder.cover)).build()) }
			holder.itemView.setOnClickListener { onClick(row) }
			holder.itemView.setOnLongClickListener { onLongClick(row, it) }
		}

		class Holder(itemView: View) : RecyclerView.ViewHolder(itemView) {
			val cover: android.widget.ImageView = itemView.findViewById(R.id.imageView_cover)
			val title: TextView = itemView.findViewById(R.id.textView_title)
			val subtitle: TextView = itemView.findViewById(R.id.textView_subtitle)
		}

		companion object {
			val DIFF = object : DiffUtil.ItemCallback<EbookRow>() {
				override fun areItemsTheSame(oldItem: EbookRow, newItem: EbookRow) = oldItem.manga.id == newItem.manga.id
				override fun areContentsTheSame(oldItem: EbookRow, newItem: EbookRow) = oldItem == newItem
			}
		}
	}
}
