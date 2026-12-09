package local.oss.chronicle.features.player

/** Maximum cause-chain depth inspected; guards against self-referencing cause chains. */
private const val MAX_CAUSE_DEPTH = 16

/**
 * True when [throwable] or anything in its cause chain is an [OutOfMemoryError].
 *
 * Media3 reports an OOM while loading media (e.g. parsing the sample table of a very long MP4)
 * as an `ExoPlaybackException` wrapping `Loader.UnexpectedLoaderException`, so the OOM is never
 * the top-level throwable. Pure and Android-free so it can be moved to a shared module and reused
 * by other apps (e.g. Wear OS).
 */
fun isOutOfMemory(throwable: Throwable?): Boolean {
    var current: Throwable? = throwable
    var depth = 0
    while (current != null && depth < MAX_CAUSE_DEPTH) {
        if (current is OutOfMemoryError) return true
        current = current.cause
        depth++
    }
    return false
}
