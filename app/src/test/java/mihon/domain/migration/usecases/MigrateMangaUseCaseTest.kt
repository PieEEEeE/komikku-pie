package mihon.domain.migration.usecases

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.Source
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.domain.source.models.RemoteMangaUpdate
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.History
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.domain.track.model.Track
import java.io.File
import java.util.Date

class MigrateMangaUseCaseTest {

    private val currentSource = mockk<Source>()
    private val targetSource = mockk<Source>()
    private val duplicateSource = mockk<Source>()

    private val sourcePreferences = mockk<SourcePreferences> {
        every { migrationFlags } returns InMemoryPreference("migration_flags", null, MigrationFlag.entries.toSet())
    }
    private val trackerManager = mockk<TrackerManager> {
        every { trackers } returns emptyList()
    }
    private val sourceManager = mockk<SourceManager> {
        every { get(CURRENT_SOURCE_ID) } returns currentSource
        every { get(TARGET_SOURCE_ID) } returns targetSource
        every { get(DUPLICATE_SOURCE_ID) } returns duplicateSource
    }
    private val downloadManager = mockk<DownloadManager>(relaxed = true)
    private val updateManga = mockk<UpdateManga>(relaxed = true) {
        coEvery { awaitAll(any()) } returns true
    }
    private val getChaptersByMangaId = mockk<GetChaptersByMangaId> {
        coEvery { await(any(), any()) } returns emptyList()
    }
    private val updateChapter = mockk<UpdateChapter>(relaxed = true)
    private val getCategories = mockk<GetCategories> {
        coEvery { await(any<Long>()) } returns emptyList()
    }
    private val setMangaCategories = mockk<SetMangaCategories>(relaxed = true)
    private val getTracks = mockk<GetTracks> {
        coEvery { await(any<Long>()) } returns emptyList()
    }
    private val insertTrack = mockk<InsertTrack>(relaxed = true)
    private val coverCache = mockk<CoverCache> {
        every { getCustomCoverFile(any()) } returns File("/nonexistent-custom-cover")
    }
    private val updateMangaFromRemote = mockk<UpdateMangaFromRemote>()
    private val getHistory = mockk<GetHistory> {
        coEvery { await(any()) } returns emptyList()
    }
    private val upsertHistory = mockk<UpsertHistory>(relaxed = true)
    private val getManga = mockk<GetManga> {
        coEvery { await(any()) } returns null
    }
    private val getMigrationDuplicates = mockk<GetMigrationDuplicates> {
        coEvery { this@mockk(any(), any()) } returns GetMigrationDuplicates.MigrationDuplicates(false, emptyList())
    }

    private lateinit var useCase: MigrateMangaUseCase

    @BeforeEach
    fun setUp() {
        useCase = MigrateMangaUseCase(
            sourcePreferences = sourcePreferences,
            trackerManager = trackerManager,
            sourceManager = sourceManager,
            downloadManager = downloadManager,
            updateManga = updateManga,
            getChaptersByMangaId = getChaptersByMangaId,
            updateChapter = updateChapter,
            getCategories = getCategories,
            setMangaCategories = setMangaCategories,
            getTracks = getTracks,
            insertTrack = insertTrack,
            coverCache = coverCache,
            updateMangaFromRemote = updateMangaFromRemote,
            getHistory = getHistory,
            upsertHistory = upsertHistory,
            getManga = getManga,
            getMigrationDuplicates = getMigrationDuplicates,
        )
    }

