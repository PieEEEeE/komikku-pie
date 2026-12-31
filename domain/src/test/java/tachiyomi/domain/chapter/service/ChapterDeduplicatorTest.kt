package tachiyomi.domain.chapter.service

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences

class ChapterDeduplicatorTest {

    private fun chapter(
        id: Long,
        url: String,
        name: String,
        chapterNumber: Double,
        scanlator: String? = null,
        read: Boolean = false,
        bookmark: Boolean = false,
        lastPageRead: Long = 0L,
        sourceOrder: Long = id,
    ) = Chapter.create().copy(
        id = id,
        mangaId = 1L,
        url = url,
        name = name,
        chapterNumber = chapterNumber,
        scanlator = scanlator,
        read = read,
        bookmark = bookmark,
        lastPageRead = lastPageRead,
        sourceOrder = sourceOrder,
    )

    @Test
    fun `disabled mode keeps all chapters untouched`() {
        val chapters = listOf(
            chapter(id = 1, url = "/c1-a", name = "Chapter 1", chapterNumber = 1.0, scanlator = "Group A"),
            chapter(id = 2, url = "/c1-b", name = "Chapter 1", chapterNumber = 1.0, scanlator = "Group A"),
        )

        val result = deduplicateSourceChapters(chapters, LibraryPreferences.DuplicateChapterMode.Disabled)

        result.kept shouldContainExactly chapters
        result.removed.shouldBeEmpty()
        result.progressUpdates.shouldBeEmpty()
    }

    @Test
    fun `same scanlator mode removes duplicates with same normalized scanlator and keeps distinct scanlators`() {
        val ch1a = chapter(id = 1, url = "/c1-a", name = "Ch. 1", chapterNumber = 1.0, scanlator = "Group A")
        val ch1aDup = chapter(id = 2, url = "/c1-a-dup", name = "Chapter 1", chapterNumber = 1.0, scanlator = "  group   a ")
        val ch1b = chapter(id = 3, url = "/c1-b", name = "Ch. 1", chapterNumber = 1.0, scanlator = "Group B")
        val ch2 = chapter(id = 4, url = "/c2", name = "Ch. 2", chapterNumber = 2.0, scanlator = "Group A")

        val result = deduplicateSourceChapters(
            chapters = listOf(ch1a, ch1aDup, ch1b, ch2),
            mode = LibraryPreferences.DuplicateChapterMode.SameScanlator,
        )

        result.kept.map { it.url } shouldContainExactly listOf("/c1-a", "/c1-b", "/c2")
        result.removed.map { it.url } shouldContainExactly listOf("/c1-a-dup")
        countDuplicateChapters(listOf(ch1a, ch1aDup, ch1b, ch2), LibraryPreferences.DuplicateChapterMode.SameScanlator) shouldBe 1
    }

    @Test
    fun `all scanlators mode collapses duplicates across different scanlators`() {
        val ch1a = chapter(id = 1, url = "/c1-a", name = "Ch. 1", chapterNumber = 1.0, scanlator = "Group A")
        val ch1b = chapter(id = 2, url = "/c1-b", name = "Ch. 1", chapterNumber = 1.0, scanlator = "Group B")
        val ch2 = chapter(id = 3, url = "/c2", name = "Ch. 2", chapterNumber = 2.0, scanlator = null)

        val result = deduplicateSourceChapters(
            chapters = listOf(ch1a, ch1b, ch2),
            mode = LibraryPreferences.DuplicateChapterMode.AllScanlators,
        )

        result.kept.map { it.url } shouldContainExactly listOf("/c1-a", "/c2")
        result.removed.map { it.url } shouldContainExactly listOf("/c1-b")
        countDuplicateChapters(listOf(ch1a, ch1b, ch2), LibraryPreferences.DuplicateChapterMode.AllScanlators) shouldBe 2 - 1
    }

    @Test
    fun `unrecognized chapters are deduplicated only when normalized names match`() {
        val prologue = chapter(id = 1, url = "/prologue", name = "Prologue", chapterNumber = -1.0)
        val prologueDup = chapter(id = 2, url = "/prologue-2", name = "  prologue ", chapterNumber = -1.0)
        val epilogue = chapter(id = 3, url = "/epilogue", name = "Epilogue", chapterNumber = -1.0)

        val result = deduplicateSourceChapters(
            chapters = listOf(prologue, prologueDup, epilogue),
            mode = LibraryPreferences.DuplicateChapterMode.SameScanlator,
        )

        result.kept.map { it.url } shouldContainExactly listOf("/prologue", "/epilogue")
        result.removed.map { it.url } shouldContainExactly listOf("/prologue-2")
    }

    @Test
    fun `prefers downloaded chapter and merges read bookmark and page progress from dropped duplicates`() {
        val ch1Read = chapter(
            id = 1,
            url = "/c1-read",
            name = "Ch. 1",
            chapterNumber = 1.0,
            read = true,
            bookmark = true,
            lastPageRead = 18L,
        )
        val ch1Downloaded = chapter(
            id = 2,
            url = "/c1-dl",
            name = "Ch. 1",
            chapterNumber = 1.0,
            read = false,
            bookmark = false,
            lastPageRead = 3L,
        )

        val result = deduplicateSourceChapters(
            chapters = listOf(ch1Read, ch1Downloaded),
            mode = LibraryPreferences.DuplicateChapterMode.SameScanlator,
            isDownloaded = { it.url == "/c1-dl" },
        )

        result.kept.size shouldBe 1
        result.kept.first().url shouldBe "/c1-dl"
        result.kept.first().read shouldBe true
        result.kept.first().bookmark shouldBe true
        result.kept.first().lastPageRead shouldBe 18L
        result.removed.map { it.url } shouldContainExactly listOf("/c1-read")
        result.progressUpdates.size shouldBe 1
        result.progressUpdates.first().id shouldBe 2L
        result.progressUpdates.first().read shouldBe true
        result.progressUpdates.first().bookmark shouldBe true
        result.progressUpdates.first().lastPageRead shouldBe 18L
    }

    @Test
    fun `sync deduplication prefers existing database url to avoid churn and preserves db progress`() {
        val existingDb = chapter(
            id = 42,
            url = "/c5-existing",
            name = "Ch. 5",
            chapterNumber = 5.0,
            read = false,
            lastPageRead = 5L,
        )
        val existingDupInDb = chapter(
            id = 43,
            url = "/c5-new",
            name = "Ch. 5",
            chapterNumber = 5.0,
            read = true,
            bookmark = true,
            lastPageRead = 12L,
        )
        val freshA = chapter(id = -1, url = "/c5-brand-new", name = "Ch. 5", chapterNumber = 5.0)
        val freshB = chapter(id = -1, url = "/c5-existing", name = "Ch. 5", chapterNumber = 5.0)
        val freshC = chapter(id = -1, url = "/c5-new", name = "Ch. 5", chapterNumber = 5.0)

        val result = deduplicateSourceChapters(
            chapters = listOf(freshA, freshB, freshC),
            mode = LibraryPreferences.DuplicateChapterMode.SameScanlator,
            existingByUrl = mapOf(
                existingDb.url to existingDb,
                existingDupInDb.url to existingDupInDb,
            ),
        )

        // existingDupInDb has read/bookmark progress so it wins over existingDb and brand-new URL
        result.kept.map { it.url } shouldContainExactly listOf("/c5-new")
        result.removed.map { it.url } shouldContainExactly listOf("/c5-brand-new", "/c5-existing")
    }
}
