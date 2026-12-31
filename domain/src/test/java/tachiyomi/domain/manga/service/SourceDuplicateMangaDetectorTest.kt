package tachiyomi.domain.manga.service

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar

class SourceDuplicateMangaDetectorTest {

    private lateinit var previousInjekt: InjektScope

    @BeforeEach
    fun setUp() {
        previousInjekt = Injekt
        val getCustomMangaInfo = mockk<GetCustomMangaInfo>()
        every { getCustomMangaInfo.get(any()) } returns null
        Injekt = InjektScope(DefaultRegistrar()).apply {
            addSingleton(getCustomMangaInfo)
        }
    }

    @AfterEach
    fun tearDown() {
        Injekt = previousInjekt
    }

    private fun favManga(
        id: Long,
        source: Long,
        url: String,
        title: String,
        lastUpdate: Long = 0L,
    ) = Manga.create().copy(
        id = id,
        source = source,
        url = url,
        ogTitle = title,
        favorite = true,
        lastUpdate = lastUpdate,
    )

    @Test
    fun `detects MangaK fragment hash duplicates and keeps clean slug url`() {
        val withHash = DuplicateMangaCandidate(
            manga = favManga(1, 5020L, "/solo-max-level-newbie#EDVdW58v", "Solo Max-Level Newbie"),
            maxChapterDateFetch = 200L,
        )
        val cleanSlug = DuplicateMangaCandidate(
            manga = favManga(2, 5020L, "/solo-max-level-newbie", "Solo Max-Level Newbie"),
            maxChapterDateFetch = 100L,
        )

        val groups = findInSourceDuplicateGroups(listOf(withHash, cleanSlug))

        groups.size shouldBe 1
        groups.first().kept.id shouldBe 2L
        groups.first().duplicates.map { it.id } shouldContainExactlyInAnyOrder listOf(1L)
        groups.first().matchReasons shouldContain DuplicateMatchReason.URL_BASE
    }

    @Test
    fun `detects MangaFire legacy dot-id vs title-id duplicates even with different JP and EN titles`() {
        val legacy = DuplicateMangaCandidate(
            manga = favManga(
                10,
                6084L,
                "/manga/hikikomori-reijou-wa-hanashi-no-wakaru-seijuubann.n3k88",
                "Hikikomori Reijou wa Hanashi no Wakaru Seijuuban",
            ),
            chapterCount = 92,
        )
        val modern = DuplicateMangaCandidate(
            manga = favManga(
                11,
                6084L,
                "/title/n3k88-the-shut-in-lady-is-an-understanding-sacred-beast-keeper",
                "The Shut-in Lady Is an Understanding Sacred Beast Keeper",
            ),
            chapterCount = 49,
        )

        val groups = findInSourceDuplicateGroups(listOf(legacy, modern))

        groups.size shouldBe 1
        groups.first().kept.id shouldBe 11L
        groups.first().duplicates.map { it.id } shouldContainExactlyInAnyOrder listOf(10L)
        groups.first().matchReasons shouldContain DuplicateMatchReason.EMBEDDED_ID
    }

    @Test
    fun `does not falsely merge distinct books with different ids and titles in the same source`() {
        val bookA = DuplicateMangaCandidate(
            manga = favManga(20, 6084L, "/manga/ane-no-tomodachi.mv0o7", "Older Sister's Friend"),
        )
        val bookB = DuplicateMangaCandidate(
            manga = favManga(
                21,
                6084L,
                "/title/rr9np-i-fell-for-my-friends-older-sister",
                "I Fell for My Friend's Older Sister",
            ),
        )

        val groups = findInSourceDuplicateGroups(listOf(bookA, bookB))

        groups.shouldBeEmpty()
    }

    @Test
    fun `does not merge same title across different sources`() {
        val sourceA = DuplicateMangaCandidate(
            manga = favManga(30, 100L, "/book-one", "Same Title"),
        )
        val sourceB = DuplicateMangaCandidate(
            manga = favManga(31, 200L, "/book-one", "Same Title"),
        )

        val groups = findInSourceDuplicateGroups(listOf(sourceA, sourceB))

        groups.shouldBeEmpty()
    }

    @Test
    fun `clusters transitive three-entry duplicates and detects tracker-linked duplicates`() {
        val a = DuplicateMangaCandidate(
            manga = favManga(40, 5020L, "/english-slug#08AxOn2p", "Japanese Title"),
        )
        val b = DuplicateMangaCandidate(
            manga = favManga(41, 5020L, "/japanese-slug", "Japanese Title"),
            maxChapterDateFetch = 500L,
        )
        val c = DuplicateMangaCandidate(
            manga = favManga(42, 5020L, "/english-slug", "English Title"),
            maxChapterDateFetch = 100L,
        )
        val tracked1 = DuplicateMangaCandidate(
            manga = favManga(50, 999L, "/jp-url", "JP Name"),
            trackerKeys = setOf(1L to 12345L),
            maxChapterDateFetch = 100L,
        )
        val tracked2 = DuplicateMangaCandidate(
            manga = favManga(51, 999L, "/en-url", "EN Name"),
            trackerKeys = setOf(1L to 12345L),
            maxChapterDateFetch = 900L,
        )

        val groups = findInSourceDuplicateGroups(listOf(a, b, c, tracked1, tracked2))

        groups.size shouldBe 2
        val cluster3 = groups.first { it.sourceId == 5020L }
        cluster3.kept.id shouldBe 41L
        cluster3.duplicates.map { it.id } shouldContainExactlyInAnyOrder listOf(40L, 42L)

        val trackerGroup = groups.first { it.sourceId == 999L }
        trackerGroup.kept.id shouldBe 51L
        trackerGroup.duplicates.map { it.id } shouldContainExactlyInAnyOrder listOf(50L)
        trackerGroup.matchReasons shouldContain DuplicateMatchReason.TRACKER
    }
}
