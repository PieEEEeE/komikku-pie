package mihon.feature.migration.list

import android.util.Log
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.migration.usecases.GetMigrationDuplicates
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.feature.migration.list.models.MigratingManga
import mihon.feature.migration.list.models.MigratingManga.SearchResult
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.registry.default.DefaultRegistrar
import kotlin.time.Duration.Companion.seconds

class MigrationListScreenModelTest {

    // Like an extension calling TODO()
    private val error = NotImplementedError("extension")

    private val current = Manga.create().copy(id = 1L, source = CURRENT_SOURCE_ID, url = "/current", ogTitle = TITLE)
    private val target = Manga.create().copy(id = 2L, source = TARGET_SOURCE_ID, url = "/target", ogTitle = TITLE)

    private val currentSource = source(CURRENT_SOURCE_ID)
    private val targetSource = source(TARGET_SOURCE_ID)

    private val migrationFlagsPref = InMemoryPreference("migration_flags", null, MigrationFlag.entries.toSet())

    private val sourcePreferences = mockk<SourcePreferences> {
        every { enabledLanguages } returns InMemoryPreference("languages", null, setOf("en"))
        every { migrationSources } returns InMemoryPreference("sources", null, listOf(TARGET_SOURCE_ID))
        every { migrationFlags } returns migrationFlagsPref
        every { migrationHideUnmatched } returns InMemoryPreference("hide_unmatched", null, false)
        every { migrationHideWithoutUpdates } returns InMemoryPreference("hide_without_updates", null, false)
        every { migrationPrioritizeByChapters } returns InMemoryPreference("by_chapters", null, false)
        every { migrationDeepSearchMode } returns InMemoryPreference("deep_search", null, false)
    }
    private val sourceManager = mockk<SourceManager> {
        every { getOrStub(CURRENT_SOURCE_ID) } returns currentSource
        every { getOrStub(TARGET_SOURCE_ID) } returns targetSource
        every { get(TARGET_SOURCE_ID) } returns targetSource
    }
    private val getManga = mockk<GetManga> {
        coEvery { await(current.id) } returns current
        coEvery { await(target.id) } returns target
    }
    private val getChaptersByMangaId = mockk<GetChaptersByMangaId> {
        coEvery { await(any(), any()) } returns emptyList()
    }
    private val networkToLocalManga = mockk<NetworkToLocalManga> {
        coEvery { this@mockk(any<Manga>(), any()) } returns target
    }

    // Fails the way an extension's Error does: UpdateMangaFromRemote returns it as the failure
    private val updateMangaFromRemote = mockk<UpdateMangaFromRemote> {
        coEvery { this@mockk(any<Manga>(), any(), any(), any(), any(), any()) } returns Result.failure(error)
        coEvery { this@mockk(any<Source>(), any(), any(), any(), any(), any(), any()) } returns Result.failure(error)
    }
    private val getMigrationDuplicates = mockk<GetMigrationDuplicates> {
        coEvery { this@mockk(any(), any()) } returns GetMigrationDuplicates.MigrationDuplicates(false, emptyList())
    }
    private val migrateManga = mockk<MigrateMangaUseCase>(relaxed = true)

    private lateinit var previousInjekt: InjektScope

    @BeforeEach
    fun setUp() {
        // screenModelScope runs on the main dispatcher
        Dispatchers.setMain(UnconfinedTestDispatcher())
        // Naming a title's source reads the source preferences from Injekt
        previousInjekt = Injekt
        Injekt = InjektScope(DefaultRegistrar()).apply { addSingleton(sourcePreferences) }
        // XLog isn't set up in unit tests, so logging a source's Error falls back to android.util.Log
        mockkStatic(Log::class)
        every { Log.getStackTraceString(any()) } returns ""
        every { Log.println(any(), any(), any()) } returns 0
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
        Injekt = previousInjekt
        Dispatchers.resetMain()
    }

    @Test
    fun `a search that throws an Error counts as not found and is logged`() = runBlocking<Unit> {
        coEvery { targetSource.getSearchManga(any(), any(), any()) } throws error

        val migrating = migratingManga(screenModel())

        withTimeout(10.seconds) { migrating.searchResult.first { it != SearchResult.Searching } } shouldBe
            SearchResult.NotFound
        verify { Log.println(Log.ERROR, any(), match { it.startsWith("Migration search failed in ") }) }
    }

    @Test
    fun `a match whose chapters and cover fail with an Error is still found`() = runBlocking<Unit> {
        coEvery { targetSource.getSearchManga(any(), any(), any()) } returns MangasPage(
            listOf(
                SManga.create().apply {
                    url = target.url
                    title = TITLE
                },
            ),
            hasNextPage = false,
        )

        val migrating = migratingManga(screenModel())

        withTimeout(10.seconds) { migrating.searchResult.first { it != SearchResult.Searching } }
            .shouldBeInstanceOf<SearchResult.Success>()
            .manga.id shouldBe target.id
        // The match has no cover, so its details are fetched too
        coVerify { updateMangaFromRemote(target, true, false, true, any(), any()) }
    }

