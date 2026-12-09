package local.oss.chronicle.features.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackErrorKindTest {
    @Test
    fun `out of memory flag wins even when the message mentions a status code`() {
        assertEquals(PlaybackErrorKind.OUT_OF_MEMORY, PlaybackErrorKind.classify("Failed: 404", true))
    }

    @Test
    fun `out of memory flag wins with no message`() {
        assertEquals(PlaybackErrorKind.OUT_OF_MEMORY, PlaybackErrorKind.classify(null, true))
    }

    @Test
    fun `status codes in the message map to their kinds`() {
        assertEquals(PlaybackErrorKind.NOT_FOUND, PlaybackErrorKind.classify("HTTP 404", false))
        assertEquals(PlaybackErrorKind.UNAVAILABLE, PlaybackErrorKind.classify("HTTP 503", false))
        assertEquals(PlaybackErrorKind.UNAUTHORIZED, PlaybackErrorKind.classify("HTTP 401", false))
    }

    @Test
    fun `anything else is other`() {
        assertEquals(PlaybackErrorKind.OTHER, PlaybackErrorKind.classify("Decoder failed", false))
        assertEquals(PlaybackErrorKind.OTHER, PlaybackErrorKind.classify(null, false))
    }
}
