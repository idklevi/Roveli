package org.koitharu.kotatsu.backups.data

import androidx.collection.ArrayMap
import androidx.room.withTransaction
import dagger.Reusable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.collectIndexed
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.serializer
import org.json.JSONArray
import org.json.JSONObject
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import org.koitharu.kotatsu.backups.data.model.BackupIndex
import org.koitharu.kotatsu.backups.data.model.BookmarkBackup
import org.koitharu.kotatsu.backups.data.model.CategoryBackup
import org.koitharu.kotatsu.backups.data.model.FavouriteBackup
import org.koitharu.kotatsu.backups.data.model.DismissedBackup
import org.koitharu.kotatsu.backups.data.model.HiddenImageBackup
import org.koitharu.kotatsu.backups.data.model.HistoryBackup
import org.koitharu.kotatsu.backups.data.model.MangaBackup
import org.koitharu.kotatsu.core.db.entity.MangaPrefsEntity
import org.koitharu.kotatsu.core.db.entity.RestoreCommitEntity
import org.koitharu.kotatsu.backups.data.model.ScrobblingBackup
import org.koitharu.kotatsu.backups.data.model.SourceBackup
import org.koitharu.kotatsu.backups.data.model.StatisticBackup
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.CompositeResult
import org.koitharu.kotatsu.core.util.progress.Progress
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.filter.data.PersistableFilter
import org.koitharu.kotatsu.filter.data.SavedFiltersRepository
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.data.TapGridSettings
import org.koitharu.kotatsu.discover.data.DiscoverDismissals
import org.koitharu.kotatsu.reader.data.erase.HiddenImagesRepository
import org.koitharu.kotatsu.sourcescore.data.CommunitySettings
import org.koitharu.kotatsu.novels.epubId
import java.io.InputStream
import java.io.OutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject

