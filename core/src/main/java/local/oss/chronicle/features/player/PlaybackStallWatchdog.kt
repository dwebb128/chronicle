package local.oss.chronicle.features.player

/**
 * Detects a stream that has silently stopped loading and decides what to do about it.
 *
 * **Why this exists.** A stream can stall with no [androidx.media3.common.PlaybackException]
 * at all: after a long pause the player sits in `STATE_BUFFERING` with `playWhenReady=true`,
 * the buffered position never moves, and nothing reaches `onPlayerError`, so
 * [PlaybackErrorRecoveryHandler] never runs. Before this class, only restarting the app got
 * playback going again.
 *
 * The service calls [onTick] about once a second while the player is buffering with play
 * pressed. A stall is measured from the last time the buffered position advanced:
 *  - at each of [rebuildAfterMs] the stream is rebuilt from a fresh connection
 *    ([Action.REBUILD_STREAM]), the same thing an app restart does;
 *  - at [offerLocalAfterMs], if a downloaded copy can serve the current position, the user is
 *    asked whether to play it ([Action.OFFER_LOCAL_FALLBACK]). Asked once per stall.
 *
 * Local playback never counts as a stall here: a `file://` source that buffers is a disk or
 * partial-file problem a new connection can't fix.
 *
 * Pure logic with an injected clock, so it's unit-testable without a player.
 */
class PlaybackStallWatchdog(
    private val rebuildAfterMs: List<Long> = DEFAULT_REBUILD_AFTER_MS,
    private val offerLocalAfterMs: Long = DEFAULT_OFFER_LOCAL_AFTER_MS,
) {
    enum class Action { NONE, REBUILD_STREAM, OFFER_LOCAL_FALLBACK }

    companion object {
        val DEFAULT_REBUILD_AFTER_MS: List<Long> = listOf(15_000L, 40_000L)
        const val DEFAULT_OFFER_LOCAL_AFTER_MS: Long = 60_000L
    }

    private var stallStartMs: Long? = null
    private var lastBufferedPositionMs: Long = Long.MIN_VALUE
    private var rebuildsDone = 0
    private var offeredLocal = false

    /** Elapsed stall time in ms, or 0 when no stall is being tracked. */
    fun stallDurationMs(nowMs: Long): Long = stallStartMs?.let { nowMs - it } ?: 0L

    /**
     * @param nowMs monotonic clock (e.g. `SystemClock.elapsedRealtime()`)
     * @param isStalled player is in `STATE_BUFFERING` with `playWhenReady=true`
     * @param isStreaming the current item plays from an http(s) URL
     * @param bufferedPositionMs the player's buffered position in the current item
     * @param hasLocalFallback a downloaded copy can serve the current position
     */
    fun onTick(
        nowMs: Long,
        isStalled: Boolean,
        isStreaming: Boolean,
        bufferedPositionMs: Long,
        hasLocalFallback: Boolean,
    ): Action {
        if (!isStalled || !isStreaming) {
            reset()
            return Action.NONE
        }
        val start = stallStartMs
        if (start == null || bufferedPositionMs > lastBufferedPositionMs) {
            // First stalled tick, or data is still arriving: (re)start the clock. Progress
            // means the connection works, so the escalation starts over too.
            if (start != null) {
                rebuildsDone = 0
                offeredLocal = false
            }
            stallStartMs = nowMs
            lastBufferedPositionMs = bufferedPositionMs
            return Action.NONE
        }
        // A rebuild re-prepares the player, which can report a lower buffered position. Track
        // the lower value without restarting the clock, so only real loading counts as progress.
        if (bufferedPositionMs < lastBufferedPositionMs) {
            lastBufferedPositionMs = bufferedPositionMs
        }

        val elapsed = nowMs - start
        if (!offeredLocal && hasLocalFallback && elapsed >= offerLocalAfterMs) {
            offeredLocal = true
            return Action.OFFER_LOCAL_FALLBACK
        }
        if (rebuildsDone < rebuildAfterMs.size && elapsed >= rebuildAfterMs[rebuildsDone]) {
            rebuildsDone++
            return Action.REBUILD_STREAM
        }
        return Action.NONE
    }

    fun reset() {
        stallStartMs = null
        lastBufferedPositionMs = Long.MIN_VALUE
        rebuildsDone = 0
        offeredLocal = false
    }
}

/**
 * Decides whether a downloaded file can stand in for a stalled stream.
 *
 * A file that is shorter than the size Plex reports normally isn't played (see
 * [local.oss.chronicle.data.model.MediaItemTrack.isCachedFileComplete]): seeking past its end
 * stalls with no error. As a fallback it's still useful when it covers the current position,
 * so this compares the byte offset the position implies with what's on disk.
 */
object LocalFallbackPolicy {
    /** Bytes the file must extend past the current position, so playback doesn't stall at once. */
    const val MIN_HEADROOM_BYTES: Long = 1_048_576L

    fun canServePosition(
        positionMs: Long,
        durationMs: Long,
        expectedSizeBytes: Long,
        localLengthBytes: Long,
    ): Boolean {
        if (localLengthBytes <= 0L) return false
        // Size or duration unknown: an existing non-empty file is the best evidence available.
        if (expectedSizeBytes <= 0L || durationMs <= 0L) return true
        if (localLengthBytes >= expectedSizeBytes) return true
        val fraction = positionMs.coerceIn(0L, durationMs).toDouble() / durationMs
        val impliedOffset = (fraction * expectedSizeBytes).toLong()
        return impliedOffset + MIN_HEADROOM_BYTES <= localLengthBytes
    }
}