    @Test
    fun `merges reading data and removes duplicate entries when migrating with REMOVE_DUPLICATES`() = runBlocking {
        val current = manga(id = 1L, source = CURRENT_SOURCE_ID, favorite = true, dateAdded = 2000L, notes = "Note A")
        val target = manga(id = 2L, source = TARGET_SOURCE_ID, favorite = false, dateAdded = 0L, notes = "")
        val duplicate = manga(id = 3L, source = DUPLICATE_SOURCE_ID, favorite = true, dateAdded = 1000L, notes = "Note B")

        coEvery { getManga.await(1L) } returns current
        coEvery { getManga.await(2L) } returns target
        coEvery { getMigrationDuplicates(current, target) } returns GetMigrationDuplicates.MigrationDuplicates(
            targetInLibrary = false,
            duplicates = listOf(duplicate),
        )
        coEvery { updateMangaFromRemote(target, any(), true, any(), any(), any()) } returns
            Result.success(RemoteMangaUpdate(target, emptyList()))

        coEvery { getChaptersByMangaId.await(1L) } returns listOf(
            chapter(id = 101L, mangaId = 1L, number = 1.0, read = true, bookmark = false, lastPageRead = 10L),
            chapter(id = 102L, mangaId = 1L, number = 2.0, read = false, bookmark = true, lastPageRead = 5L),
        )
        coEvery { getChaptersByMangaId.await(3L) } returns listOf(
            chapter(id = 301L, mangaId = 3L, number = 1.0, read = false, bookmark = true, lastPageRead = 2L),
            chapter(id = 302L, mangaId = 3L, number = 2.0, read = true, bookmark = false, lastPageRead = 15L),
        )
        coEvery { getChaptersByMangaId.await(2L) } returns listOf(
            chapter(id = 201L, mangaId = 2L, number = 1.0, read = false, bookmark = false, lastPageRead = 0L),
            chapter(id = 202L, mangaId = 2L, number = 2.0, read = false, bookmark = false, lastPageRead = 0L),
        )

        coEvery { getHistory.await(1L) } returns listOf(History(1L, 101L, Date(1000L), 300L))
        coEvery { getHistory.await(3L) } returns listOf(History(2L, 301L, Date(2000L), 500L))

        coEvery { getCategories.await(1L) } returns listOf(category(10L))
        coEvery { getCategories.await(3L) } returns listOf(category(10L), category(20L))

        coEvery { getTracks.await(1L) } returns listOf(track(mangaId = 1L, trackerId = 1L, lastChapterRead = 5.0))
        coEvery { getTracks.await(3L) } returns listOf(
            track(mangaId = 3L, trackerId = 1L, lastChapterRead = 12.0),
            track(mangaId = 3L, trackerId = 2L, lastChapterRead = 8.0),
        )

        val chapterUpdatesSlot = slot<List<ChapterUpdate>>()
        coEvery { updateChapter.awaitAll(capture(chapterUpdatesSlot)) } returns Unit
        val historyUpdatesSlot = slot<List<HistoryUpdate>>()
        coEvery { upsertHistory.awaitAll(capture(historyUpdatesSlot)) } returns Unit
        val categoriesSlot = slot<List<Long>>()
        coEvery { setMangaCategories.await(2L, capture(categoriesSlot)) } returns Unit
        val tracksSlot = slot<List<Track>>()
        coEvery { insertTrack.awaitAll(capture(tracksSlot)) } returns Unit
        val mangaUpdatesSlot = slot<List<MangaUpdate>>()
        coEvery { updateManga.awaitAll(capture(mangaUpdatesSlot)) } returns true

        var removedIds: List<Long> = emptyList()
        useCase(
            current = current,
            target = target,
            replace = true,
            presetFlags = MigrationFlag.entries.toSet(),
            onDuplicatesRemoved = { removedIds = it },
        )

        // Both chapters should merge read, bookmark, and highest lastPageRead
        val ch1 = chapterUpdatesSlot.captured.single { it.id == 201L }
        ch1.read shouldBe true
        ch1.bookmark shouldBe true
        ch1.lastPageRead shouldBe 10L
        val ch2 = chapterUpdatesSlot.captured.single { it.id == 202L }
        ch2.read shouldBe true
        ch2.bookmark shouldBe true
        ch2.lastPageRead shouldBe 15L

        // History should take latest readAt and sum durations from merged sources
        val hist1 = historyUpdatesSlot.captured.single { it.chapterId == 201L }
        hist1.readAt shouldBe Date(2000L)
        hist1.sessionReadDuration shouldBe 800L

        // Categories should be unioned without duplicates
        categoriesSlot.captured shouldContainExactlyInAnyOrder listOf(10L, 20L)

        // Tracks should pick highest progress per trackerId and keep distinct trackers
        tracksSlot.captured.associate { it.trackerId to it.lastChapterRead } shouldBe mapOf(1L to 12.0, 2L to 8.0)

        // Downloads deleted for both current and duplicate
        verify { downloadManager.deleteManga(current, currentSource) }
        verify { downloadManager.deleteManga(duplicate, duplicateSource) }

        // Current and duplicate unfavorited; target favorited with earliest dateAdded and merged notes
        val updatesById = mangaUpdatesSlot.captured.associateBy { it.id }
        updatesById[1L]?.favorite shouldBe false
        updatesById[3L]?.favorite shouldBe false
        updatesById[2L]?.favorite shouldBe true
        updatesById[2L]?.dateAdded shouldBe 1000L
        updatesById[2L]?.notes shouldBe "Note A\n\nNote B"
        removedIds shouldContainExactly listOf(3L)
    }