@Reusable
class BackupRepository @Inject constructor(
    private val database: MangaDatabase,
    private val settings: AppSettings,
    private val tapGridSettings: TapGridSettings,
    private val mangaSourcesRepository: MangaSourcesRepository,
    private val savedFiltersRepository: SavedFiltersRepository,
    /** Retained for constructor compatibility with the backup agent; identity restore is disabled. */
    private val communitySettings: CommunitySettings? = null,
    /** Nullable for the same reason: a backup agent's has no Hilt graph, and writes an empty section. */
    private val hiddenImages: HiddenImagesRepository? = null,
    /** Nullable for the same reason: a backup agent writes an empty section and restores nothing. */
    private val dismissals: DiscoverDismissals? = null,
    private val novels: org.koitharu.kotatsu.novels.NovelLibraryRepository? = null,
    private val novelBackupState: org.koitharu.kotatsu.novels.NovelBackupState? = null,
    private val localManga: org.koitharu.kotatsu.local.data.LocalMangaRepository? = null,
    @ApplicationContext private val context: Context? = null,
) {
	data class FullBackupSizes(val data: Long, val epub: Long, val manga: Long, val covers: Long, val externalContent: Int)

    private val json = Json {
        allowSpecialFloatingPointValues = true
        coerceInputValues = true
        encodeDefaults = true
        ignoreUnknownKeys = true
        useAlternativeNames = false
    }

    suspend fun createBackup(
        output: ZipOutputStream,
        progress: FlowCollector<Progress>?,
    ) {
        progress?.emit(Progress.INDETERMINATE)
        var commonProgress = Progress(0, BackupSection.entries.size)
        for (section in BackupSection.entries) {
            when (section) {
                BackupSection.INDEX -> output.writeJsonArray(
                    section = BackupSection.INDEX,
                    data = flowOf(BackupIndex()),
                    serializer = serializer(),
                )

                BackupSection.HISTORY -> output.writeJsonArray(
                    section = BackupSection.HISTORY,
                    data = database.getHistoryDao().dump(retainHidden = true).map { row ->
                        HistoryBackup(row, database.metadataOverrides(row.manga.id))
                    },
                    serializer = serializer(),
                )

                BackupSection.CATEGORIES -> output.writeJsonArray(
                    section = BackupSection.CATEGORIES,
                    data = database.getFavouriteCategoriesDao().findAll().asFlow().map { CategoryBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.FAVOURITES -> output.writeJsonArray(
                    section = BackupSection.FAVOURITES,
                    data = database.getFavouritesDao().dump().map { row ->
                        FavouriteBackup(row, database.metadataOverrides(row.manga.id))
                    },
                    serializer = serializer(),
                )

                BackupSection.SETTINGS -> output.writeString(
                    section = BackupSection.SETTINGS,
                    data = dumpSettings(),
                )

                BackupSection.IDENTITY -> output.writeString(
                    section = BackupSection.IDENTITY,
                    // Community identity secrets are credentials. Keep the section for old readers,
                    // but never export the secret in a newly created archive.
                    data = "{}",
                )

                BackupSection.SETTINGS_READER_GRID -> output.writeString(
                    section = BackupSection.SETTINGS_READER_GRID,
                    data = dumpReaderGridSettings(),
                )

                BackupSection.BOOKMARKS -> output.writeJsonArray(
                    section = BackupSection.BOOKMARKS,
                    data = database.getBookmarksDao().dump().map { row ->
                        BookmarkBackup(row.first, row.second, database.metadataOverrides(row.first.manga.id))
                    },
                    serializer = serializer(),
                )

                BackupSection.SOURCES -> output.writeJsonArray(
                    section = BackupSection.SOURCES,
                    data = database.getSourcesDao().dumpEnabled().map { SourceBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.SCROBBLING -> output.writeJsonArray(
                    section = BackupSection.SCROBBLING,
                    data = database.getScrobblingDao().dumpEnabled().map { ScrobblingBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.STATS -> output.writeJsonArray(
                    section = BackupSection.STATS,
                    data = database.getStatsDao().dumpEnabled().map { StatisticBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.HIDDEN_IMAGES -> output.writeJsonArray(
                    section = BackupSection.HIDDEN_IMAGES,
                    data = hiddenImages?.dump().orEmpty().asFlow().map { HiddenImageBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.NOVEL_SERIES -> output.writeJsonArray(
                    section = BackupSection.NOVEL_SERIES,
					serializer = org.koitharu.kotatsu.novels.NovelBackupRecord.serializer(),
					data = (novels?.series?.backupRecords(novels.store)?.map { it.toNovelBackupRecord() }
						?: novelBackupState?.backup()
						?: emptyList()).asFlow(),
                )
                BackupSection.DISMISSED -> output.writeJsonArray(
                    section = BackupSection.DISMISSED,
                    data = dismissals?.get()?.entries.orEmpty().entries.asFlow().map { DismissedBackup.of(it.key, it.value) },
                    serializer = serializer(),
                )

                BackupSection.SAVED_FILTERS -> {
                    val sources = mangaSourcesRepository.getEnabledSources()
                    val filters = sources.flatMap { source ->
                        savedFiltersRepository.getAll(source)
                    }
                    output.writeJsonArray(
                        section = BackupSection.SAVED_FILTERS,
                        data = filters.asFlow(),
                        serializer = serializer(),
                    )
                }
            }
            progress?.emit(commonProgress)
            commonProgress++
        }
        progress?.emit(commonProgress)
    }

    suspend fun estimateFullBackupAssets(includeEpub: Boolean, includeManga: Boolean, includeCovers: Boolean): List<FullBackupArchive.Asset> =
        collectFullBackupAssets(includeEpub, includeManga, includeCovers)

	 suspend fun estimateFullBackupSizes(): FullBackupSizes {
		val assets = collectFullBackupAssets(true, true, true)
		val groups = assets.groupBy { it.category }
		return FullBackupSizes(
			data = estimateMetadataBytes(),
			epub = groups["epub"].orEmpty().sumOf { it.file.length() },
			manga = groups["manga"].orEmpty().sumOf { it.file.length() },
			covers = groups["covers"].orEmpty().sumOf { it.file.length() },
			externalContent = countExternalContent(),
		)
	}

	private suspend fun countExternalContent(): Int {
		val appContext = context ?: return 0
		val roots = buildList {
			add(File(appContext.filesDir, "manga").canonicalFile)
			appContext.getExternalFilesDirs("manga").filterNotNull().forEach { add(it.canonicalFile) }
		}
		var count = 0
		localManga?.getRawListAsFlow()?.collect { item ->
			if (item.manga.epubId() == null && item.file.exists()) {
				val path = item.file.canonicalPath
				if (roots.none { root -> path == root.path || path.startsWith(root.path + File.separator) }) count++
			}
		}
		return count
	}

	private suspend fun estimateMetadataBytes(): Long {
		val counter = CountingOutputStream()
		ZipOutputStream(counter).use { createBackup(it, null) }
		return counter.count
	}

	private class CountingOutputStream : OutputStream() {
		var count = 0L
			private set
		override fun write(value: Int) { count++ }
		override fun write(buffer: ByteArray, offset: Int, length: Int) { count += length }
	}

    suspend fun createFullBackup(
        output: ZipOutputStream,
        progress: FlowCollector<Progress>?,
        includeEpub: Boolean,
        includeManga: Boolean,
        includeCovers: Boolean,
    ) {
        val assets = collectFullBackupAssets(includeEpub, includeManga, includeCovers)
        val manifest = FullBackupArchive.manifest(assets, org.koitharu.kotatsu.BuildConfig.VERSION_NAME, System.currentTimeMillis())
        output.putNextEntry(ZipEntry(FullBackupArchive.MANIFEST_ENTRY))
        output.write(manifest)
        output.closeEntry()
		createBackup(output, progress)
        FullBackupArchive.writeAssets(output, assets, progress)
    }

	fun validateFullBackup(input: ZipInputStream) = FullBackupArchive.validate(input)

	/** Parse selected metadata before the legacy service installs any full-backup files. */
	fun validateRestoreSections(input: ZipInputStream, sections: Set<BackupSection>) {
		var entry = input.nextEntry
		while (entry != null) {
			val section = BackupSection.of(entry)
			if (section in sections) {
				when (section) {
					BackupSection.HISTORY -> input.readJsonArray<HistoryBackup>(serializer()).toList()
					BackupSection.CATEGORIES -> input.readJsonArray<CategoryBackup>(serializer()).toList()
					BackupSection.FAVOURITES -> input.readJsonArray<FavouriteBackup>(serializer()).toList()
					BackupSection.BOOKMARKS -> input.readJsonArray<BookmarkBackup>(serializer()).toList()
					BackupSection.SOURCES -> input.readJsonArray<SourceBackup>(serializer()).toList()
					BackupSection.SCROBBLING -> input.readJsonArray<ScrobblingBackup>(serializer()).toList()
					BackupSection.STATS -> input.readJsonArray<StatisticBackup>(serializer()).toList()
					BackupSection.SETTINGS, BackupSection.SETTINGS_READER_GRID -> input.readMap()
					BackupSection.SAVED_FILTERS -> input.readJsonArray<PersistableFilter>(serializer()).toList()
					BackupSection.HIDDEN_IMAGES -> input.readJsonArray<HiddenImageBackup>(serializer()).toList()
					BackupSection.NOVEL_SERIES -> input.readJsonArray(org.koitharu.kotatsu.novels.NovelBackupRecord.serializer()).toList()
					BackupSection.DISMISSED -> input.readJsonArray<DismissedBackup>(serializer()).toList()
					BackupSection.IDENTITY, BackupSection.INDEX, null -> Unit
				}
			}
			input.closeEntry()
			entry = input.nextEntry
		}
	}

	fun restoreFullBackupAssets(input: ZipInputStream): FullBackupArchive.RestoreSummary {
		val appContext = requireNotNull(context)
		val roots = buildMap {
			put("epub", File(appContext.filesDir, "novel-epubs"))
			put("epub_cover", File(appContext.filesDir, "novel-epubs"))
			put("manga_internal", File(appContext.filesDir, "manga"))
			appContext.getExternalFilesDirs("manga").filterNotNull().forEachIndexed { index, directory ->
				put("manga_external$index", directory)
			}
			appContext.getExternalFilesDir("covers")?.let { put("covers", it) }
		}
		return FullBackupArchive.restoreAssets(input, roots)
	}

    private suspend fun collectFullBackupAssets(
        includeEpub: Boolean,
        includeManga: Boolean,
        includeCovers: Boolean,
    ): List<FullBackupArchive.Asset> {
        val result = ArrayList<FullBackupArchive.Asset>()
        val novelStore = novels?.store
        if (includeEpub && novelStore != null) {
            novelStore.storageDirectory().listFiles().orEmpty().filter { it.isFile && it.extension == "epub" }.forEach { file ->
                result += FullBackupArchive.Asset(file, "files/epub/${file.name}", "epub", file.nameWithoutExtension, "epub:${file.name}")
            }
        }
        if (includeCovers && novelStore != null) {
            novelStore.storageDirectory().listFiles().orEmpty().filter { it.isFile && it.extension == "cover" }.forEach { file ->
                result += FullBackupArchive.Asset(file, "files/covers/epub/${file.name}", "covers", file.nameWithoutExtension, "epub_cover:${file.name}")
            }
        }
        if (includeManga && localManga != null && context != null) {
            val managedRoots = buildList {
                add("manga_internal" to File(context.filesDir, "manga").canonicalFile)
                context.getExternalFilesDirs("manga").filterNotNull().forEachIndexed { index, dir ->
                    add("manga_external$index" to dir.canonicalFile)
                }
            }
            localManga.getRawListAsFlow().collect { item ->
                if (item.manga.epubId() != null || !item.file.exists()) return@collect
                val source = item.file.canonicalFile
                val rootMapping = managedRoots.firstOrNull { (_, root) ->
                    source.path.startsWith(root.path + File.separator) || source == root
                } ?: run {
                    return@collect // external folders remain references; never sweep unrelated user files
                }
                val rootName = item.manga.id.toString()
                if (source.isFile) {
                    val relative = source.relativeTo(rootMapping.second).invariantSeparatorsPath
                    result += FullBackupArchive.Asset(source, "files/manga/$rootName/${source.name}", "manga", rootName, "${rootMapping.first}:$relative")
                } else {
                    source.walkTopDown().filter { it.isFile && !it.isHidden }.forEach { file ->
                        val canonicalFile = file.canonicalFile
                        if (!canonicalFile.path.startsWith(rootMapping.second.path + File.separator)) return@forEach
                        val relative = file.relativeTo(source).invariantSeparatorsPath
                        val targetRelative = canonicalFile.relativeTo(rootMapping.second).invariantSeparatorsPath
                        result += FullBackupArchive.Asset(canonicalFile, "files/manga/$rootName/$relative", "manga", rootName, "${rootMapping.first}:$targetRelative")
                    }
                }
            }
        }
        if (includeCovers && context != null) {
            context.getExternalFilesDir("covers")?.listFiles().orEmpty().filter { it.isFile && !it.isHidden }.forEach { file ->
                result += FullBackupArchive.Asset(file, "files/covers/${file.name}", "covers", null, "covers:${file.name}")
            }
        }
        return result.distinctBy { it.path }.sortedBy { it.path }
    }

    suspend fun restoreBackup(
        input: ZipInputStream,
        sections: Set<BackupSection>,
        progress: FlowCollector<Progress>?,
    ): CompositeResult {
        progress?.emit(Progress.INDETERMINATE)
        var commonProgress = Progress(0, sections.size)
        var entry = input.nextEntry
        var result = CompositeResult.EMPTY
        while (entry != null) {
            val section = BackupSection.of(entry)
            if (section in sections) {
                result += when (section) {
                    BackupSection.INDEX -> CompositeResult.EMPTY // useless in our case
                    BackupSection.HISTORY -> input.readJsonArray<HistoryBackup>(serializer()).restoreToDb {
                        upsertManga(it.manga)
                        getHistoryDao().upsert(it.toEntity())
                    }

                    BackupSection.CATEGORIES -> input.readJsonArray<CategoryBackup>(serializer()).restoreToDb {
                        getFavouriteCategoriesDao().upsert(it.toEntity())
                    }

                    BackupSection.FAVOURITES -> input.readJsonArray<FavouriteBackup>(serializer()).restoreToDb {
                        upsertManga(it.manga)
                        getFavouritesDao().upsert(it.toEntity())
                    }

                    BackupSection.SETTINGS -> input.readMap().let {
                        settings.upsertAll(it)
                        CompositeResult.success()
                    }

                    BackupSection.IDENTITY -> CompositeResult.EMPTY // Legacy credentials require reauthentication.

                    BackupSection.SETTINGS_READER_GRID -> input.readMap().let {
                        tapGridSettings.upsertAll(it)
                        CompositeResult.success()
                    }

                    BackupSection.BOOKMARKS -> input.readJsonArray<BookmarkBackup>(serializer()).restoreToDb {
                        upsertManga(it.manga)
                        getBookmarksDao().upsert(it.bookmarks.map { b -> b.toEntity() })
                    }

                    BackupSection.SOURCES -> input.readJsonArray<SourceBackup>(serializer()).restoreToDb {
                        getSourcesDao().upsert(it.toEntity())
                    }

                    BackupSection.SCROBBLING -> input.readJsonArray<ScrobblingBackup>(serializer()).restoreToDb {
                        getScrobblingDao().upsert(it.toEntity())
                    }

                    BackupSection.STATS -> input.readJsonArray<StatisticBackup>(serializer()).restoreToDb {
                        getStatsDao().upsert(it.toEntity())
                    }

                    BackupSection.SAVED_FILTERS -> input.readJsonArray<PersistableFilter>(serializer())
                        .restoreWithoutTransaction {
                            savedFiltersRepository.save(it)
                        }

                    BackupSection.HIDDEN_IMAGES -> input.readJsonArray<HiddenImageBackup>(serializer())
                        .restoreWithoutTransaction {
                            hiddenImages?.restore(it.toEntity())
                        }

                    // Merged with what is here: a pass already on this device is kept as it is
                    BackupSection.NOVEL_SERIES -> runCatchingCancellable {
						val records = input.readJsonArray(
							org.koitharu.kotatsu.novels.NovelBackupRecord.serializer(),
						).toList()
						if (novels != null) {
							val internal = records.map { it.toSeriesBackupRecord() }
							novels.series.restore(internal)
							novels.series.restoreAssets(internal, novels.store)
						} else novelBackupState?.restore(records)
                    }.let { result ->
                        sequenceOf(result).restoreWithoutTransaction { it.getOrThrow() }
                    }
                    BackupSection.DISMISSED -> input.readJsonArray<DismissedBackup>(serializer())
                        .restoreWithoutTransaction {
                            dismissals?.store?.restore(listOf(it.key to it.entry))
                        }

                    null -> CompositeResult.EMPTY // skip unknown entries
                }
                progress?.emit(commonProgress)
                commonProgress++
            }
            input.closeEntry()
            entry = input.nextEntry
        }
        progress?.emit(commonProgress)
        return result
    }

	/** Restores Room-owned sections as one transaction. The marker commits with the records. */
	internal suspend fun restoreDatabaseSections(
		input: ZipInputStream,
		sections: Set<BackupSection>,
		operationId: String,
		afterFirstWrite: suspend () -> Unit = {},
	) {
		require(operationId.isNotBlank())
		var wrote = false
		database.withTransaction {
			check(database.getRestoreCommitDao().find(operationId) == null) { "Restore already committed" }
			var entry = input.nextEntry
			while (entry != null) {
				val section = BackupSection.of(entry)
				if (section in sections) {
					when (section) {
						BackupSection.HISTORY -> for (item in input.readJsonArray<HistoryBackup>(serializer())) {
							database.upsertManga(item.manga)
							database.getHistoryDao().upsert(item.toEntity())
							if (!wrote) { wrote = true; afterFirstWrite() }
						}
						BackupSection.CATEGORIES -> for (item in input.readJsonArray<CategoryBackup>(serializer())) {
							database.getFavouriteCategoriesDao().upsert(item.toEntity())
							if (!wrote) { wrote = true; afterFirstWrite() }
						}
						BackupSection.FAVOURITES -> for (item in input.readJsonArray<FavouriteBackup>(serializer())) {
							database.upsertManga(item.manga)
							database.getFavouritesDao().upsert(item.toEntity())
							if (!wrote) { wrote = true; afterFirstWrite() }
						}
						BackupSection.BOOKMARKS -> for (item in input.readJsonArray<BookmarkBackup>(serializer())) {
							database.upsertManga(item.manga)
							database.getBookmarksDao().upsert(item.bookmarks.map { it.toEntity() })
							if (!wrote) { wrote = true; afterFirstWrite() }
						}
						BackupSection.SOURCES -> for (item in input.readJsonArray<SourceBackup>(serializer())) {
							database.getSourcesDao().upsert(item.toEntity())
							if (!wrote) { wrote = true; afterFirstWrite() }
						}
						BackupSection.SCROBBLING -> for (item in input.readJsonArray<ScrobblingBackup>(serializer())) {
							database.getScrobblingDao().upsert(item.toEntity())
							if (!wrote) { wrote = true; afterFirstWrite() }
						}
						BackupSection.STATS -> for (item in input.readJsonArray<StatisticBackup>(serializer())) {
							database.getStatsDao().upsert(item.toEntity())
							if (!wrote) { wrote = true; afterFirstWrite() }
						}
						else -> Unit // Other stores are restored separately by the coordinator.
					}
				}
				input.closeEntry()
				entry = input.nextEntry
			}
			database.getRestoreCommitDao().insert(RestoreCommitEntity(operationId, System.currentTimeMillis()))
		}
	}

    private suspend fun <T> ZipOutputStream.writeJsonArray(
        section: BackupSection,
        data: Flow<T>,
        serializer: SerializationStrategy<T>,
    ) {
        data.onStart {
            putNextEntry(ZipEntry(section.entryName))
            write("[")
        }.onCompletion { error ->
            if (error == null) {
                write("]")
            }
            closeEntry()
            flush()
        }.collectIndexed { index, value ->
            if (index > 0) {
                write(",")
            }
            json.encodeToStream(serializer, value, this)
        }
    }

    private fun <T> InputStream.readJsonArray(
        serializer: DeserializationStrategy<T>,
    ): Sequence<T> = json.decodeToSequence(this, serializer, DecodeSequenceMode.ARRAY_WRAPPED)

    private fun InputStream.readMap(): Map<String, Any?> {
        val jo = JSONArray(readString()).getJSONObject(0)
        val map = ArrayMap<String, Any?>(jo.length())
        val keys = jo.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            map[key] = jo.get(key)
        }
        return map
    }

    private fun ZipOutputStream.writeString(
        section: BackupSection,
        data: String,
    ) {
        putNextEntry(ZipEntry(section.entryName))
        try {
            write("[")
            write(data)
            write("]")
        } finally {
            closeEntry()
            flush()
        }
    }

    private fun OutputStream.write(str: String) = write(str.toByteArray())

    private fun InputStream.readString(): String = readBytes().decodeToString()

    private fun dumpSettings(): String {
        val map = settings.getAllValues().toMutableMap()
        map.remove(AppSettings.KEY_APP_PASSWORD)
        map.remove(AppSettings.KEY_PROXY_PASSWORD)
        map.remove(AppSettings.KEY_PROXY_LOGIN)
        map.remove(AppSettings.KEY_INCOGNITO_MODE)
        map.keys.filter { key ->
            val normalized = key.lowercase()
            normalized.contains("token") || normalized.contains("secret") ||
                normalized.contains("password") || normalized.contains("authorization") ||
                normalized.contains("cookie")
        }.forEach(map::remove)
        return JSONObject(map).toString()
    }

    private fun dumpReaderGridSettings(): String {
        return JSONObject(tapGridSettings.getAllValues()).toString()
    }

    private suspend fun MangaDatabase.upsertManga(manga: MangaBackup) {
        val tags = manga.tags.map { it.toEntity() }
        getTagsDao().upsert(tags)
        getMangaDao().upsert(manga.toEntity(), tags)
		manga.metadataOverrides?.let { overrides ->
			val dao = getPreferencesDao()
			val preferences = dao.find(manga.id) ?: MangaPrefsEntity(
				mangaId = manga.id,
				mode = -1,
				cfBrightness = 0f,
				cfContrast = 0f,
				cfInvert = false,
				cfGrayscale = false,
				cfBookEffect = false,
				titleOverride = null,
				coverUrlOverride = null,
				contentRatingOverride = null,
			)
			dao.upsert(preferences.copy(
				titleOverride = overrides.title,
				coverUrlOverride = overrides.coverUrl,
				authorOverride = overrides.author,
				descriptionOverride = overrides.description,
			))
		}
    }

	private suspend fun MangaDatabase.metadataOverrides(mangaId: Long) =
		getPreferencesDao().find(mangaId)?.let {
			MangaBackup.MetadataOverrides(it.authorOverride, it.descriptionOverride, it.titleOverride, it.coverUrlOverride)
		} ?: MangaBackup.MetadataOverrides(null, null, null, null)

    private suspend inline fun <T> Sequence<T>.restoreToDb(crossinline block: suspend MangaDatabase.(T) -> Unit): CompositeResult {
        return fold(CompositeResult.EMPTY) { result, item ->
            result + runCatchingCancellable {
                database.withTransaction {
                    database.block(item)
                }
            }
        }
    }

    private suspend inline fun <T> Sequence<T>.restoreWithoutTransaction(crossinline block: suspend (T) -> Unit): CompositeResult {
        return fold(CompositeResult.EMPTY) { result, item ->
            result + runCatchingCancellable {
                block(item)
            }
        }
    }
}

private fun org.koitharu.kotatsu.novels.NovelSeriesDatabase.BackupRecord.toNovelBackupRecord() =
	org.koitharu.kotatsu.novels.NovelBackupRecord(
		name, cover, book, volume, position, title, author, description, language, publisher, publicationDate, isbn, coverData, preferences,
		originalFormat, providerId, sourceUrl,
	)

private fun org.koitharu.kotatsu.novels.NovelBackupRecord.toSeriesBackupRecord() =
	org.koitharu.kotatsu.novels.NovelSeriesDatabase.BackupRecord(
		name, cover, book, volume, position, title, author, description, language, publisher, publicationDate, isbn, coverData, preferences,
		originalFormat, providerId, sourceUrl,
	)
