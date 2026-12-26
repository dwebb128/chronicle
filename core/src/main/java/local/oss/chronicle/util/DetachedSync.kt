package local.oss.chronicle.util

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs per-key background work that must outlive the screen that started it.
 *
 * The book details screen refreshes tracks and chapters with several round trips to the server.
 * Run in `viewModelScope`, leaving the screen cancelled it (`JobCancellationException`), and
 * chapters are written only at the end, so a remote server's latency plus normal browsing
 * meant they were never stored. Work started here survives that; starting the same key again
 * while it runs joins the running job instead of starting a second one.
 */
object DetachedSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = ConcurrentHashMap<String, Job>()

    /** Starts [block] for [key], or returns the job already running for it. Join it to wait. */
    fun launch(
        key: String,
        block: suspend () -> Unit,
    ): Job {
        val job =
            running.compute(key) { _, existing ->
                existing?.takeIf { it.isActive } ?: scope.launch {
                    try {
                        block()
                    } catch (e: Exception) {
                        Timber.e("Detached sync $key failed: $e")
                    }
                }
            }!!
        job.invokeOnCompletion { running.remove(key, job) }
        return job
    }
}
