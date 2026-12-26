package local.oss.chronicle.util

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class DetachedSyncTest {
    @Test
    fun `work keeps running when the screen that waited on it is cancelled`() =
        runBlocking {
            val release = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Unit>()
            // UNDISPATCHED: the waiter must have started the sync before it's cancelled.
            val waiter =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    DetachedSync
                        .launch("survives") {
                            release.await()
                            finished.complete(Unit)
                        }.join()
                }
            waiter.cancel()
            release.complete(Unit)

            withTimeout(5_000) { finished.await() }
        }

    @Test
    fun `starting the same key while it runs joins the running job`() =
        runBlocking {
            val runs = AtomicInteger()
            val release = CompletableDeferred<Unit>()
            val first =
                DetachedSync.launch("dedupe") {
                    runs.incrementAndGet()
                    release.await()
                }
            val second = DetachedSync.launch("dedupe") { runs.incrementAndGet() }

            assertThat(second).isSameInstanceAs(first)
            release.complete(Unit)
            withTimeout(5_000) { first.join() }
            assertThat(runs.get()).isEqualTo(1)
        }

    @Test
    fun `a finished key can run again`() =
        runBlocking {
            val runs = AtomicInteger()
            withTimeout(5_000) { DetachedSync.launch("again") { runs.incrementAndGet() }.join() }
            withTimeout(5_000) { DetachedSync.launch("again") { runs.incrementAndGet() }.join() }
            assertThat(runs.get()).isEqualTo(2)
        }
}
