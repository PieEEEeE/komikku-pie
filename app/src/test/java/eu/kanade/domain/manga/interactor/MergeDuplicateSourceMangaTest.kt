package eu.kanade.domain.manga.interactor

import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.DeleteChapters
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.History
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.service.DuplicateMatchReason
import tachiyomi.domain.manga.service.InSourceDuplicateGroup
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.track.model.Track
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import java.io.File
import java.util.Date

class MergeDuplicateSourceMangaTest {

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

    private val getFavorites = mockk<GetFavorites>()
    private val getChaptersByMangaId = mockk<GetChaptersByMangaId>()
    private val updateChapter = mockk<UpdateChapter>(relaxed = true)
    private val deleteChapters = mockk<DeleteChapters>(relaxed = true)
    private val getHistory = mockk<GetHistory>()
    private val upsertHistory = mockk<UpsertHistory>(relaxed = true)
    private val getCategories = mockk<GetCategories>()
    private val setMangaCategories = mockk<SetMangaCategories>(relaxed = true)
    private val getTracks = mockk<GetTracks>()
    private val insertTrack = mockk<InsertTrack>(relaxed = true)
    private val updateManga = mockk<UpdateManga>(relaxed = true)
    private val coverCache = mockk<CoverCache> {
        every { getCustomCoverFile(any()) } returns File("nonexistent-cover.jpg")
    }
    private val downloadManager = mockk<DownloadManager>(relaxed = true)
    private val source = mockk<Source> {
        every { name } returns "MangaFire"
    }
    private val sourceManager = mockk<SourceManager>().also {
        every { it.get(any()) } returns source
        every { it.getOrStub(any()) } returns source
    }
    private val libraryPreferences = mockk<LibraryPreferences> {
        every { deduplicateSourceChapters } returns InMemoryPreference(
            "pref_deduplicate_source_chapters",
            null,
            LibraryPreferences.DuplicateChapterMode.Disabled,
        )
    }

    private val interactor = MergeDuplicateSourceManga(
        getFavorites = getFavorites,
        getChaptersByMangaId = getChaptersByMangaId,
        updateChapter = updateChapter,
        deleteChapters = deleteChapters,
        getHistory = getHistory,
        upsertHistory = upsertHistory,
        getCategories = getCategories,
        setMangaCategories = setMangaCategories,
        getTracks = getTracks,
        insertTrack = insertTrack,
        updateManga = updateManga,
        coverCache = coverCache,
        downloadManager = downloadManager,
        sourceManager = sourceManager,
        libraryPreferences = libraryPreferences,
    )

    @Test
    fun `merge preserves chapters progress history categories tracks metadata and unfavorites duplicate`() = runTest {
        val kept = Manga.create().copy(
            id = 1L,
            source = 6084L,
            url = "/title/n3k88-test",
            ogTitle = "Test Book",
            ogDescription = "",
            favorite = true,
            dateAdded = 2000L,
            notes = "Kept note",
        )
        val duplicate = Manga.create().copy(
            id = 2L,
            source = 6084L,
            url = "/manga/test.n3k88",
            ogTitle = "Test Book",
            ogDescription = "Rich description",
            ogAuthor = "Author A",
            favorite = true,
            dateAdded = 1000L,
            notes = "Dup note",
        )

        val keptCh1 = Chapter.create().copy(
            id = 101L,
            mangaId = 1L,
            url = "/ch1-new",
            name = "Ch. 1",
            chapterNumber = 1.0,
            read = false,
            bookmark = false,
            lastPageRead = 2L,
            dateFetch = 5000L,
        )
        val dupCh1 = Chapter.create().copy(
            id = 201L,
            mangaId = 2L,
            url = "/ch1-old",
            name = "Ch. 1",
            chapterNumber = 1.0,
            read = true,
            bookmark = true,
            lastPageRead = 15L,
            dateFetch = 3000L,
        )

        coEvery { getChaptersByMangaId.await(1L) } returns listOf(keptCh1)
        coEvery { getChaptersByMangaId.await(2L) } returns listOf(dupCh1)
        coEvery { getHistory.await(1L) } returns emptyList()
        coEvery { getHistory.await(2L) } returns listOf(
            History(id = 1L, chapterId = 201L, readAt = Date(9000L), readDuration = 420L),
        )
        coEvery { getCategories.await(1L) } returns listOf(Category(1L, "Reading", 0L, 0L, false))
        coEvery { getCategories.await(2L) } returns listOf(Category(2L, "Favorites", 1L, 0L, false))
        coEvery { getTracks.await(1L) } returns emptyList()
        coEvery { getTracks.await(2L) } returns listOf(
            Track(
                id = 5L,
                mangaId = 2L,
                trackerId = 1L,
                remoteId = 999L,
                libraryId = null,
                title = "Test Book",
                lastChapterRead = 12.0,
                totalChapters = 50L,
                status = 1L,
                score = 8.0,
                remoteUrl = "https://example.org",
                startDate = 0L,
                finishDate = 0L,
                private = false,
            ),
        )

        val result = interactor.merge(
            groups = listOf(
                InSourceDuplicateGroup(
                    sourceId = 6084L,
                    kept = kept,
                    duplicates = listOf(duplicate),
                    matchReasons = setOf(DuplicateMatchReason.EMBEDDED_ID),
                ),
            ),
            deleteDownloads = true,
        )

        result.mergedGroups shouldBe 1
        result.removedEntries shouldBe 1

        coVerify(exactly = 1) {
            updateChapter.awaitAll(
                match { updates ->
                    updates.size == 1 &&
                        updates.first().id == 101L &&
                        updates.first().read == true &&
                        updates.first().bookmark == true &&
                        updates.first().lastPageRead == 15L &&
                        updates.first().dateFetch == 3000L
                },
            )
        }
        coVerify(exactly = 1) {
            upsertHistory.awaitAll(
                match { list ->
                    list.size == 1 &&
                        list.first().chapterId == 101L &&
                        list.first().readAt == Date(9000L) &&
                        list.first().sessionReadDuration == 420L
                },
            )
        }
        coVerify(exactly = 1) { setMangaCategories.await(1L, listOf(1L, 2L)) }
        coVerify(exactly = 1) {
            insertTrack.awaitAll(match { tracks -> tracks.size == 1 && tracks.first().mangaId == 1L })
        }
        coVerify(exactly = 1) {
            updateManga.awaitAll(
                match { updates ->
                    val keptUpd = updates.first { it.id == 1L }
                    val dupUpd = updates.first { it.id == 2L }
                    keptUpd.favorite == true &&
                        keptUpd.dateAdded == 1000L &&
                        keptUpd.description == "Rich description" &&
                        keptUpd.author == "Author A" &&
                        keptUpd.notes == "Kept note\n\nDup note" &&
                        dupUpd.favorite == false &&
                        dupUpd.dateAdded == 0L
                },
            )
        }
        verify(exactly = 1) { downloadManager.deleteManga(duplicate, source) }
    }
}
