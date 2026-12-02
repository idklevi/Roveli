package org.koitharu.kotatsu.novels.catalog

import android.os.Bundle
import android.view.View
import androidx.core.view.WindowInsetsCompat
import android.view.Menu
import android.view.MenuItem
import androidx.appcompat.widget.SearchView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.core.view.updatePadding
import android.widget.TextView
import android.widget.LinearLayout
import androidx.core.view.setPadding
import androidx.lifecycle.lifecycleScope
import androidx.activity.result.contract.ActivityResultContracts
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.ReaderIntent
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.databinding.ActivityEbookCatalogBinding
import org.koitharu.kotatsu.databinding.ItemMangaListBinding
import org.koitharu.kotatsu.novels.NovelLibraryRepository
import org.koitharu.kotatsu.settings.SettingsActivity
import java.util.concurrent.TimeUnit
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import javax.inject.Inject

@AndroidEntryPoint
class EbookCatalogActivity : BaseActivity<ActivityEbookCatalogBinding>() {

	@Inject lateinit var providerRegistry: EbookProviderRegistry
	@Inject lateinit var sourceSettings: EbookSourceSettings
	@Inject lateinit var novels: NovelLibraryRepository

	private lateinit var catalogBinding: ActivityEbookCatalogBinding
	private lateinit var status: TextView
	private lateinit var resultAdapter: EbookResultAdapter
	private lateinit var batchPicker: androidx.activity.result.ActivityResultLauncher<Array<String>>
	private var queryText = ""
	private var observedBookId: Int? = null
	private var activeBook: EbookRecord? = null
	private var didOpenReader = false
	private var preferredLanguage: String? = "en"
	private var searchJob: Job? = null
	private var searchInProgress = false
	private var downloadInProgress = false
	private var canRetryDownload = false

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		title = getString(R.string.ebook_catalog_title)
		catalogBinding = ActivityEbookCatalogBinding.inflate(layoutInflater)
		setContentView(catalogBinding)
		setDisplayHomeAsUp(true, false)
		status = catalogBinding.status
		resultAdapter = EbookResultAdapter(::showDetails)
		catalogBinding.recyclerView.apply {
			layoutManager = LinearLayoutManager(this@EbookCatalogActivity)
			adapter = resultAdapter
		}
		batchPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
			if (uri != null) lifecycleScope.launch {
				val contents = withContext(Dispatchers.IO) { contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty() }
				val items = EbookBatchList.parse(contents)
				items.forEach { item -> enqueueBatchItem(item) }
				status.text = getString(if (items.isEmpty()) R.string.ebook_import_list_empty else R.string.ebook_import_list_queued, items.size)
				status.visibility = View.VISIBLE
			}
		}
		queryText = savedInstanceState?.getString(STATE_QUERY).orEmpty()
		preferredLanguage = getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_LANGUAGE, "en").let { if (it == "*") null else it }
		val bookId = savedInstanceState?.getInt(STATE_BOOK_ID, -1)?.takeIf { it > 0 }
		if (bookId != null) {
			observedBookId = bookId
			observeDownload(bookId)
		}
		savedInstanceState?.let { state ->
			didOpenReader = state.getBoolean(STATE_DID_OPEN_READER, false)
			val id = state.getInt(STATE_ACTIVE_ID, -1)
			val url = state.getString(STATE_ACTIVE_URL)
			if (id > 0 && url != null) activeBook = EbookRecord(id, state.getString(STATE_ACTIVE_TITLE).orEmpty(), state.getString(STATE_ACTIVE_AUTHOR).orEmpty(), "en", null, url)
		}
	}

	private fun searchBooks() {
		val text = queryText.trim()
		if (text.isEmpty()) { status.text = getString(R.string.ebook_search_required); status.visibility = View.VISIBLE; return }
		searchJob?.cancel()
		searchInProgress = true
		canRetryDownload = false
		catalogBinding.progress.visibility = View.VISIBLE
		status.visibility = View.VISIBLE
		invalidateOptionsMenu()
		status.text = getString(R.string.ebook_searching)
		resultAdapter.submitList(emptyList())
		val providers = providerRegistry.providers.filter { it.id in sourceSettings.enabledProviderIds(providerRegistry.providers) }
		if (providers.isEmpty()) {
			searchInProgress = false
			catalogBinding.progress.visibility = View.GONE
			status.text = getString(R.string.ebook_sources_enable_prompt)
			invalidateOptionsMenu()
			return
		}
		searchJob = lifecycleScope.launch {
			val seen = HashSet<String>()
			val foundBooks = ArrayList<EbookRecord>()
			val failures = ArrayList<String>()
			val scopeNotes = linkedSetOf<String>()
			var failed = 0
			var succeeded = 0
			try {
				coroutineScope {
					val outcomes = Channel<ProviderSearchResult>(Channel.UNLIMITED)
					providers.forEach { provider -> launch(Dispatchers.IO) {
						val outcome = try {
							ProviderSearchResult(provider, withTimeout(32_000) { provider.search(text, preferredLanguage) }, null, false)
						} catch (e: TimeoutCancellationException) {
							ProviderSearchResult(provider, emptyList(), "Timed out", true)
						} catch (e: CancellationException) {
							throw e
						} catch (e: Exception) {
							val timedOut = e is SocketTimeoutException || e is InterruptedIOException && e.message?.contains("timeout", true) == true
							ProviderSearchResult(provider, emptyList(), if (timedOut) "Timed out" else e.message ?: "Request failed", timedOut)
						}
						outcomes.send(outcome)
					} }
					repeat(providers.size) {
						val outcome = outcomes.receive()
						if (outcome.error == null) {
							succeeded++
							outcome.provider.searchScopeNote?.let(scopeNotes::add)
							outcome.books.forEach { book ->
								val key = "${book.title.trim().lowercase()}|${book.author.trim().lowercase()}"
									if (seen.add(key)) foundBooks += book
							}
						} else {
							failed++
							failures += "${outcome.provider.displayName}: ${outcome.error}"
						}
						status.text = getString(R.string.ebook_search_source_progress, outcome.provider.displayName,
							outcome.error ?: getString(R.string.ebook_result_count, outcome.books.size), succeeded + failed, providers.size)
					}
					outcomes.close()
				}
				resultAdapter.submitList(foundBooks)
				val summary = when {
					seen.isEmpty() && failed == 0 -> getString(R.string.ebook_no_results)
					seen.isEmpty() -> getString(R.string.ebook_search_failed_sources, failed, failures.joinToString("\n"))
					failed > 0 -> getString(R.string.ebook_results_failed_sources, seen.size, failed, failures.joinToString("\n"))
					else -> getString(R.string.ebook_result_count, seen.size)
				}
			status.text = if (scopeNotes.isEmpty()) summary else getString(
				R.string.ebook_search_summary_with_notes,
				summary,
				scopeNotes.joinToString("\n"),
			)
			} catch (e: CancellationException) {
				status.text = getString(R.string.ebook_search_cancelled)
				throw e
			} finally {
				if (searchJob === coroutineContext[Job]) {
					searchInProgress = false
					catalogBinding.progress.visibility = View.GONE
					invalidateOptionsMenu()
				}
			}
		}
	}

	private data class ProviderSearchResult(
		val provider: EbookProvider,
		val books: List<EbookRecord>,
		val error: String?,
		val timedOut: Boolean,
	)

	private fun showDetails(book: EbookRecord) {
		val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24)) }
		container.addView(TextView(this).apply { text = book.title; textSize = 21f })
		container.addView(TextView(this).apply { text = book.author; setPadding(0, dp(8), 0, 0) })
		container.addView(TextView(this).apply {
			text = getString(R.string.ebook_detail_source, book.providerName, book.language.uppercase(), book.formats.joinToString().ifBlank { getString(R.string.ebook_online_access) })
			setPadding(0, dp(8), 0, dp(8))
		})
		book.description?.let { container.addView(TextView(this).apply { text = it; setPadding(0, dp(8), 0, dp(8)) }) }
		androidx.appcompat.app.AlertDialog.Builder(this).setTitle(R.string.ebook_book_details).setView(container)
			.setNegativeButton(android.R.string.cancel, null)
			.setPositiveButton(if (book.downloadAuthorized && book.epubUrl != null) R.string.ebook_download else R.string.ebook_open_source) { _, _ ->
				if (book.downloadAuthorized && book.epubUrl != null) enqueueDownload(book)
				else book.officialUrl?.let {
					val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(it))
					startActivity(android.content.Intent.createChooser(intent, getString(R.string.ebook_open_source)))
				}
			}.show()
	}

	private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

	private class EbookResultAdapter(
		private val onClick: (EbookRecord) -> Unit,
	) : ListAdapter<EbookRecord, EbookResultAdapter.Holder>(DIFF) {
		override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): Holder =
			Holder(ItemMangaListBinding.inflate(android.view.LayoutInflater.from(parent.context), parent, false), onClick)

		override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

		class Holder(
			private val binding: ItemMangaListBinding,
			private val onClick: (EbookRecord) -> Unit,
		) : RecyclerView.ViewHolder(binding.root) {
			fun bind(book: EbookRecord) {
				binding.textViewTitle.text = book.title
				binding.textViewSubtitle.text = listOfNotNull(book.author.takeIf(String::isNotBlank), book.providerName, book.formats.joinToString().ifBlank { null }).joinToString(" · ")
				binding.imageViewCover.setImageAsync(book.coverUrl, UnknownMangaSource)
				binding.root.setOnClickListener { onClick(book) }
			}
		}

		private companion object {
			val DIFF = object : DiffUtil.ItemCallback<EbookRecord>() {
				override fun areItemsTheSame(old: EbookRecord, new: EbookRecord) = old.providerId == new.providerId && old.id == new.id
				override fun areContentsTheSame(old: EbookRecord, new: EbookRecord) = old == new
			}
		}
	}

	private fun enqueueDownload(book: EbookRecord) {
		if (!book.downloadAuthorized || book.epubUrl == null) return
		activeBook = book
		val request = OneTimeWorkRequestBuilder<EbookDownloadWorker>()
			.setInputData(androidx.work.workDataOf(EbookDownloadWorker.KEY_URL to book.epubUrl, EbookDownloadWorker.KEY_BOOK_ID to book.id, EbookDownloadWorker.KEY_PROVIDER_ID to book.providerId))
			.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
			.setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 20, TimeUnit.SECONDS)
			.addTag("ebook-download").addTag("ebook:${book.providerId}:${book.id}").build()
		WorkManager.getInstance(this).enqueueUniqueWork("ebook:${book.providerId}:${book.id}", ExistingWorkPolicy.KEEP, request)
		observeDownload(book.id)
	}

	private fun enqueueBatchItem(item: EbookBatchItem) {
		val work = OneTimeWorkRequestBuilder<EbookDownloadWorker>()
			.setInputData(androidx.work.workDataOf(EbookDownloadWorker.KEY_URL to item.url, EbookDownloadWorker.KEY_BOOK_ID to item.id, EbookDownloadWorker.KEY_PROVIDER_ID to item.providerId))
			.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
			.setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 20, TimeUnit.SECONDS)
			.addTag("ebook-download").addTag("ebook:${item.providerId}:${item.id}").build()
		WorkManager.getInstance(this).enqueueUniqueWork("ebook:${item.providerId}:${item.id}", ExistingWorkPolicy.KEEP, work)
	}

	private fun observeDownload(bookId: Int) {
		observedBookId = bookId
		WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData("ebook:${activeBook?.providerId ?: GutenbergCatalog.ID}:$bookId").observe(this) { infos ->
			val info = infos?.firstOrNull { !it.state.isFinished } ?: infos?.lastOrNull() ?: return@observe
			when (info.state) {
				WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED -> {
				catalogBinding.progress.visibility = View.VISIBLE
				downloadInProgress = true
				canRetryDownload = false
					val total = info.progress.getLong("total", -1L)
				catalogBinding.progress.isIndeterminate = total <= 0
					if (total > 0) {
						catalogBinding.progress.max = 100
						catalogBinding.progress.progress = ((info.progress.getLong("bytes", 0L) * 100) / total).toInt().coerceIn(0, 100)
					}
					status.text = getString(R.string.ebook_downloading)
					status.visibility = View.VISIBLE
					invalidateOptionsMenu()
				}
				WorkInfo.State.FAILED -> {
					catalogBinding.progress.visibility = View.GONE
					downloadInProgress = false
					canRetryDownload = activeBook != null
					status.text = getString(R.string.ebook_download_failed_retry)
					invalidateOptionsMenu()
				}
				WorkInfo.State.CANCELLED -> {
					catalogBinding.progress.visibility = View.GONE
					downloadInProgress = false
					canRetryDownload = activeBook != null
					status.text = getString(R.string.ebook_download_cancelled)
					invalidateOptionsMenu()
				}
				WorkInfo.State.SUCCEEDED -> {
					catalogBinding.progress.visibility = View.GONE
					downloadInProgress = false
					canRetryDownload = false
					invalidateOptionsMenu()
					val idString = info.outputData.getString(EbookDownloadWorker.KEY_IMPORTED_ID)
					if (idString == null) { status.text = getString(R.string.ebook_import_failed); return@observe }
					status.text = if (didOpenReader) getString(R.string.ebook_download_complete) else getString(R.string.ebook_opening_reader)
					if (!didOpenReader) {
						didOpenReader = true
						lifecycleScope.launch {
							val manga = withContext(Dispatchers.IO) { novels.mangaForBookId(idString) }
							startActivity(ReaderIntent.Builder(this@EbookCatalogActivity).manga(manga).build().intent)
						}
					}
				}
				else -> Unit
			}
		}
	}

	override fun onSaveInstanceState(outState: Bundle) {
		outState.putString(STATE_QUERY, queryText)
		observedBookId?.let { outState.putInt(STATE_BOOK_ID, it) }
		outState.putBoolean(STATE_DID_OPEN_READER, didOpenReader)
		activeBook?.let { book ->
			outState.putInt(STATE_ACTIVE_ID, book.id); outState.putString(STATE_ACTIVE_URL, book.epubUrl)
			outState.putString(STATE_ACTIVE_TITLE, book.title); outState.putString(STATE_ACTIVE_AUTHOR, book.author)
		}
		super.onSaveInstanceState(outState)
	}

	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		menuInflater.inflate(R.menu.opt_ebook_catalog, menu)
		val searchItem = menu.findItem(R.id.action_search)
		val searchView = searchItem.actionView as SearchView
		searchView.queryHint = getString(R.string.ebook_search_hint)
		searchView.setQuery(queryText, false)
		searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
			override fun onQueryTextSubmit(query: String?): Boolean {
				queryText = query.orEmpty()
				searchBooks()
				searchItem.collapseActionView()
				return true
			}
			override fun onQueryTextChange(newText: String?): Boolean {
				queryText = newText.orEmpty()
				return true
			}
		})
		menu.findItem(R.id.action_ebook_language).title = getString(
			R.string.ebook_language_filter,
			preferredLanguage ?: getString(R.string.ebook_all_languages),
		)
		return true
	}

	override fun onPrepareOptionsMenu(menu: Menu): Boolean {
		menu.findItem(R.id.action_ebook_cancel)?.isVisible = searchInProgress || downloadInProgress
		menu.findItem(R.id.action_ebook_retry)?.isVisible = canRetryDownload
		return super.onPrepareOptionsMenu(menu)
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean {
		return when (item.itemId) {
			R.id.action_ebook_import_list -> {
				batchPicker.launch(arrayOf("text/plain", "text/*"))
				true
			}
			R.id.action_ebook_sources -> {
				startActivity(android.content.Intent(this, SettingsActivity::class.java).setAction(AppRouter.ACTION_EBOOK_SOURCES))
				true
			}
			R.id.action_ebook_cancel -> {
				if (searchInProgress) {
					searchJob?.cancel()
					searchInProgress = false
					catalogBinding.progress.visibility = View.GONE
					status.text = getString(R.string.ebook_search_cancelled)
				} else {
					observedBookId?.let { WorkManager.getInstance(this).cancelUniqueWork("ebook:${activeBook?.providerId ?: GutenbergCatalog.ID}:$it") }
				}
				invalidateOptionsMenu()
				true
			}
			R.id.action_ebook_retry -> {
				activeBook?.let(::enqueueDownload)
				true
			}
			R.id.action_ebook_language -> {
				showLanguageDialog()
				true
			}
			else -> super.onOptionsItemSelected(item)
		}
	}

	private fun showLanguageDialog() {
		val labels = arrayOf(getString(R.string.ebook_all_languages), "English", "Spanish", "French", "German")
		val values = arrayOf<String?>(null, "en", "es", "fr", "de")
		val selected = values.indexOf(preferredLanguage).coerceAtLeast(0)
		androidx.appcompat.app.AlertDialog.Builder(this).setTitle(R.string.ebook_language_filter_title)
			.setSingleChoiceItems(labels, selected) { dialog, which ->
				preferredLanguage = values[which]
				getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PREF_LANGUAGE, preferredLanguage ?: "*").apply()
				dialog.dismiss()
				invalidateOptionsMenu()
				if (queryText.isNotBlank()) searchBooks()
			}.setNegativeButton(android.R.string.cancel, null).show()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
		catalogBinding.appbar.updatePadding(left = bars.left, top = bars.top, right = bars.right)
		catalogBinding.recyclerView.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
		return WindowInsetsCompat.CONSUMED
	}

	companion object {
		private const val STATE_QUERY = "ebook_query"
		private const val STATE_BOOK_ID = "ebook_book_id"
		private const val STATE_ACTIVE_ID = "ebook_active_id"
		private const val STATE_ACTIVE_URL = "ebook_active_url"
		private const val STATE_ACTIVE_TITLE = "ebook_active_title"
		private const val STATE_ACTIVE_AUTHOR = "ebook_active_author"
		private const val STATE_DID_OPEN_READER = "ebook_did_open_reader"
		private const val PREFS = "ebook-catalog"
		private const val PREF_LANGUAGE = "gutenberg-language"
	}
}
