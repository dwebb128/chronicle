package local.oss.chronicle.data.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ChapterListConverterTest {
    private val converter = ChapterListConverter()

    private fun chapter(
        title: String,
        index: Long,
    ) = Chapter(
        title = title,
        id = 42L,
        index = index,
        startTimeOffset = index * 1_000L,
        endTimeOffset = (index + 1) * 1_000L,
        discNumber = 1,
        trackId = "plex:471",
        bookId = "plex:12345",
    )

    @Test
    fun `round trip keeps every field`() {
        val chapters = listOf(chapter("Opening", 1), chapter("Chapter 2", 2))
        assertThat(converter.toChapterList(converter.toString(chapters))).isEqualTo(chapters)
    }

    @Test
    fun `titles holding the separators survive a round trip`() {
        val chapters = listOf(chapter("© 2019 Publisher", 1), chapter("Brand® Intro", 2))

        val read = converter.toChapterList(converter.toString(chapters))

        assertThat(read.map { it.title }).containsExactly("(c) 2019 Publisher", "Brand(R) Intro").inOrder()
        assertThat(read.map { it.index }).containsExactly(1L, 2L).inOrder()
    }

    @Test
    fun `legacy row with a copyright sign in the title is read back`() {
        val legacy = "Credits © 2019©42©3©3000©4000©1©false©plex:471©plex:12345"

        val read = converter.toChapterList(legacy).single()

        assertThat(read.title).isEqualTo("Credits © 2019")
        assertThat(read.index).isEqualTo(3L)
        assertThat(read.trackId).isEqualTo("plex:471")
    }
}