    @Test
    fun `preserves existing target data when migrating into a target already in library`() = runBlocking {
        val current = manga(id = 1L, source = CURRENT_SOURCE_ID, favorite = true, dateAdded = 2000L, notes = "Current note")
        val target = manga(id = 2L, source = TARGET_SOURCE_ID, favorite = true, dateAdded = 1500L, notes = "Target note")

        coEvery { getManga.await(1L) } returns current
        coEvery { getManga.await(2L) } returns target
        coEvery { getMigrationDuplicates(current, target) } returns GetMigrationDuplicates.MigrationDuplicates(
            targetInLibrary = true,
            duplicates = emptyList(),
        )
        coEvery { updateMangaFromRemote(target, any(), true, any(), any(), any()) } returns
            Result.success(RemoteMangaUpdate(target, emptyList()))

        coEvery { getChaptersByMangaId.await(1L) } returns listOf(
            chapter(id = 101L, mangaId = 1L, number = 1.0, read = false, bookmark = false, lastPageRead = 3L),
            chapter(id = 102L, mangaId = 1L, number = 2.0, read = true, bookmark = false, lastPageRead = 20L),
        )
        coEvery { getChaptersByMangaId.await(2L) } returns listOf(
            chapter(id = 201L, mangaId = 2L, number = 1.0, read = true, bookmark = true, lastPageRead = 12L),
            chapter(id = 202L, mangaId = 2L, number = 2.0, read = false, bookmark = true, lastPageRead = 4L),
        )

        coEvery { getHistory.await(1L) } returns listOf(History(1L, 101L, Date(1000L), 200L))
        coEvery { getHistory.await(2L) } returns listOf(History(2L, 201L, Date(3000L), 900L))

        coEvery { getCategories.await(1L) } returns listOf(category(10L))
        coEvery { getCategories.await(2L) } returns listOf(category(20L))

        coEvery { getTracks.await(1L) } returns listOf(
            track(mangaId = 1L, trackerId = 1L, lastChapterRead = 5.0),
            track(mangaId = 1L, trackerId = 2L, lastChapterRead = 10.0),
        )
        coEvery { getTracks.await(2L) } returns listOf(
            track(mangaId = 2L, trackerId = 1L, lastChapterRead = 25.0),
        )

        val chapterUpdatesSlot = slot<List<ChapterUpdate>>()
        coEvery { updateChapter.awaitAll(capture(chapterUpdatesSlot)) } returns Unit
        val historyUpdatesSlot = slot<List<HistoryUpdate>>()
        coEvery { upsertHistory.awaitAll(capture(historyUpdatesSlot)) } returns Unit
        val categoriesSlot = slot<List<Long>>()
        coEvery { setMangaCategories.await(2L, capture(categoriesSlot)) } returns Unit
        val tracksSlot = slot<List<Track>>()
        coEvery { insertTrack.awaitAll(capture(tracksSlot)) } returns Unit
        val mangaUpdatesSlot = slot<List<MangaUpdate>>()
        coEvery { updateManga.awaitAll(capture(mangaUpdatesSlot)) } returns true

        useCase(
            current = current,
            target = target,
            replace = true,
            presetFlags = MigrationFlag.entries.toSet() - MigrationFlag.REMOVE_DUPLICATES,
        )

        // Existing target chapter 1 stays read/bookmarked with lastPageRead 12; chapter 2 becomes read & stays bookmarked
        val ch1 = chapterUpdatesSlot.captured.single { it.id == 201L }
        ch1.read shouldBe true
        ch1.bookmark shouldBe true
        ch1.lastPageRead shouldBe 12L
        val ch2 = chapterUpdatesSlot.captured.single { it.id == 202L }
        ch2.read shouldBe true
        ch2.bookmark shouldBe true
        ch2.lastPageRead shouldBe 20L

        // History keeps target's newer readAt (3000) and only adds source's duration (200), not double-counting 900
        val hist1 = historyUpdatesSlot.captured.single { it.chapterId == 201L }
        hist1.readAt shouldBe Date(3000L)
        hist1.sessionReadDuration shouldBe 200L

        // Target's existing category preserved alongside current's category
        categoriesSlot.captured shouldContainExactlyInAnyOrder listOf(20L, 10L)

        // Target's tracker 1 (progress 25) is not overwritten by lower progress (5); tracker 2 is added
        tracksSlot.captured.map { it.trackerId } shouldContainExactly listOf(2L)

        // Target keeps earlier dateAdded (1500) and merges notes without losing target note
        val updatesById = mangaUpdatesSlot.captured.associateBy { it.id }
        updatesById[1L]?.favorite shouldBe false
        updatesById[2L]?.favorite shouldBe true
        updatesById[2L]?.dateAdded shouldBe 1500L
        updatesById[2L]?.notes shouldBe "Target note\n\nCurrent note"
    }

