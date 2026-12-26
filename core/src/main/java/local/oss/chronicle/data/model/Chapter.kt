package local.oss.chronicle.data.model

import android.text.format.DateUtils
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import local.oss.chronicle.application.MILLIS_PER_SECOND
import local.oss.chronicle.data.local.ITrackRepository.Companion.TRACK_NOT_FOUND

@Entity
data class Chapter(
    @PrimaryKey(autoGenerate = true)
    val uid: Long = 0L,
    val title: String = "",
    val id: Long = 0L,
    val index: Long = 0L,
    val discNumber: Int = 1,
    // The number of milliseconds from the start of the containing track and the start of the chapter
    val startTimeOffset: Long = 0L,
    // The number of milliseconds between the start of the containing track and the end of the chapter
    val endTimeOffset: Long = 0L,
    val downloaded: Boolean = false,
    val trackId: String = TRACK_NOT_FOUND,
    val bookId: String = NO_AUDIOBOOK_FOUND_ID,
) : Comparable<Chapter> {
    val durationStr: String
        get() =
            DateUtils.formatElapsedTime(
                StringBuilder(),
                (endTimeOffset - startTimeOffset) / 1000,
            )

    /** A string representing the index but padded to [length] characters with zeroes */
    fun paddedIndex(length: Int): String {
        return index.toString().padStart(length, '0')
    }

    override fun compareTo(other: Chapter): Int {
        val discCompare = discNumber.compareTo(other.discNumber)
        if (discCompare != 0) {
            return discCompare
        }
        return index.compareTo(other.index)
    }
}

val EMPTY_CHAPTER = Chapter(uid = 0L, title = "")

/**
 * Returns the chapter which contains the [timeStamp] (the playback progress of the track containing
 * this chapter), or [EMPTY_TRACK] if there is no chapter
 */
fun List<Chapter>.getChapterAt(
    trackId: String,
    timeStamp: Long,
): Chapter {
    for (chapter in this) {
        if (chapter.trackId == trackId && timeStamp in chapter.startTimeOffset until chapter.endTimeOffset) {
            return chapter
        }
    }
    return EMPTY_CHAPTER
}

fun List<Chapter>.filterTransitionMarkers(minDurationMs: Long = MILLIS_PER_SECOND): List<Chapter> {
    if (isEmpty()) {
        return this
    }

    val trackHasMeaningfulChapter =
        groupBy { it.trackId }
            .mapValues { (_, trackChapters) ->
                trackChapters.any { chapter ->
                    (chapter.endTimeOffset - chapter.startTimeOffset) >= minDurationMs
                }
            }

    return filter { chapter ->
        !trackHasMeaningfulChapter.getValue(chapter.trackId) ||
            (chapter.endTimeOffset - chapter.startTimeOffset) >= minDurationMs
    }
}

class ChapterListConverter {
    @TypeConverter
    fun toChapterList(s: String): List<Chapter> {
        if (s.isEmpty()) {
            return emptyList()
        }
        return s.split(CHAPTER_SEPARATOR).map {
            val split = joinOverflowIntoTitle(it.split(FIELD_SEPARATOR))
            val discNumber = if (split.size >= 6) split[5].toInt() else 1
            val downloaded = if (split.size >= 7) split[6].toBoolean() else false
            val trackId = if (split.size >= 8) split[7] else TRACK_NOT_FOUND
            val bookId = if (split.size >= 9) split[8] else NO_AUDIOBOOK_FOUND_ID
            Chapter(
                uid = 0L, // Will be auto-generated on insert
                title = split[0],
                id = split[1].toLong(),
                index = split[2].toLong(),
                startTimeOffset = split[3].toLong(),
                endTimeOffset = split[4].toLong(),
                discNumber = discNumber,
                downloaded = downloaded,
                trackId = trackId,
                bookId = bookId,
            )
        }
    }

    // A little yikes but funny
    @TypeConverter
    fun toString(chapters: List<Chapter>): String {
        return chapters.joinToString(CHAPTER_SEPARATOR) {
            "${escapeTitle(it.title)}©${it.id}©${it.index}©${it.startTimeOffset}©${it.endTimeOffset}©${it.discNumber}©${it.downloaded}©${it.trackId}©${it.bookId}"
        }
    }

    companion object {
        private const val CHAPTER_SEPARATOR = "®"
        private const val FIELD_SEPARATOR = "©"

        /** Fields after the title in the current format. */
        private const val FIELDS_AFTER_TITLE = 8

        /**
         * The separators are ordinary characters, and audiobook chapter titles do contain them
         * ("© 2019 Publisher"). A title holding one split into extra fields, and reading the
         * book back threw. Titles are stored with them replaced; the text is otherwise kept.
         */
        internal fun escapeTitle(title: String): String =
            title
                .replace(FIELD_SEPARATOR, "(c)")
                .replace(CHAPTER_SEPARATOR, "(R)")

        /**
         * Reads rows written before [escapeTitle]: a full-format row with more fields than
         * expected had a "©" in its title, so the extra leading fields go back into the title.
         */
        internal fun joinOverflowIntoTitle(fields: List<String>): List<String> {
            val extra = fields.size - (FIELDS_AFTER_TITLE + 1)
            if (extra <= 0) return fields
            return listOf(fields.take(extra + 1).joinToString(FIELD_SEPARATOR)) + fields.drop(extra + 1)
        }
    }
}
