package mihon.domain.migration.usecases

import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.interactor.GetTracks

class GetMigrationDuplicates(
    private val getDuplicateLibraryManga: GetDuplicateLibraryManga,
    private val getTracks: GetTracks,
) {
    suspend operator fun invoke(
        current: Manga,
        target: Manga,
    ): MigrationDuplicates {
        val targetInLibrary = target.favorite

        val candidates = (getDuplicateLibraryManga(current) + getDuplicateLibraryManga(target))
            .map { it.manga }
            .filter { it.favorite && it.id != current.id && it.id != target.id }
            .distinctBy { it.id }

        if (candidates.isEmpty()) {
            return MigrationDuplicates(
                targetInLibrary = targetInLibrary,
                duplicates = emptyList(),
            )
        }

        val referenceTitles = buildSet {
            add(normalizeTitle(current.title))
            add(normalizeTitle(current.ogTitle))
            add(normalizeTitle(target.title))
            add(normalizeTitle(target.ogTitle))
        }.filterTo(mutableSetOf()) { it.isNotEmpty() }

        val allIds = buildList(candidates.size + 2) {
            add(current.id)
            add(target.id)
            candidates.forEach { add(it.id) }
        }
        val tracksByMangaId = getTracks.await(allIds)
        val referenceTrackerKeys = (tracksByMangaId[current.id].orEmpty() + tracksByMangaId[target.id].orEmpty())
            .filter { it.remoteId != 0L }
            .mapTo(mutableSetOf()) { it.trackerId to it.remoteId }

        val matchedDuplicates = candidates.filter { candidate ->
            val titleMatches = normalizeTitle(candidate.title) in referenceTitles ||
                normalizeTitle(candidate.ogTitle) in referenceTitles
            if (titleMatches) return@filter true

            if (referenceTrackerKeys.isEmpty()) return@filter false
            tracksByMangaId[candidate.id].orEmpty().any { track ->
                track.remoteId != 0L && (track.trackerId to track.remoteId) in referenceTrackerKeys
            }
        }

        return MigrationDuplicates(
            targetInLibrary = targetInLibrary,
            duplicates = matchedDuplicates,
        )
    }

    data class MigrationDuplicates(
        val targetInLibrary: Boolean,
        val duplicates: List<Manga>,
    ) {
        val hasDuplicates: Boolean
            get() = targetInLibrary || duplicates.isNotEmpty()
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")

        internal fun normalizeTitle(title: String): String {
            return title.trim().replace(WHITESPACE_REGEX, " ").lowercase()
        }
    }
}
