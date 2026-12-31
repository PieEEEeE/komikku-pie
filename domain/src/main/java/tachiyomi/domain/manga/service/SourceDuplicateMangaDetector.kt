package tachiyomi.domain.manga.service

import tachiyomi.domain.manga.model.Manga

// KMK -->
private val WHITESPACE_REGEX = Regex("\\s+")
private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
private val LEGACY_DOT_ID_REGEX = Regex("/(?:manga|series|comic|comics|title|titles)/[^/?#]+\\.([a-z0-9]{4,12})(?:[/?#]|$)", RegexOption.IGNORE_CASE)
private val PREFIX_DASH_ID_REGEX = Regex("/(?:title|titles|manga|series|comic|comics)/([a-z0-9]{4,12})-[^/?#]+", RegexOption.IGNORE_CASE)
private val SEGMENT_ID_REGEX = Regex("/(?:title|titles|manga|series|comic|comics)/([a-z0-9]{4,12})/[^/?#]+", RegexOption.IGNORE_CASE)
private val HAS_DIGIT_REGEX = Regex("\\d")

enum class DuplicateMatchReason {
    URL_BASE,
    EMBEDDED_ID,
    NORMALIZED_TITLE,
    TRACKER,
}

data class DuplicateMangaCandidate(
    val manga: Manga,
    val chapterCount: Int = 0,
    val readCount: Int = 0,
    val maxChapterDateFetch: Long = 0L,
    val historyCount: Int = 0,
    val trackerKeys: Set<Pair<Long, Long>> = emptySet(),
)

data class InSourceDuplicateGroup(
    val sourceId: Long,
    val kept: Manga,
    val duplicates: List<Manga>,
    val matchReasons: Set<DuplicateMatchReason>,
)

/**
 * Finds groups of duplicate library entries within the same source.
 *
 * Entries in the same source are grouped transitively when they share:
 * - the same URL base after stripping `#fragment` (e.g. MangaK `/<slug>` vs `/<slug>#<id>`),
 * - the same embedded alphanumeric source ID across URL restructuring (e.g. MangaFire `/manga/<slug>.<id>` vs `/title/<id>-<slug>`),
 * - the same normalized title (`title` or `ogTitle`), or
 * - the same non-zero tracker `(trackerId, remoteId)`.
 */
fun findInSourceDuplicateGroups(
    candidates: List<DuplicateMangaCandidate>,
    excludedSourceIds: Set<Long> = emptySet(),
): List<InSourceDuplicateGroup> {
    if (candidates.size <= 1) return emptyList()

    val result = mutableListOf<InSourceDuplicateGroup>()

    candidates
        .asSequence()
        .filter { it.manga.favorite && it.manga.source !in excludedSourceIds }
        .groupBy { it.manga.source }
        .forEach { (sourceId, sourceCandidates) ->
            if (sourceCandidates.size <= 1) return@forEach

            val parent = IntArray(sourceCandidates.size) { it }
            val reasonsByEdge = HashMap<Pair<Int, Int>, MutableSet<DuplicateMatchReason>>()

            fun find(x: Int): Int {
                var curr = x
                while (parent[curr] != curr) {
                    parent[curr] = parent[parent[curr]]
                    curr = parent[curr]
                }
                return curr
            }

            fun union(a: Int, b: Int, reason: DuplicateMatchReason) {
                val ra = find(a)
                val rb = find(b)
                val edge = if (a < b) a to b else b to a
                reasonsByEdge.getOrPut(edge) { mutableSetOf() }.add(reason)
                if (ra != rb) {
                    parent[rb] = ra
                }
            }

            val byUrlBase = HashMap<String, Int>()
            val byEmbeddedId = HashMap<String, Int>()
            val byTitle = HashMap<String, Int>()
            val byTracker = HashMap<Pair<Long, Long>, Int>()

            sourceCandidates.forEachIndexed { index, candidate ->
                val url = candidate.manga.url

                val urlBase = normalizeUrlBase(url)
                if (urlBase.isNotEmpty()) {
                    val prev = byUrlBase.putIfAbsent(urlBase, index)
                    if (prev != null) union(prev, index, DuplicateMatchReason.URL_BASE)
                }

                for (embeddedId in extractEmbeddedSourceIds(url)) {
                    val prev = byEmbeddedId.putIfAbsent(embeddedId, index)
                    if (prev != null) union(prev, index, DuplicateMatchReason.EMBEDDED_ID)
                }

                val titles = buildSet {
                    add(normalizeMangaTitle(candidate.manga.title))
                    add(normalizeMangaTitle(candidate.manga.ogTitle))
                }.filter { it.length >= 2 }

                for (titleKey in titles) {
                    val prev = byTitle.putIfAbsent(titleKey, index)
                    if (prev != null) union(prev, index, DuplicateMatchReason.NORMALIZED_TITLE)
                }

                for (trackerKey in candidate.trackerKeys) {
                    if (trackerKey.second != 0L) {
                        val prev = byTracker.putIfAbsent(trackerKey, index)
                        if (prev != null) union(prev, index, DuplicateMatchReason.TRACKER)
                    }
                }
            }

            val clusters = LinkedHashMap<Int, MutableList<Int>>()
            for (i in sourceCandidates.indices) {
                clusters.getOrPut(find(i)) { mutableListOf() }.add(i)
            }

            for (memberIndices in clusters.values) {
                if (memberIndices.size <= 1) continue

                val members = memberIndices.map { sourceCandidates[it] }
                val memberSet = memberIndices.toHashSet()
                val clusterReasons = mutableSetOf<DuplicateMatchReason>()
                reasonsByEdge.forEach { (edge, reasons) ->
                    if (edge.first in memberSet && edge.second in memberSet) {
                        clusterReasons.addAll(reasons)
                    }
                }

                val kept = chooseCanonicalCandidate(members)
                val duplicates = members
                    .filter { it.manga.id != kept.manga.id }
                    .map { it.manga }

                result.add(
                    InSourceDuplicateGroup(
                        sourceId = sourceId,
                        kept = kept.manga,
                        duplicates = duplicates,
                        matchReasons = clusterReasons,
                    ),
                )
            }
        }

    return result
}