    @Test
    fun `a title picked by hand whose chapters fail with an Error shows as not found`() = runBlocking<Unit> {
        val model = screenModel(runManually = true)
        val migrating = migratingManga(model)
        val missingChapters = CompletableDeferred<Unit>()

        model.useMangaForMigration(current.id, target.id) { missingChapters.complete(Unit) }

        // Called after the result is set
        withTimeout(10.seconds) { missingChapters.await() }
        migrating.searchResult.value shouldBe SearchResult.NotFound
    }

    @Test
    fun `showMigrateDialog includes in-library and duplicate counts when migrating`() = runBlocking<Unit> {
        val duplicate = Manga.create().copy(id = 3L, source = 30L, url = "/dup", ogTitle = TITLE, favorite = true)
        coEvery { targetSource.getSearchManga(any(), any(), any()) } returns MangasPage(
            listOf(
                SManga.create().apply {
                    url = target.url
                    title = TITLE
                },
            ),
            hasNextPage = false,
        )
        coEvery { getMigrationDuplicates(current, target) } returns GetMigrationDuplicates.MigrationDuplicates(
            targetInLibrary = true,
            duplicates = listOf(duplicate),
        )

        val model = screenModel()
        val migrating = migratingManga(model)
        val result = withTimeout(10.seconds) { migrating.searchResult.first { it != SearchResult.Searching } }
            .shouldBeInstanceOf<SearchResult.Success>()

        result.targetInLibrary shouldBe true
        result.duplicateIds shouldBe setOf(3L)

        model.showMigrateDialog(copy = false)
        val migrateDialog = model.state.value.dialog.shouldBeInstanceOf<MigrationListScreenModel.Dialog.Migrate>()
        migrateDialog.inLibraryCount shouldBe 1
        migrateDialog.duplicateCount shouldBe 1

        model.showMigrateDialog(copy = true)
        val copyDialog = model.state.value.dialog.shouldBeInstanceOf<MigrationListScreenModel.Dialog.Migrate>()
        copyDialog.inLibraryCount shouldBe 0
        copyDialog.duplicateCount shouldBe 0

        migrationFlagsPref.set(MigrationFlag.entries.toSet() - MigrationFlag.REMOVE_DUPLICATES)
        model.showMigrateDialog(copy = false)
        val noDedupeDialog = model.state.value.dialog.shouldBeInstanceOf<MigrationListScreenModel.Dialog.Migrate>()
        noDedupeDialog.inLibraryCount shouldBe 1
        noDedupeDialog.duplicateCount shouldBe 0
    }

    @Test
    fun `migrateMangas skips batch entry already removed as a duplicate of an earlier item`() = runBlocking<Unit> {
        val duplicateInBatch = Manga.create().copy(id = 3L, source = CURRENT_SOURCE_ID, url = "/dup", ogTitle = TITLE)
        coEvery { getManga.await(duplicateInBatch.id) } returns duplicateInBatch
        coEvery { targetSource.getSearchManga(any(), any(), any()) } returns MangasPage(
            listOf(
                SManga.create().apply {
                    url = target.url
                    title = TITLE
                },
            ),
            hasNextPage = false,
        )
        coEvery {
            migrateManga(
                current = current,
                target = target,
                replace = true,
                presetFlags = any(),
                onDuplicatesRemoved = any(),
                throttleFunc = any(),
            )
        } coAnswers {
            val callback = arg<(List<Long>) -> Unit>(4)
            callback(listOf(duplicateInBatch.id))
        }

        val model = screenModel(mangaIds = listOf(current.id, duplicateInBatch.id))
        val items = withTimeout(10.seconds) { model.state.first { it.items.size == 2 }.items }
        items.forEach { item ->
            withTimeout(10.seconds) { item.searchResult.first { it is SearchResult.Success } }
        }

        model.migrateMangas()
        withTimeout(10.seconds) { model.navigateBackEvent.first() }

        coVerify(exactly = 1) { migrateManga(current = current, target = target, replace = true, any(), any(), any()) }
        coVerify(exactly = 0) { migrateManga(current = duplicateInBatch, target = any(), replace = any(), any(), any(), any()) }
    }

    private fun screenModel(
        mangaIds: Collection<Long> = listOf(current.id),
        runManually: Boolean = false,
    ) = MigrationListScreenModel(
        mangaIds = mangaIds,
        extraSearchQuery = null,
        runManually = runManually,
        preferences = sourcePreferences,
        sourceManager = sourceManager,
        getManga = getManga,
        networkToLocalManga = networkToLocalManga,
        getChaptersByMangaId = getChaptersByMangaId,
        migrateManga = migrateManga,
        updateMangaFromRemote = updateMangaFromRemote,
        getMigrationDuplicates = getMigrationDuplicates,
    )

    private suspend fun migratingManga(model: MigrationListScreenModel): MigratingManga = withTimeout(10.seconds) {
        model.state.first { it.items.isNotEmpty() }.items.single()
    }

    private fun source(id: Long) = mockk<Source> {
        every { this@mockk.id } returns id
        every { name } returns "Source $id"
        every { lang } returns "en"
        every { getFilterList() } returns FilterList()
    }

    private companion object {
        const val CURRENT_SOURCE_ID = 10L
        const val TARGET_SOURCE_ID = 20L
        const val TITLE = "Some title"
    }
}
