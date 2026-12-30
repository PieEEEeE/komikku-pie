package mihon.domain.migration.usecases

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.model.Track

class GetMigrationDuplicatesTest {

    private val getDuplicateLibraryManga = mockk<GetDuplicateLibraryManga>()
    private val getTracks = mockk<GetTracks> {
        coEvery { await(any<List<Long>>()) } returns emptyMap()
    }

    private val useCase = GetMigrationDuplicates(
        getDuplicateLibraryManga = getDuplicateLibraryManga,
        getTracks = getTracks,
    )

    @Test
    fun `matches exact normalized titles and excludes substring false positives`() = runBlocking {
        val current = manga(id = 1L, title = "Hero", favorite = true)
        val target = manga(id = 2L, title = "Hero", favorite = false)
        val exactDuplicate = manga(id = 3L, title = "  hero  ", favorite = true)
        val substringFalsePositive = manga(id = 4L, title = "My Hero Academia", favorite = true)
        val notFavorite = manga(id = 5L, title = "Hero", favorite = false)

        coEvery { getDuplicateLibraryManga(current) } returns listOf(
            MangaWithChapterCount(exactDuplicate, 10),
            MangaWithChapterCount(substringFalsePositive, 50),
            MangaWithChapterCount(notFavorite, 5),
        )
        coEvery { getDuplicateLibraryManga(target) } returns emptyList()

        val result = useCase(current, target)

        result.targetInLibrary shouldBe false
        result.duplicates.map { it.id } shouldContainExactly listOf(3L)
    }

    @Test
    fun `matches different-title duplicates that share a tracker with non-zero remoteId`() = runBlocking {
        val current = manga(id = 1L, title = "Solo Leveling", favorite = true)
        val target = manga(id = 2L, title = "Only I Level Up", favorite = true)
        val trackerMatch = manga(id = 3L, title = "Na Honjaman Level Up", favorite = true)
        val zeroRemoteId = manga(id = 4L, title = "Other Series", favorite = true)

        coEvery { getDuplicateLibraryManga(current) } returns listOf(
            MangaWithChapterCount(trackerMatch, 100),
            MangaWithChapterCount(zeroRemoteId, 20),
        )
        coEvery { getDuplicateLibraryManga(target) } returns emptyList()
        coEvery { getTracks.await(any<List<Long>>()) } returns mapOf(
            1L to listOf(track(mangaId = 1L, trackerId = 1L, remoteId = 121496L), track(mangaId = 1L, trackerId = 2L, remoteId = 0L)),
            3L to listOf(track(mangaId = 3L, trackerId = 1L, remoteId = 121496L)),
            4L to listOf(track(mangaId = 4L, trackerId = 2L, remoteId = 0L)),
        )

        val result = useCase(current, target)

        result.targetInLibrary shouldBe true
        result.duplicates.map { it.id } shouldContainExactly listOf(3L)
    }

    @Test
    fun `never returns current or target in duplicates list`() = runBlocking {
        val current = manga(id = 1L, title = "One Piece", favorite = true)
        val target = manga(id = 2L, title = "One Piece", favorite = true)

        coEvery { getDuplicateLibraryManga(current) } returns listOf(
            MangaWithChapterCount(current, 100),
            MangaWithChapterCount(target, 200),
        )
        coEvery { getDuplicateLibraryManga(target) } returns listOf(
            MangaWithChapterCount(current, 100),
            MangaWithChapterCount(target, 200),
        )

        val result = useCase(current, target)

        result.targetInLibrary shouldBe true
        result.duplicates.shouldBeEmpty()
    }

    private fun manga(id: Long, title: String, favorite: Boolean): Manga {
        return Manga.create().copy(
            id = id,
            source = id * 10,
            url = "/manga/$id",
            ogTitle = title,
            favorite = favorite,
        )
    }

    private fun track(mangaId: Long, trackerId: Long, remoteId: Long): Track {
        return Track(
            id = 0L,
            mangaId = mangaId,
            trackerId = trackerId,
            remoteId = remoteId,
            libraryId = null,
            title = "",
            lastChapterRead = 0.0,
            totalChapters = 0L,
            status = 0L,
            score = 0.0,
            remoteUrl = "",
            startDate = 0L,
            finishDate = 0L,
            private = false,
        )
    }
}
