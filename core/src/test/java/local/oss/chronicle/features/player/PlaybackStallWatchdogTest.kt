package local.oss.chronicle.features.player

import com.google.common.truth.Truth.assertThat
import local.oss.chronicle.features.player.PlaybackStallWatchdog.Action
import org.junit.Test

class PlaybackStallWatchdogTest {
    private val watchdog = PlaybackStallWatchdog()

    /** Ticks once a second from [fromS] to [toS] inclusive with a frozen buffer; returns non-NONE actions by second. */
    private fun stallSeconds(
        fromS: Int,
        toS: Int,
        buffered: Long = 5_000L,
        hasLocal: Boolean = false,
        streaming: Boolean = true,
    ): Map<Int, Action> =
        (fromS..toS)
            .associateWith { s ->
                watchdog.onTick(s * 1_000L, isStalled = true, isStreaming = streaming, bufferedPositionMs = buffered, hasLocalFallback = hasLocal)
            }.filterValues { it != Action.NONE }

    @Test
    fun `frozen stream is rebuilt at 15s and 40s`() {
        assertThat(stallSeconds(0, 59)).containsExactly(15, Action.REBUILD_STREAM, 40, Action.REBUILD_STREAM)
    }

    @Test
    fun `local copy is offered once at 60s when available`() {
        val actions = stallSeconds(0, 120, hasLocal = true)
        assertThat(actions).containsExactly(15, Action.REBUILD_STREAM, 40, Action.REBUILD_STREAM, 60, Action.OFFER_LOCAL_FALLBACK)
    }

    @Test
    fun `no offer without a local copy`() {
        assertThat(stallSeconds(0, 120).values).doesNotContain(Action.OFFER_LOCAL_FALLBACK)
    }

    @Test
    fun `local playback is never treated as a stall`() {
        assertThat(stallSeconds(0, 120, hasLocal = true, streaming = false)).isEmpty()
    }

    @Test
    fun `buffer progress restarts the clock and the escalation`() {
        assertThat(stallSeconds(0, 20)).containsExactly(15, Action.REBUILD_STREAM)
        // Data arrives at 21s: the connection works again.
        watchdog.onTick(21_000L, isStalled = true, isStreaming = true, bufferedPositionMs = 9_000L, hasLocalFallback = false)
        val after = stallSeconds(22, 50, buffered = 9_000L)
        assertThat(after).containsExactly(36, Action.REBUILD_STREAM)
    }

    @Test
    fun `lower buffered position after a rebuild is not progress`() {
        stallSeconds(0, 15)
        // Re-prepare reports less buffered; the clock keeps running, so the second rebuild still lands at 40s.
        assertThat(stallSeconds(16, 45, buffered = 4_000L)).containsExactly(40, Action.REBUILD_STREAM)
    }

    @Test
    fun `leaving the stall resets everything`() {
        stallSeconds(0, 30)
        watchdog.onTick(31_000L, isStalled = false, isStreaming = true, bufferedPositionMs = 5_000L, hasLocalFallback = false)
        assertThat(watchdog.stallDurationMs(31_000L)).isEqualTo(0L)
        assertThat(stallSeconds(100, 116)).containsExactly(115, Action.REBUILD_STREAM)
    }
}

class LocalFallbackPolicyTest {
    private val mb = 1_048_576L

    @Test
    fun `empty or missing file can't serve`() {
        assertThat(LocalFallbackPolicy.canServePosition(0L, 1_000L, 100 * mb, 0L)).isFalse()
    }

    @Test
    fun `complete file always serves`() {
        assertThat(LocalFallbackPolicy.canServePosition(999_999L, 1_000_000L, 100 * mb, 100 * mb)).isTrue()
    }

    @Test
    fun `unknown size or duration trusts an existing file`() {
        assertThat(LocalFallbackPolicy.canServePosition(500L, 1_000L, 0L, mb)).isTrue()
        assertThat(LocalFallbackPolicy.canServePosition(500L, 0L, 100 * mb, mb)).isTrue()
    }

    @Test
    fun `partial file serves only positions it covers with headroom`() {
        // Half the file on disk.
        assertThat(LocalFallbackPolicy.canServePosition(400_000L, 1_000_000L, 100 * mb, 50 * mb)).isTrue()
        assertThat(LocalFallbackPolicy.canServePosition(600_000L, 1_000_000L, 100 * mb, 50 * mb)).isFalse()
        // Right at the edge: no headroom left.
        assertThat(LocalFallbackPolicy.canServePosition(500_000L, 1_000_000L, 100 * mb, 50 * mb)).isFalse()
    }
}
