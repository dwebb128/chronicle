package local.oss.chronicle.features.auth

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import local.oss.chronicle.data.sources.plex.IPlexLoginRepo
import local.oss.chronicle.data.sources.plex.model.OAuthResponse
import local.oss.chronicle.util.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/**
 * Regression test for the process-death OAuth loop (B2): the OS kills the app
 * while the user authenticates in the browser (aggressive on Vivo/Oppo/Xiaomi;
 * reporter u/N3Pi_cs is on a Vivo Y21d). The app relaunches via the callback
 * deep link, AuthReturnActivity notifies AuthCoordinatorSingleton — but no
 * coordinator is registered (the old one died with the process), MainActivity
 * shows the login screen again, and NOTHING polls the PIN id that survives in
 * PlexPrefsRepo.oAuthTempId. The user taps login again → new PIN → browser →
 * same kill → loop, exactly as reported ("the app reopens, and the process
 * repeats in a loop").
 *
 * When the login screen starts with an unexpired persisted PIN, the app must
 * resume polling that PIN instead of stranding it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlexAuthCoordinatorResumeTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private lateinit var plexLoginRepo: IPlexLoginRepo
    private lateinit var loginEvent: MutableLiveData<Event<IPlexLoginRepo.LoginState>>

    @Before
    fun setUp() {
        plexLoginRepo = mockk(relaxed = true)
        loginEvent = MutableLiveData(Event(IPlexLoginRepo.LoginState.AWAITING_LOGIN_RESULTS))
        every { plexLoginRepo.loginEvent } returns loginEvent
    }

    /**
     * Coordinator under test runs in [backgroundScope] (auto-cancelled by runTest)
     * and on the test's virtual clock (timeouts fire in virtual time), so a
     * failing expectation can never spin the poll loop at full CPU speed and
     * OOM the test worker; the 10 s dispatch timeout is a further guard.
     */
    private fun runCoordinatorTest(
        block: suspend TestScope.(PlexAuthCoordinator) -> Unit,
    ) = runTest(timeout = 10.seconds) {
        val coordinator =
            PlexAuthCoordinator(
                plexLoginRepo,
                backgroundScope,
                ticker = PlexAuthCoordinator.Ticker { testScheduler.currentTime },
            )
        block(coordinator)
        coordinator.dispose()
    }

    @Test
    fun `resumeAuth polls the persisted PIN immediately and reaches Success on a linked PIN`() =
        runCoordinatorTest { coordinator ->
            val persistedPinId = 4242L
            var linked = false
            val polledPinIds = mutableListOf<Long>()
            coEvery { plexLoginRepo.checkForOAuthAccessToken(any()) } answers {
                val id = firstArg<Long>()
                polledPinIds.add(id)
                if (linked && id == persistedPinId) {
                    // The user had completed auth in the browser before the process died;
                    // the PIN now carries a token, so the repo flips login state.
                    loginEvent.value = Event(IPlexLoginRepo.LoginState.LOGGED_IN_FULLY)
                }
                null
            }

            // A brand-new coordinator, as constructed after a process restart — its
            // state is Idle, no PIN was created in this process.
            assertEquals(PlexAuthState.Idle, coordinator.state.value)

            val flow = coordinator.resumeAuth(persistedPinId)

            // First poll happens immediately (the PIN expires after 15–30 min; the user
            // just came back from the browser and is waiting), then at the normal cadence.
            runCurrent()
            assertTrue(
                "an immediate check of the persisted PIN must happen on resume",
                polledPinIds.isNotEmpty() && polledPinIds.first() == persistedPinId,
            )
            advanceTimeBy(PlexAuthCoordinator.POLLING_INTERVAL_MS + 100)
            runCurrent()
            assertTrue(
                "expected Polling, was ${flow.value}",
                flow.value is PlexAuthState.Polling,
            )

            // The user's earlier browser auth lands on the server: polling alone must
            // carry the resumed flow to Success — no new PIN, no new browser round-trip.
            linked = true
            advanceTimeBy(PlexAuthCoordinator.POLLING_INTERVAL_MS + 100)
            runCurrent()
            assertEquals(
                "a resumed flow must reach Success by polling the persisted PIN",
                PlexAuthState.Success(),
                flow.value,
            )
            coVerify(exactly = 0) { plexLoginRepo.postOAuthPin(any()) }
        }

    @Test
    fun `resumed PIN with a short code in the poll response exposes it in Polling pinCode`() =
        runCoordinatorTest { coordinator ->
            coEvery { plexLoginRepo.checkForOAuthAccessToken(any()) } returns
                OAuthResponse(id = 4242L, clientIdentifier = "c", code = "6Y2D", authToken = null)

            val flow = coordinator.resumeAuth(4242L)
            runCurrent()

            val polling = flow.value as PlexAuthState.Polling
            assertEquals("6Y2D", polling.pinCode)
            assertTrue(polling.shouldShowManualFallback)
            // Reused the poll response: no extra PIN was created.
            coVerify(exactly = 0) { plexLoginRepo.postOAuthPin(any()) }
        }

    @Test
    fun `resumed PIN with a 25 char strong code does not expose it`() =
        runCoordinatorTest { coordinator ->
            coEvery { plexLoginRepo.checkForOAuthAccessToken(any()) } returns
                OAuthResponse(id = 4242L, clientIdentifier = "c", code = "A".repeat(25), authToken = null)

            val flow = coordinator.resumeAuth(4242L)
            runCurrent()
            advanceTimeBy(PlexAuthCoordinator.POLLING_INTERVAL_MS + 100)
            runCurrent()

            assertEquals("", (flow.value as PlexAuthState.Polling).pinCode)
        }

    @Test
    fun `cancel from a resumed poll yields Cancelled and stops polling`() =
        runCoordinatorTest { coordinator ->
            coEvery { plexLoginRepo.checkForOAuthAccessToken(any()) } returns null
            val flow = coordinator.resumeAuth(4242L)
            runCurrent()
            assertTrue(coordinator.isResumedFlowActive())

            coordinator.cancelAuth()
            assertTrue(flow.value is PlexAuthState.Cancelled)
            assertTrue(!coordinator.isResumedFlowActive())

            coVerify(exactly = 1) { plexLoginRepo.checkForOAuthAccessToken(any()) }
            advanceTimeBy(PlexAuthCoordinator.POLLING_INTERVAL_MS * 3)
            runCurrent()
            coVerify(exactly = 1) { plexLoginRepo.checkForOAuthAccessToken(any()) }
            assertTrue(flow.value is PlexAuthState.Cancelled)
        }

    @Test
    fun `resumeAuth on an expired PIN ends in Timeout, not in an infinite poll`() =
        runCoordinatorTest { coordinator ->
            val persistedPinId = 7777L
            // PIN never gains a token (it expired server-side; getAuthPin 404s and the
            // repo keeps returning nothing useful) and login state never flips.
            coEvery { plexLoginRepo.checkForOAuthAccessToken(any()) } returns null

            val flow = coordinator.resumeAuth(persistedPinId)

            // Resume is bounded by the PIN's remaining server-side lifetime, not the
            // full fresh-flow timeout — a dead PIN must fail fast so the user can retry.
            // The ticker is the test scheduler's virtual clock, so advancing past
            // RESUME_TIMEOUT_MS in poll steps fires the timeout deterministically.
            var remaining = PlexAuthCoordinator.RESUME_TIMEOUT_MS + PlexAuthCoordinator.POLLING_INTERVAL_MS
            while (remaining > 0) {
                advanceTimeBy(PlexAuthCoordinator.POLLING_INTERVAL_MS)
                runCurrent()
                remaining -= PlexAuthCoordinator.POLLING_INTERVAL_MS
            }

            assertEquals(PlexAuthState.Timeout, flow.value)
            assertTrue(
                "resume timeout (${PlexAuthCoordinator.RESUME_TIMEOUT_MS}ms) must not exceed the " +
                    "fresh-flow timeout (${PlexAuthCoordinator.TIMEOUT_MS}ms)",
                PlexAuthCoordinator.RESUME_TIMEOUT_MS <= PlexAuthCoordinator.TIMEOUT_MS,
            )
        }
}