    @Test
    fun `copy does not remove duplicates even when REMOVE_DUPLICATES is selected`() = runBlocking {
        val current = manga(id = 1L, source = CURRENT_SOURCE_ID, favorite = true, dateAdded = 1000L, notes = "")
        val target = manga(id = 2L, source = TARGET_SOURCE_ID, favorite = false, dateAdded = 0L, notes = "")
        val duplicate = manga(id = 3L, source = DUPLICATE_SOURCE_ID, favorite = true, dateAdded = 1000L, notes = "")

        coEvery { getManga.await(1L) } returns current
        coEvery { getManga.await(2L) } returns target
        coEvery { getMigrationDuplicates(current, target) } returns GetMigrationDuplicates.MigrationDuplicates(
            targetInLibrary = false,
            duplicates = listOf(duplicate),
        )
        coEvery { updateMangaFromRemote(target, any(), true, any(), any(), any()) } returns
            Result.success(RemoteMangaUpdate(target, emptyList()))

        val mangaUpdatesSlot = slot<List<MangaUpdate>>()
        coEvery { updateManga.awaitAll(capture(mangaUpdatesSlot)) } returns true

        useCase(
            current = current,
            target = target,
            replace = false,
            presetFlags = MigrationFlag.entries.toSet(),
        )

        coVerify(exactly = 0) { getMigrationDuplicates(any(), any()) }
        mangaUpdatesSlot.captured.map { it.id } shouldContainExactly listOf(2L)
    }

    private fun manga(
        id: Long,
        source: Long,
        favorite: Boolean,
        dateAdded: Long,
        notes: String,
    ): Manga {
        return Manga.create().copy(
            id = id,
            source = source,
            url = "/manga/$id",
            ogTitle = "Title",
            favorite = favorite,
            dateAdded = dateAdded,
            notes = notes,
        )
    }

    private fun chapter(
        id: Long,
        mangaId: Long,
        number: Double,
        read: Boolean,
        bookmark: Boolean,
        lastPageRead: Long,
    ): Chapter {
        return Chapter.create().copy(
            id = id,
            mangaId = mangaId,
            chapterNumber = number,
            read = read,
            bookmark = bookmark,
            lastPageRead = lastPageRead,
            dateFetch = 100L,
        )
    }

    private fun category(id: Long): Category {
        return Category(
            id = id,
            name = "Category $id",
            order = id,
            flags = 0L,
            hidden = false,
        )
    }

    private fun track(mangaId: Long, trackerId: Long, lastChapterRead: Double): Track {
        return Track(
            id = 0L,
            mangaId = mangaId,
            trackerId = trackerId,
            remoteId = trackerId * 100,
            libraryId = null,
            title = "Title",
            lastChapterRead = lastChapterRead,
            totalChapters = 0L,
            status = 0L,
            score = 0.0,
            remoteUrl = "",
            startDate = 0L,
            finishDate = 0L,
            private = false,
        )
    }

    private companion object {
        const val CURRENT_SOURCE_ID = 10L
        const val TARGET_SOURCE_ID = 20L
        const val DUPLICATE_SOURCE_ID = 30L
    }
}
