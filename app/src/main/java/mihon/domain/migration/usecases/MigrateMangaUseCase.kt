package mihon.domain.migration.usecases

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.EnhancedTracker
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.CancellationException
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.toChapterUpdate
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import java.time.Instant

class MigrateMangaUseCase(
    private val sourcePreferences: SourcePreferences,
    private val trackerManager: TrackerManager,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val updateManga: UpdateManga,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val updateChapter: UpdateChapter,
    private val getCategories: GetCategories,
    private val setMangaCategories: SetMangaCategories,
    private val getTracks: GetTracks,
    private val insertTrack: InsertTrack,
    private val coverCache: CoverCache,
    private val updateMangaFromRemote: UpdateMangaFromRemote,
    // KMK -->
    private val getHistory: GetHistory,
    private val upsertHistory: UpsertHistory,
    private val getManga: GetManga,
    private val getMigrationDuplicates: GetMigrationDuplicates,
    // KMK <--
) {
    private val enhancedServices by lazy { trackerManager.trackers.filterIsInstance<EnhancedTracker>() }

    suspend operator fun invoke(
        current: Manga,
        target: Manga,
        replace: Boolean,
        // KMK -->
        presetFlags: Set<MigrationFlag>? = null,
        onDuplicatesRemoved: (List<Long>) -> Unit = {},
        // KMK <--
        // SY -->
        throttleFunc: suspend () -> Unit = {},
        // SY <--
    ) {
        val targetSource = sourceManager.get(target.source) ?: return
        val currentSource = sourceManager.get(current.source)
        val flags = /* KMK --> */ presetFlags ?: /* KMK <-- */ sourcePreferences.migrationFlags.get()

        try {
            // KMK -->
            val freshCurrent = getManga.await(current.id) ?: current
            val freshTarget = getManga.await(target.id) ?: target
            val removeDuplicates = replace && MigrationFlag.REMOVE_DUPLICATES in flags
            val duplicatesToRemove = if (removeDuplicates) {
                getMigrationDuplicates(freshCurrent, freshTarget).duplicates
            } else {
                emptyList()
            }
            val isMergingExistingTarget = freshTarget.favorite
            val shouldMergeSources = isMergingExistingTarget || duplicatesToRemove.isNotEmpty()
            val sourceMangas = listOf(freshCurrent) + duplicatesToRemove
            // KMK <--

            updateMangaFromRemote(
                manga = /* KMK --> */ freshTarget /* KMK <-- */,
                fetchChapters = true,
                // SY -->
                throttleFunc = throttleFunc,
                // SY <--
            ).getOrThrow()

            // Update chapters read, bookmark and dateFetch
            if (MigrationFlag.CHAPTER in flags) {
                // KMK -->
                if (shouldMergeSources) {
                    val allSourceChapters = sourceMangas.flatMap { getChaptersByMangaId.await(it.id) }
                    val mangaChapters = getChaptersByMangaId.await(freshTarget.id)

                    val maxChapterRead = (allSourceChapters + if (isMergingExistingTarget) mangaChapters else emptyList())
                        .filter { it.read }
                        .maxOfOrNull { it.chapterNumber }

                    val historyUpdates = mutableListOf<HistoryUpdate>()
                    val sourceHistoryMap = sourceMangas
                        .flatMap { getHistory.await(it.id) }
                        .associateBy { it.chapterId }
                    val targetHistoryMap = if (isMergingExistingTarget) {
                        getHistory.await(freshTarget.id).associateBy { it.chapterId }
                    } else {
                        emptyMap()
                    }
                    val sourceChaptersByNumber = allSourceChapters
                        .filter { it.isRecognizedNumber }
                        .groupBy { it.chapterNumber }

                    val updatedMangaChapters = mangaChapters.map { mangaChapter ->
                        var updatedChapter = mangaChapter
                        if (updatedChapter.isRecognizedNumber) {
                            val matchingChapters = sourceChaptersByNumber[updatedChapter.chapterNumber].orEmpty()

                            if (matchingChapters.isNotEmpty()) {
                                val mergedRead = (isMergingExistingTarget && updatedChapter.read) ||
                                    matchingChapters.any { it.read }
                                val mergedBookmark = (isMergingExistingTarget && updatedChapter.bookmark) ||
                                    matchingChapters.any { it.bookmark }
                                val mergedLastPageRead = maxOf(
                                    if (isMergingExistingTarget) updatedChapter.lastPageRead else 0L,
                                    matchingChapters.maxOf { it.lastPageRead },
                                )
                                val mergedDateFetch = (
                                    matchingChapters.map { it.dateFetch } +
                                        if (isMergingExistingTarget) listOf(updatedChapter.dateFetch) else emptyList()
                                    )
                                    .filter { it > 0L }
                                    .minOrNull()
                                    ?: updatedChapter.dateFetch

                                updatedChapter = updatedChapter.copy(
                                    read = mergedRead,
                                    dateFetch = mergedDateFetch,
                                    bookmark = mergedBookmark,
                                    lastPageRead = mergedLastPageRead,
                                )

                                val matchingHistories = matchingChapters
                                    .mapNotNull { sourceHistoryMap[it.id] }
                                    .filter { it.readAt != null }
                                if (matchingHistories.isNotEmpty()) {
                                    val existingTargetHistory = targetHistoryMap[mangaChapter.id]
                                    val finalReadAt = (
                                        matchingHistories.mapNotNull { it.readAt } +
                                            listOfNotNull(existingTargetHistory?.readAt)
                                        ).maxOrNull()
                                    val addedReadDuration = matchingHistories.sumOf { it.readDuration.coerceAtLeast(0L) }
                                    if (finalReadAt != null) {
                                        historyUpdates += HistoryUpdate(
                                            mangaChapter.id,
                                            finalReadAt,
                                            addedReadDuration,
                                        )
                                    }
                                }
                            } else if (maxChapterRead != null && updatedChapter.chapterNumber <= maxChapterRead) {
                                updatedChapter = updatedChapter.copy(read = true)
                            }
                        }

                        updatedChapter
                    }

                    val chapterUpdates = updatedMangaChapters.map { it.toChapterUpdate() }
                    updateChapter.awaitAll(chapterUpdates)
                    upsertHistory.awaitAll(historyUpdates)
                } else {
                    // KMK <--
                    val prevMangaChapters = getChaptersByMangaId.await(freshCurrent.id)
                    val mangaChapters = getChaptersByMangaId.await(freshTarget.id)

                    val maxChapterRead = prevMangaChapters
                        .filter { it.read }
                        .maxOfOrNull { it.chapterNumber }

                    // SY -->
                    val historyUpdates = mutableListOf<HistoryUpdate>()
                    val prevHistoryList = getHistory.await(freshCurrent.id)
                        // SY <--
                        // KMK -->
                        .associateBy { it.chapterId }
                    // KMK <--

                    val updatedMangaChapters = mangaChapters.map { mangaChapter ->
                        var updatedChapter = mangaChapter
                        if (updatedChapter.isRecognizedNumber) {
                            val prevChapter = prevMangaChapters
                                .find { it.isRecognizedNumber && it.chapterNumber == updatedChapter.chapterNumber }

                            if (prevChapter != null) {
                                updatedChapter = updatedChapter.copy(
                                    // SY -->
                                    // If chapters match then mark new manga's chapters read/unread as old one
                                    read = prevChapter.read,
                                    // SY <--
                                    dateFetch = prevChapter.dateFetch,
                                    bookmark = prevChapter.bookmark,
                                    lastPageRead = prevChapter.lastPageRead,
                                )
                                // SY -->
                                // KMK -->
                                prevHistoryList[prevChapter.id]?.let { prevHistory ->
                                    // KMK <--
                                    historyUpdates += HistoryUpdate(
                                        mangaChapter.id,
                                        prevHistory.readAt ?: return@let,
                                        prevHistory.readDuration,
                                    )
                                }
                                // SY <--
                            }
                            // KMK -->
                            // If chapters which only present on new manga then mark read up to latest read chapter number
                            else /* KMK <-- */ if (maxChapterRead != null && updatedChapter.chapterNumber <= maxChapterRead) {
                                updatedChapter = updatedChapter.copy(read = true)
                            }
                        }

                        updatedChapter
                    }

                    val chapterUpdates = updatedMangaChapters.map { it.toChapterUpdate() }
                    updateChapter.awaitAll(chapterUpdates)
                    // SY -->
                    upsertHistory.awaitAll(historyUpdates)
                    // SY <--
                    // KMK -->
                }
                // KMK <--
            }

            // Update categories
            if (MigrationFlag.CATEGORY in flags) {
                // KMK -->
                val categoryIds = if (shouldMergeSources) {
                    val targetCategoryIds = if (isMergingExistingTarget) {
                        getCategories.await(freshTarget.id).map { it.id }
                    } else {
                        emptyList()
                    }
                    val sourceCategoryIds = sourceMangas.flatMap { manga ->
                        getCategories.await(manga.id).map { it.id }
                    }
                    (targetCategoryIds + sourceCategoryIds).distinct()
                } else {
                    getCategories.await(freshCurrent.id).map { it.id }
                }
                // KMK <--
                setMangaCategories.await(freshTarget.id, categoryIds)
            }

            // Update track
            // SY -->
            if (MigrationFlag.TRACK in flags) {
                // SY <--
                // KMK -->
                val existingTargetTracksBySyncId = if (isMergingExistingTarget) {
                    getTracks.await(freshTarget.id).associateBy { it.trackerId }
                } else {
                    emptyMap()
                }
                val migratedTracks = sourceMangas.flatMap { sourceManga ->
                    val sourceMangaSource = sourceManager.get(sourceManga.source)
                    getTracks.await(sourceManga.id).mapNotNull { track ->
                        val updatedTrack = track.copy(mangaId = freshTarget.id)

                        val service = enhancedServices
                            .firstOrNull { it.isTrackFrom(updatedTrack, sourceManga, sourceMangaSource) }

                        if (service != null) {
                            service.migrateTrack(updatedTrack, freshTarget, targetSource)
                        } else {
                            updatedTrack
                        }
                    }
                }
                val tracksToInsert = if (shouldMergeSources) {
                    migratedTracks
                        .groupBy { it.trackerId }
                        .values
                        .mapNotNull { tracksForSync ->
                            val bestSourceTrack = tracksForSync.maxBy { it.lastChapterRead }
                            val existingTrack = existingTargetTracksBySyncId[bestSourceTrack.trackerId]
                            if (existingTrack != null && existingTrack.lastChapterRead >= bestSourceTrack.lastChapterRead) {
                                null
                            } else {
                                bestSourceTrack
                            }
                        }
                } else {
                    migratedTracks
                }
                tracksToInsert
                    // KMK <--
                    .takeIf { it.isNotEmpty() }
                    ?.let { insertTrack.awaitAll(it) }
            }

            // Delete downloaded
            if (MigrationFlag.REMOVE_DOWNLOAD in flags) {
                if (currentSource != null) {
                    downloadManager.deleteManga(freshCurrent, currentSource)
                }
                // KMK -->
                duplicatesToRemove.forEach { duplicate ->
                    sourceManager.get(duplicate.source)?.let { duplicateSource ->
                        downloadManager.deleteManga(duplicate, duplicateSource)
                    }
                }
                // KMK <--
            }

            // Update custom cover (recheck if custom cover exists)
            // KMK -->
            if (MigrationFlag.CUSTOM_COVER in flags && (!isMergingExistingTarget || !freshTarget.hasCustomCover(coverCache))) {
                val coverSource = sourceMangas.firstOrNull { it.hasCustomCover(coverCache) }
                if (coverSource != null) {
                    coverCache.setCustomCoverToCache(freshTarget, coverCache.getCustomCoverFile(coverSource.id).inputStream())
                }
            }
            // KMK <--

            val currentMangaUpdate = MangaUpdate(
                id = freshCurrent.id,
                favorite = false,
                dateAdded = 0,
            )
                .takeIf { replace }
            // KMK -->
            val duplicateMangaUpdates = duplicatesToRemove.map { duplicate ->
                MangaUpdate(
                    id = duplicate.id,
                    favorite = false,
                    dateAdded = 0,
                )
            }
            val mergedDateAdded = when {
                isMergingExistingTarget -> {
                    val candidates = buildList {
                        add(freshTarget.dateAdded)
                        if (replace) {
                            sourceMangas.forEach { add(it.dateAdded) }
                        }
                    }
                    candidates.filter { it > 0L }.minOrNull() ?: Instant.now().toEpochMilli()
                }
                replace -> {
                    sourceMangas.map { it.dateAdded }.filter { it > 0L }.minOrNull() ?: freshCurrent.dateAdded
                }
                else -> Instant.now().toEpochMilli()
            }
            val mergedNotes = if (MigrationFlag.NOTES in flags) {
                if (shouldMergeSources) {
                    (
                        (if (isMergingExistingTarget) listOf(freshTarget.notes) else emptyList()) +
                            sourceMangas.map { it.notes }
                        )
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .distinct()
                        .joinToString("\n\n")
                        .ifEmpty { null }
                } else {
                    freshCurrent.notes
                }
            } else {
                null
            }
            // KMK <--
            val targetMangaUpdate = MangaUpdate(
                id = freshTarget.id,
                favorite = true,
                chapterFlags = freshCurrent.chapterFlags
                    // KMK -->
                    .takeIf { MigrationFlag.EXTRA in flags && (!isMergingExistingTarget || freshTarget.chapterFlags == 0L) },
                // KMK <--
                viewerFlags = freshCurrent.viewerFlags
                    // KMK -->
                    .takeIf { MigrationFlag.EXTRA in flags && (!isMergingExistingTarget || freshTarget.viewerFlags == 0L) },
                // KMK <--
                dateAdded = /* KMK --> */ mergedDateAdded /* KMK <-- */,
                notes = /* KMK --> */ mergedNotes /* KMK <-- */,
            )

            updateManga.awaitAll(
                listOfNotNull(currentMangaUpdate, targetMangaUpdate) + /* KMK --> */ duplicateMangaUpdates /* KMK <-- */,
            )
            // KMK -->
            if (duplicatesToRemove.isNotEmpty()) {
                onDuplicatesRemoved(duplicatesToRemove.map { it.id })
            }
            // KMK <--
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
        }
    }
}
