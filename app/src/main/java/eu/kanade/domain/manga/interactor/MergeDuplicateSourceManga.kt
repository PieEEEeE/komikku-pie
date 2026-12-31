package eu.kanade.domain.manga.interactor

import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import exh.source.MERGED_SOURCE_ID
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.DeleteChapters
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.toChapterUpdate
import tachiyomi.domain.chapter.service.deduplicateSourceChapters
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.service.DuplicateMangaCandidate
import tachiyomi.domain.manga.service.InSourceDuplicateGroup
import tachiyomi.domain.manga.service.findInSourceDuplicateGroups
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import java.time.Instant

// KMK -->
class MergeDuplicateSourceManga(
    private val getFavorites: GetFavorites,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val updateChapter: UpdateChapter,
    private val deleteChapters: DeleteChapters,
    private val getHistory: GetHistory,
    private val upsertHistory: UpsertHistory,
    private val getCategories: GetCategories,
    private val setMangaCategories: SetMangaCategories,
    private val getTracks: GetTracks,
    private val insertTrack: InsertTrack,
    private val updateManga: UpdateManga,
    private val coverCache: CoverCache,
    private val downloadManager: DownloadManager,
    private val sourceManager: SourceManager,
    private val libraryPreferences: LibraryPreferences,
) {

    data class SourceDuplicateSummary(
        val sourceId: Long,
        val sourceName: String,
        val groups: List<InSourceDuplicateGroup>,
    ) {
        val duplicateCount: Int
            get() = groups.sumOf { it.duplicates.size }
    }

    data class MergeResult(
        val mergedGroups: Int,
        val removedEntries: Int,
        val removedInternalChapters: Int,
    )

    /**
     * Scans library entries for duplicates within each source.
     *
     * Uses a two-pass strategy so non-duplicate library entries never need their chapters
     * or history loaded from the database.
     */
    suspend fun scan(): List<SourceDuplicateSummary> {
        val favorites = getFavorites.await()
            .filter { it.favorite && it.source != MERGED_SOURCE_ID }
        if (favorites.size <= 1) return emptyList()

        val multiEntrySources = favorites
            .groupBy { it.source }
            .filterValues { it.size > 1 }
            .values
            .flatten()
        if (multiEntrySources.size <= 1) return emptyList()

        val tracksByMangaId = getTracks.await(multiEntrySources.map { it.id })

        val preliminaryCandidates = multiEntrySources.map { manga ->
            DuplicateMangaCandidate(
                manga = manga,
                trackerKeys = tracksByMangaId[manga.id]
                    .orEmpty()
                    .filter { it.remoteId != 0L }
                    .mapTo(HashSet()) { it.trackerId to it.remoteId },
            )
        }

        val preliminaryGroups = findInSourceDuplicateGroups(
            candidates = preliminaryCandidates,
            excludedSourceIds = setOf(MERGED_SOURCE_ID),
        )
        if (preliminaryGroups.isEmpty()) return emptyList()

        // Second pass: enrich only manga that belong to duplicate clusters with chapter & history stats
        // so canonical winner selection accurately favors the active/freshest entry.
        val clusterMangaIds = preliminaryGroups.flatMapTo(HashSet()) { group ->
            buildList(group.duplicates.size + 1) {
                add(group.kept.id)
                group.duplicates.forEach { add(it.id) }
            }
        }

        val enrichedCandidates = preliminaryCandidates
            .filter { it.manga.id in clusterMangaIds }
            .map { candidate ->
                val chapters = getChaptersByMangaId.await(candidate.manga.id)
                val history = getHistory.await(candidate.manga.id)
                candidate.copy(
                    chapterCount = chapters.size,
                    readCount = chapters.count { it.read },
                    maxChapterDateFetch = chapters.maxOfOrNull { it.dateFetch } ?: 0L,
                    historyCount = history.count { it.readAt != null },
                )
            }

        val finalGroups = findInSourceDuplicateGroups(
            candidates = enrichedCandidates,
            excludedSourceIds = setOf(MERGED_SOURCE_ID),
        )

        return finalGroups
            .groupBy { it.sourceId }
            .map { (sourceId, groups) ->
                val sourceName = sourceManager.getOrStub(sourceId).name.ifBlank { sourceId.toString() }
                SourceDuplicateSummary(
                    sourceId = sourceId,
                    sourceName = sourceName,
                    groups = groups.sortedBy { it.kept.title.lowercase() },
                )
            }
            .sortedByDescending { it.duplicateCount }
    }

    suspend fun merge(
        groups: List<InSourceDuplicateGroup>,
        deleteDownloads: Boolean = false,
    ): MergeResult {
        if (groups.isEmpty()) return MergeResult(0, 0, 0)

        var mergedGroups = 0
        var removedEntries = 0
        var removedInternalChapters = 0
        val dedupMode = libraryPreferences.deduplicateSourceChapters.get()

        for (group in groups) {
            val kept = group.kept
            val duplicates = group.duplicates
            if (duplicates.isEmpty()) continue

            val keptChapters = getChaptersByMangaId.await(kept.id)
            val duplicateChapters = duplicates.flatMap { getChaptersByMangaId.await(it.id) }

            val keptHistoryByChapterId = getHistory.await(kept.id).associateBy { it.chapterId }
            val duplicateHistoryByChapterId = duplicates
                .flatMap { getHistory.await(it.id) }
                .associateBy { it.chapterId }

            val dupChaptersByNumber = duplicateChapters
                .filter { it.isRecognizedNumber }
                .groupBy { it.chapterNumber }
            val dupChaptersByName = duplicateChapters
                .filter { !it.isRecognizedNumber && it.name.isNotBlank() }
                .groupBy { normalizeChapterName(it.name) }

            val chapterUpdates = mutableListOf<Chapter>()
            val historyUpdates = mutableListOf<HistoryUpdate>()

            for (keptChapter in keptChapters) {
                val matchingDups = if (keptChapter.isRecognizedNumber) {
                    dupChaptersByNumber[keptChapter.chapterNumber].orEmpty()
                } else {
                    dupChaptersByName[normalizeChapterName(keptChapter.name)].orEmpty()
                }
                if (matchingDups.isEmpty()) continue

                val mergedRead = keptChapter.read || matchingDups.any { it.read }
                val mergedBookmark = keptChapter.bookmark || matchingDups.any { it.bookmark }
                val mergedLastPageRead = maxOf(
                    keptChapter.lastPageRead,
                    matchingDups.maxOf { it.lastPageRead },
                )
                val mergedDateFetch = (listOf(keptChapter.dateFetch) + matchingDups.map { it.dateFetch })
                    .filter { it > 0L }
                    .minOrNull()
                    ?: keptChapter.dateFetch

                if (
                    mergedRead != keptChapter.read ||
                    mergedBookmark != keptChapter.bookmark ||
                    mergedLastPageRead != keptChapter.lastPageRead ||
                    mergedDateFetch != keptChapter.dateFetch
                ) {
                    chapterUpdates.add(
                        keptChapter.copy(
                            read = mergedRead,
                            bookmark = mergedBookmark,
                            lastPageRead = mergedLastPageRead,
                            dateFetch = mergedDateFetch,
                        ),
                    )
                }

                val matchingHistories = matchingDups
                    .mapNotNull { duplicateHistoryByChapterId[it.id] }
                    .filter { it.readAt != null }
                if (matchingHistories.isNotEmpty()) {
                    val existingHistory = keptHistoryByChapterId[keptChapter.id]
                    val finalReadAt = (
                        matchingHistories.mapNotNull { it.readAt } +
                            listOfNotNull(existingHistory?.readAt)
                        ).maxOrNull()
                    val addedDuration = matchingHistories.sumOf { it.readDuration.coerceAtLeast(0L) }
                    if (finalReadAt != null) {
                        historyUpdates.add(
                            HistoryUpdate(
                                chapterId = keptChapter.id,
                                readAt = finalReadAt,
                                sessionReadDuration = addedDuration,
                            ),
                        )
                    }
                }
            }

            if (chapterUpdates.isNotEmpty()) {
                updateChapter.awaitAll(chapterUpdates.map { it.toChapterUpdate() })
            }
            if (historyUpdates.isNotEmpty()) {
                upsertHistory.awaitAll(historyUpdates)
            }

            // Also clean up internal duplicate chapters on the kept entry if auto-dedup is enabled
            if (dedupMode != LibraryPreferences.DuplicateChapterMode.Disabled && keptChapters.size > 1) {
                val refreshedKeptChapters = getChaptersByMangaId.await(kept.id)
                val dedupResult = deduplicateSourceChapters(
                    chapters = refreshedKeptChapters,
                    mode = dedupMode,
                    isDownloaded = { chapter ->
                        downloadManager.isChapterDownloaded(
                            chapter.name,
                            chapter.scanlator,
                            chapter.url,
                            kept.ogTitle,
                            kept.source,
                        )
                    },
                )
                if (dedupResult.progressUpdates.isNotEmpty()) {
                    updateChapter.awaitAll(dedupResult.progressUpdates)
                }
                if (dedupResult.removed.isNotEmpty()) {
                    deleteChapters.await(dedupResult.removed.map { it.id })
                    removedInternalChapters += dedupResult.removed.size
                }
            }

            // Merge categories (union of kept + duplicates)
            val keptCategoryIds = getCategories.await(kept.id).map { it.id }
            val duplicateCategoryIds = duplicates.flatMap { dup -> getCategories.await(dup.id).map { it.id } }
            val mergedCategoryIds = (keptCategoryIds + duplicateCategoryIds).distinct()
            if (mergedCategoryIds != keptCategoryIds) {
                setMangaCategories.await(kept.id, mergedCategoryIds)
            }

            // Merge trackers (keep highest lastChapterRead per trackerId)
            val existingKeptTracks = getTracks.await(kept.id).associateBy { it.trackerId }
            val duplicateTracks = duplicates
                .flatMap { getTracks.await(it.id) }
                .map { it.copy(mangaId = kept.id) }
            val tracksToInsert = duplicateTracks
                .groupBy { it.trackerId }
                .values
                .mapNotNull { tracksForService ->
                    val bestDupTrack = tracksForService.maxBy { it.lastChapterRead }
                    val existing = existingKeptTracks[bestDupTrack.trackerId]
                    if (existing != null && existing.lastChapterRead >= bestDupTrack.lastChapterRead) {
                        null
                    } else {
                        bestDupTrack
                    }
                }
            if (tracksToInsert.isNotEmpty()) {
                insertTrack.awaitAll(tracksToInsert)
            }

            // Copy custom cover if kept doesn't have one
            if (!kept.hasCustomCover(coverCache)) {
                val coverDonor = duplicates.firstOrNull { it.hasCustomCover(coverCache) }
                if (coverDonor != null) {
                    coverCache.getCustomCoverFile(coverDonor.id)
                        .takeIf { it.exists() }
                        ?.inputStream()
                        ?.use { coverCache.setCustomCoverToCache(kept, it) }
                }
            }

            // Merge metadata, notes, and earliest dateAdded onto kept; unfavorite duplicates
            val mergedDateAdded = (listOf(kept.dateAdded) + duplicates.map { it.dateAdded })
                .filter { it > 0L }
                .minOrNull()
                ?: Instant.now().toEpochMilli()

            val mergedNotes = (listOf(kept.notes) + duplicates.map { it.notes })
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString("\n\n")
                .ifEmpty { null }

            val mergedDescription = kept.ogDescription?.takeIf { it.isNotBlank() }
                ?: duplicates.firstNotNullOfOrNull { it.ogDescription?.takeIf(String::isNotBlank) }
            val mergedAuthor = kept.ogAuthor?.takeIf { it.isNotBlank() }
                ?: duplicates.firstNotNullOfOrNull { it.ogAuthor?.takeIf(String::isNotBlank) }
            val mergedArtist = kept.ogArtist?.takeIf { it.isNotBlank() }
                ?: duplicates.firstNotNullOfOrNull { it.ogArtist?.takeIf(String::isNotBlank) }
            val mergedGenre = kept.ogGenre?.takeIf { it.isNotEmpty() }
                ?: duplicates.firstNotNullOfOrNull { it.ogGenre?.takeIf(List<String>::isNotEmpty) }

            val keptUpdate = MangaUpdate(
                id = kept.id,
                favorite = true,
                dateAdded = mergedDateAdded.takeIf { it != kept.dateAdded },
                notes = mergedNotes.takeIf { it != kept.notes },
                description = mergedDescription.takeIf { kept.ogDescription.isNullOrBlank() && it != null },
                author = mergedAuthor.takeIf { kept.ogAuthor.isNullOrBlank() && it != null },
                artist = mergedArtist.takeIf { kept.ogArtist.isNullOrBlank() && it != null },
                genre = mergedGenre.takeIf { kept.ogGenre.isNullOrEmpty() && it != null },
            )
            val dupUpdates = duplicates.map { dup ->
                MangaUpdate(
                    id = dup.id,
                    favorite = false,
                    dateAdded = 0L,
                )
            }
            updateManga.awaitAll(listOf(keptUpdate) + dupUpdates)

            if (deleteDownloads) {
                val source = sourceManager.get(group.sourceId)
                if (source != null) {
                    duplicates.forEach { dup ->
                        downloadManager.deleteManga(dup, source)
                    }
                }
            }

            mergedGroups++
            removedEntries += duplicates.size
        }

        return MergeResult(
            mergedGroups = mergedGroups,
            removedEntries = removedEntries,
            removedInternalChapters = removedInternalChapters,
        )
    }

    private fun normalizeChapterName(name: String): String {
        return name.trim().lowercase().replace(WHITESPACE_REGEX, " ")
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
// KMK <--
