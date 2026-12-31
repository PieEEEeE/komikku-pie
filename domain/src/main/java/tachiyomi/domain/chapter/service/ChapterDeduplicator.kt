package tachiyomi.domain.chapter.service

import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.library.service.LibraryPreferences

// KMK -->
private val WHITESPACE_REGEX = Regex("\\s+")

data class ChapterDeduplicationResult(
    val kept: List<Chapter>,
    val removed: List<Chapter>,
    val progressUpdates: List<ChapterUpdate>,
    val mergedProgressByUrl: Map<String, MergedChapterProgress>,
)

data class MergedChapterProgress(
    val read: Boolean,
    val bookmark: Boolean,
    val lastPageRead: Long,
)

/**
 * Deduplicates chapters originating from the same source according to [mode].
 *
 * When multiple chapters share the same deduplication key, one winner is kept (preferring
 * downloaded chapters, then chapters already in the database with progress, then existing
 * database chapters to avoid URL churn, then non-blank scanlators, then earliest source order)
 * and read/bookmark/page progress from dropped duplicates is merged onto the kept chapter.
 */
fun deduplicateSourceChapters(
    chapters: List<Chapter>,
    mode: LibraryPreferences.DuplicateChapterMode,
    existingByUrl: Map<String, Chapter> = emptyMap(),
    isDownloaded: (Chapter) -> Boolean = { false },
): ChapterDeduplicationResult {
    if (mode == LibraryPreferences.DuplicateChapterMode.Disabled || chapters.size <= 1) {
        return ChapterDeduplicationResult(
            kept = chapters,
            removed = emptyList(),
            progressUpdates = emptyList(),
            mergedProgressByUrl = emptyMap(),
        )
    }

    val groupedByKey = LinkedHashMap<Any, MutableList<IndexedValue<Chapter>>>(chapters.size)
    chapters.forEachIndexed { index, chapter ->
        val key = chapter.deduplicationKey(mode) ?: UniqueChapterKey(index)
        groupedByKey.getOrPut(key) { mutableListOf() }.add(IndexedValue(index, chapter))
    }

    if (groupedByKey.size == chapters.size) {
        return ChapterDeduplicationResult(
            kept = chapters,
            removed = emptyList(),
            progressUpdates = emptyList(),
            mergedProgressByUrl = emptyMap(),
        )
    }

    val keptWithIndex = ArrayList<IndexedValue<Chapter>>(groupedByKey.size)
    val removed = ArrayList<Chapter>()
    val progressUpdates = ArrayList<ChapterUpdate>()
    val mergedProgressByUrl = HashMap<String, MergedChapterProgress>()

    for (group in groupedByKey.values) {
        if (group.size == 1) {
            keptWithIndex.add(group[0])
            continue
        }

        val winner = group.minWith(
            compareByDescending<IndexedValue<Chapter>> { isDownloaded(it.value) }
                .thenByDescending { entry ->
                    val existing = existingByUrl[entry.value.url]
                    entry.value.read || existing?.read == true || entry.value.bookmark || existing?.bookmark == true
                }
                .thenByDescending { existingByUrl.containsKey(it.value.url) }
                .thenByDescending { entry ->
                    val existing = existingByUrl[entry.value.url]
                    maxOf(entry.value.lastPageRead, existing?.lastPageRead ?: 0L)
                }
                .thenByDescending { !it.value.scanlator.isNullOrBlank() }
                .thenBy { it.index },
        )

        var mergedRead = false
        var mergedBookmark = false
        var mergedLastPageRead = 0L

        for (entry in group) {
            val ch = entry.value
            val existing = existingByUrl[ch.url]
            if (ch.read || existing?.read == true) mergedRead = true
            if (ch.bookmark || existing?.bookmark == true) mergedBookmark = true
            val page = maxOf(ch.lastPageRead, existing?.lastPageRead ?: 0L)
            if (page > mergedLastPageRead) mergedLastPageRead = page
            if (entry.index != winner.index) {
                removed.add(ch)
            }
        }

        val winnerChapter = winner.value
        val existingWinner = existingByUrl[winnerChapter.url]
        val updatedWinner = winnerChapter.copy(
            read = mergedRead,
            bookmark = mergedBookmark,
            lastPageRead = mergedLastPageRead,
        )
        keptWithIndex.add(IndexedValue(winner.index, updatedWinner))

        val baseRead = existingWinner?.read ?: winnerChapter.read
        val baseBookmark = existingWinner?.bookmark ?: winnerChapter.bookmark
        val baseLastPageRead = existingWinner?.lastPageRead ?: winnerChapter.lastPageRead

        if (mergedRead != baseRead || mergedBookmark != baseBookmark || mergedLastPageRead != baseLastPageRead) {
            mergedProgressByUrl[winnerChapter.url] = MergedChapterProgress(
                read = mergedRead,
                bookmark = mergedBookmark,
                lastPageRead = mergedLastPageRead,
            )
            val targetId = existingWinner?.id ?: winnerChapter.id
            if (targetId != -1L) {
                progressUpdates.add(
                    ChapterUpdate(
                        id = targetId,
                        read = mergedRead.takeIf { it != baseRead },
                        bookmark = mergedBookmark.takeIf { it != baseBookmark },
                        lastPageRead = mergedLastPageRead.takeIf { it != baseLastPageRead },
                    ),
                )
            }
        }
    }

    keptWithIndex.sortBy { it.index }

    return ChapterDeduplicationResult(
        kept = keptWithIndex.map { it.value },
        removed = removed,
        progressUpdates = progressUpdates,
        mergedProgressByUrl = mergedProgressByUrl,
    )
}

fun countDuplicateChapters(
    chapters: List<Chapter>,
    mode: LibraryPreferences.DuplicateChapterMode,
): Int {
    if (mode == LibraryPreferences.DuplicateChapterMode.Disabled || chapters.size <= 1) return 0
    val seen = HashSet<Any>(chapters.size)
    var duplicates = 0
    chapters.forEachIndexed { index, chapter ->
        val key = chapter.deduplicationKey(mode) ?: UniqueChapterKey(index)
        if (!seen.add(key)) {
            duplicates++
        }
    }
    return duplicates
}

private data class UniqueChapterKey(val index: Int)

private data class DuplicateChapterKey(
    val identity: String,
    val scanlator: String,
)

private fun Chapter.deduplicationKey(mode: LibraryPreferences.DuplicateChapterMode): DuplicateChapterKey? {
    val identity = if (isRecognizedNumber) {
        val normalizedNumber = if (chapterNumber == -0.0) 0.0 else chapterNumber
        "num:$normalizedNumber"
    } else {
        val normalizedName = name.trim().lowercase().replace(WHITESPACE_REGEX, " ")
        if (normalizedName.isEmpty()) return null
        "name:$normalizedName"
    }
    val normalizedScanlator = when (mode) {
        LibraryPreferences.DuplicateChapterMode.SameScanlator ->
            scanlator?.trim()?.lowercase()?.replace(WHITESPACE_REGEX, " ").orEmpty()
        LibraryPreferences.DuplicateChapterMode.AllScanlators,
        LibraryPreferences.DuplicateChapterMode.Disabled,
        -> ""
    }
    return DuplicateChapterKey(identity = identity, scanlator = normalizedScanlator)
}
// KMK <--