internal fun chooseCanonicalCandidate(members: List<DuplicateMangaCandidate>): DuplicateMangaCandidate {
    val hasCleanNoFragment = members.any { '#' !in it.manga.url }
    val hasModernTitlePath = members.any { it.manga.url.startsWith("/title/", ignoreCase = true) }
    val hasLegacyMangaDotId = members.any { LEGACY_DOT_ID_REGEX.containsMatchIn(it.manga.url) }

    return members.minWith(
        compareByDescending<DuplicateMangaCandidate> {
            // Prefer clean slug over #fragment variant (e.g. MangaK)
            hasCleanNoFragment && '#' !in it.manga.url
        }
            .thenByDescending {
                // Prefer current /title/<id>-<slug> over legacy /manga/<slug>.<id> (e.g. MangaFire)
                hasModernTitlePath && hasLegacyMangaDotId && it.manga.url.startsWith("/title/", ignoreCase = true)
            }
            .thenByDescending { it.maxChapterDateFetch }
            .thenByDescending { it.manga.lastUpdate }
            .thenByDescending { it.historyCount }
            .thenByDescending { it.readCount }
            .thenByDescending { it.chapterCount }
            .thenByDescending { !it.manga.description.isNullOrBlank() }
            .thenBy { it.manga.id },
    )
}

internal fun normalizeUrlBase(url: String): String {
    val withoutFragment = url.substringBefore('#').trim()
    val withoutQuery = withoutFragment.substringBefore('?').trim()
    return withoutQuery.trimEnd('/').lowercase()
}

internal fun extractEmbeddedSourceIds(url: String): Set<String> {
    val ids = LinkedHashSet<String>()

    fun addIfValid(raw: String?) {
        val token = raw?.trim()?.lowercase() ?: return
        // Require at least one digit so plain English words (e.g. "chapter", "manga", "part") never collide
        if (token.length in 4..12 && HAS_DIGIT_REGEX.containsMatchIn(token)) {
            ids.add(token)
        }
    }

    LEGACY_DOT_ID_REGEX.find(url)?.groupValues?.getOrNull(1)?.let(::addIfValid)
    PREFIX_DASH_ID_REGEX.find(url)?.groupValues?.getOrNull(1)?.let(::addIfValid)
    SEGMENT_ID_REGEX.find(url)?.groupValues?.getOrNull(1)?.let(::addIfValid)
    return ids
}

internal fun normalizeMangaTitle(title: String): String {
    val unifiedQuotes = title
        .replace('\u2019', '\'')
        .replace('\u2018', '\'')
        .replace('\u201C', '"')
        .replace('\u201D', '"')
    return unifiedQuotes
        .trim()
        .lowercase()
        .replace(NON_ALNUM_REGEX, " ")
        .replace(WHITESPACE_REGEX, " ")
        .trim()
}
// KMK <--
