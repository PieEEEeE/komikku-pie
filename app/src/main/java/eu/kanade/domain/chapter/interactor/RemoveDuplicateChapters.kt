package eu.kanade.domain.chapter.interactor

import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import tachiyomi.domain.chapter.interactor.DeleteChapters
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.deduplicateSourceChapters
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga

// KMK -->
class RemoveDuplicateChapters(
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val updateChapter: UpdateChapter,
    private val deleteChapters: DeleteChapters,
    private val downloadManager: DownloadManager,
) {

    data class Preview(
        val sameScanlatorCount: Int,
        val sameScanlatorDownloadedCount: Int,
        val allScanlatorsCount: Int,
        val allScanlatorsDownloadedCount: Int,
    ) {
        val hasAnyDuplicates: Boolean
            get() = sameScanlatorCount > 0 || allScanlatorsCount > 0
    }

    suspend fun preview(
        manga: Manga,
        mergedMangas: List<Manga> = emptyList(),
    ): Preview {
        val targets = if (mergedMangas.isNotEmpty()) mergedMangas else listOf(manga)
        var sameScanlatorCount = 0
        var sameScanlatorDownloadedCount = 0
        var allScanlatorsCount = 0
        var allScanlatorsDownloadedCount = 0

        for (target in targets) {
            val chapters = getChaptersByMangaId.await(target.id)
            if (chapters.size <= 1) continue

            val downloadedChecker: (Chapter) -> Boolean = { chapter ->
                downloadManager.isChapterDownloaded(
                    chapter.name,
                    chapter.scanlator,
                    chapter.url,
                    target.ogTitle,
                    target.source,
                )
            }

            val sameResult = deduplicateSourceChapters(
                chapters = chapters,
                mode = LibraryPreferences.DuplicateChapterMode.SameScanlator,
                isDownloaded = downloadedChecker,
            )
            sameScanlatorCount += sameResult.removed.size
            sameScanlatorDownloadedCount += sameResult.removed.count(downloadedChecker)

            val allResult = deduplicateSourceChapters(
                chapters = chapters,
                mode = LibraryPreferences.DuplicateChapterMode.AllScanlators,
                isDownloaded = downloadedChecker,
            )
            allScanlatorsCount += allResult.removed.size
            allScanlatorsDownloadedCount += allResult.removed.count(downloadedChecker)
        }

        return Preview(
            sameScanlatorCount = sameScanlatorCount,
            sameScanlatorDownloadedCount = sameScanlatorDownloadedCount,
            allScanlatorsCount = allScanlatorsCount,
            allScanlatorsDownloadedCount = allScanlatorsDownloadedCount,
        )
    }

    suspend fun await(
        manga: Manga,
        source: Source,
        mode: LibraryPreferences.DuplicateChapterMode,
        deleteDownloads: Boolean = false,
        mergedTargets: List<Pair<Manga, Source>> = emptyList(),
    ): Int {
        if (mode == LibraryPreferences.DuplicateChapterMode.Disabled) return 0

        val targets = if (mergedTargets.isNotEmpty()) mergedTargets else listOf(manga to source)
        var totalRemoved = 0

        for ((targetManga, targetSource) in targets) {
            val chapters = getChaptersByMangaId.await(targetManga.id)
            if (chapters.size <= 1) continue

            val result = deduplicateSourceChapters(
                chapters = chapters,
                mode = mode,
                isDownloaded = { chapter ->
                    downloadManager.isChapterDownloaded(
                        chapter.name,
                        chapter.scanlator,
                        chapter.url,
                        targetManga.ogTitle,
                        targetManga.source,
                    )
                },
            )

            if (result.removed.isEmpty()) continue

            if (result.progressUpdates.isNotEmpty()) {
                updateChapter.awaitAll(result.progressUpdates)
            }

            if (deleteDownloads) {
                downloadManager.deleteChapters(result.removed, targetManga, targetSource)
            }

            deleteChapters.await(result.removed.map { it.id })
            totalRemoved += result.removed.size
        }

        return totalRemoved
    }
}
// KMK <--
