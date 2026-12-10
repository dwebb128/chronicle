package local.oss.chronicle.features.login

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import local.oss.chronicle.data.sources.plex.FakePlexPrefsRepo
import local.oss.chronicle.data.sources.plex.IPlexLoginRepo
import local.oss.chronicle.data.sources.plex.model.OAuthResponse
import local.oss.chronicle.features.auth.PlexAuthState
import local.oss.chronicle.util.Event
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelCancelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val dispatcher = StandardTestDispatcher()
    private lateinit var plexLoginRepo: IPlexLoginRepo
    private lateinit var prefs: FakePlexPrefsRepo
    private lateinit var viewModel: LoginViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        plexLoginRepo = mockk(relaxed = true)
        every { plexLoginRepo.loginEvent } returns
            MutableLiveData(Event(IPlexLoginRepo.LoginState.NOT_LOGGED_IN))
        coEvery { plexLoginRepo.checkForOAuthAccessToken(any()) } returns null
        prefs = FakePlexPrefsRepo()
        viewModel = LoginViewModel(plexLoginRepo, prefs)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `cancel during a resumed poll cancels and clears the persisted PIN id`() =
        runTest(dispatcher) {
            prefs.oAuthTempId = 4242L
            val flow = viewModel.resumeAuthWithPersistedPin(4242L)
            testScheduler.runCurrent()
            assertTrue(flow.value is PlexAuthState.Polling)

            viewModel.cancelAndForgetAuth()

            assertTrue(flow.value is PlexAuthState.Cancelled)
            assertEquals(-1L, viewModel.persistedOAuthPinId())

            // the fragment resets after observing Cancelled: back to idle
            viewModel.resetAuth()
            assertEquals(PlexAuthState.Idle, flow.value)
        }

    @Test
    fun `login tap during a resumed poll replaces it with a fresh sign-in`() =
        runTest(dispatcher) {
            prefs.oAuthTempId = 4242L
            val resumed = viewModel.resumeAuthWithPersistedPin(4242L)
            testScheduler.runCurrent()
            assertTrue(resumed.value is PlexAuthState.Polling)
            coEvery { plexLoginRepo.postOAuthPin(strong = true) } returns
                OAuthResponse(id = 9L, clientIdentifier = "c", code = "A".repeat(25), authToken = null)

            val flow = viewModel.startChromeCustomTabsAuth()

            val state = flow.value
            assertTrue("expected a fresh flow, was $state", state is PlexAuthState.WaitingForUser)
            assertEquals(9L, (state as PlexAuthState.WaitingForUser).pinId)
            // stop the fresh flow's poll loop (real-clock timeout never fires in virtual time)
            viewModel.cancelAndForgetAuth()
        }

    @Test
    fun `forgetPersistedAuth clears the persisted PIN id`() {
        prefs.oAuthTempId = 4242L
        viewModel.forgetPersistedAuth()
        assertEquals(-1L, prefs.oAuthTempId)
    }
}
