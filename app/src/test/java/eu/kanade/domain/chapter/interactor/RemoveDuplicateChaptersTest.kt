package eu.kanade.domain.chapter.interactor

import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.DeleteChapters
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga

class RemoveDuplicateChaptersTest {

    private val getChaptersByMangaId = mockk<GetChaptersByMangaId>()
    private val updateChapter = mockk<UpdateChapter>(relaxed = true)
    private val deleteChapters = mockk<DeleteChapters>(relaxed = true)
    private val downloadManager = mockk<DownloadManager>(relaxed = true)
    private val source = mockk<Source>(relaxed = true)

    private val interactor = RemoveDuplicateChapters(
        getChaptersByMangaId = getChaptersByMangaId,
        updateChapter = updateChapter,
        deleteChapters = deleteChapters,
        downloadManager = downloadManager,
    )

    private val manga = Manga.create().copy(id = 10L, source = 100L, ogTitle = "Test Manga")

    private fun chapter(
        id: Long,
        url: String,
        chapterNumber: Double,
        scanlator: String? = null,
        read: Boolean = false,
        bookmark: Boolean = false,
        lastPageRead: Long = 0L,
    ) = Chapter.create().copy(
        id = id,
        mangaId = manga.id,
        url = url,
        name = "Chapter $chapterNumber",
        chapterNumber = chapterNumber,
        scanlator = scanlator,
        read = read,
        bookmark = bookmark,
        lastPageRead = lastPageRead,
    )

    @Test
    fun `preview counts same-scanlator and all-scanlator duplicates including downloads`() = runTest {
        val chapters = listOf(
            chapter(1, "/c1-a", 1.0, "Group A"),
            chapter(2, "/c1-a-dup", 1.0, "Group A"),
            chapter(3, "/c1-b", 1.0, "Group B"),
            chapter(4, "/c2", 2.0, "Group A"),
        )
        coEvery { getChaptersByMangaId.await(manga.id) } returns chapters
        every {
            downloadManager.isChapterDownloaded(any(), any(), any(), any(), any())
        } answers { thirdArg<String>() in setOf("/c1-a", "/c1-a-dup") }

        val preview = interactor.preview(manga)

        preview.sameScanlatorCount shouldBe 1
        preview.sameScanlatorDownloadedCount shouldBe 1
        preview.allScanlatorsCount shouldBe 2
        preview.allScanlatorsDownloadedCount shouldBe 1
        preview.hasAnyDuplicates shouldBe true
    }

    @Test
    fun `await merges progress deletes duplicate chapters and optionally deletes downloads`() = runTest {
        val chapters = listOf(
            chapter(1, "/c1-a", 1.0, "Group A", read = false, lastPageRead = 0L),
            chapter(2, "/c1-a-dup", 1.0, "Group A", read = true, bookmark = true, lastPageRead = 9L),
        )
        coEvery { getChaptersByMangaId.await(manga.id) } returns chapters
        every {
            downloadManager.isChapterDownloaded(any(), any(), any(), any(), any())
        } answers { thirdArg<String>() == "/c1-a" }

        val removed = interactor.await(
            manga = manga,
            source = source,
            mode = LibraryPreferences.DuplicateChapterMode.SameScanlator,
            deleteDownloads = true,
        )

        removed shouldBe 1
        coVerify(exactly = 1) {
            updateChapter.awaitAll(
                match { updates ->
                    updates.size == 1 &&
                        updates.first().id == 1L &&
                        updates.first().read == true &&
                        updates.first().bookmark == true &&
                        updates.first().lastPageRead == 9L
                },
            )
        }
        verify(exactly = 1) {
            downloadManager.deleteChapters(match { it.map(Chapter::id) == listOf(2L) }, manga, source)
        }
        coVerify(exactly = 1) { deleteChapters.await(listOf(2L)) }
    }
}
