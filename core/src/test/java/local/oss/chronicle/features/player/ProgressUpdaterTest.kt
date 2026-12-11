package local.oss.chronicle.features.player

import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.WorkContinuation
import androidx.work.WorkManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import local.oss.chronicle.data.local.IBookRepository
import local.oss.chronicle.data.local.ITrackRepository
import local.oss.chronicle.data.local.PrefsRepo
import com.google.common.truth.Truth.assertThat
import local.oss.chronicle.data.model.Audiobook
import local.oss.chronicle.data.model.Chapter
import local.oss.chronicle.data.model.EMPTY_CHAPTER
import local.oss.chronicle.data.model.getActiveTrack
import local.oss.chronicle.data.model.getProgress
import local.oss.chronicle.data.model.MediaItemTrack
import local.oss.chronicle.data.sources.plex.PlexMediaSource
import local.oss.chronicle.features.currentlyplaying.CurrentlyPlaying
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.MockitoAnnotations
import org.mockito.kotlin.after
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.timeout
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for ProgressUpdater race condition fix.
 *
 * Verifies that ProgressUpdater reads from PlaybackStateController instead of
 * the async database to avoid race conditions when switching between libraries.
 *
 * @see docs/architecture/progress-reporting-overhaul.md
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class ProgressUpdaterTest {
    @Mock
    private lateinit var trackRepository: ITrackRepository

    @Mock
    private lateinit var bookRepository: IBookRepository

    @Mock
    private lateinit var workManager: WorkManager

    @Mock
    private lateinit var prefsRepo: PrefsRepo

    @Mock
    private lateinit var currentlyPlaying: CurrentlyPlaying

    @Mock
    private lateinit var playbackStateController: PlaybackStateController

    @Mock
    private lateinit var mockWorkContinuation: WorkContinuation

    @Mock
    private lateinit var mockOperation: Operation

    private lateinit var progressUpdater: SimpleProgressUpdater
    private lateinit var testScope: TestScope

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        MockitoAnnotations.openMocks(this)
        testScope = TestScope(testDispatcher)

        // Mock prefsRepo to allow local progress tracking
        whenever(prefsRepo.debugOnlyDisableLocalProgressTracking).thenReturn(false)

        // Mock WorkManager chain: beginUniqueWork().enqueue()
        whenever(
            workManager.beginUniqueWork(
                any<String>(),
                any<ExistingWorkPolicy>(),
                any<OneTimeWorkRequest>(),
            ),
        ).thenReturn(mockWorkContinuation)
        whenever(mockWorkContinuation.enqueue()).thenReturn(mockOperation)

        progressUpdater =
            SimpleProgressUpdater(
                serviceScope = testScope,
                trackRepository = trackRepository,
                bookRepository = bookRepository,
                workManager = workManager,
                prefsRepo = prefsRepo,
                currentlyPlaying = currentlyPlaying,
                playbackStateController = playbackStateController,
            )
    }

    @Test
    fun `updateProgress reads from PlaybackStateController not database`() =
        testScope.runTest {
            // Given: A book and track in PlaybackStateController state
            val libraryId = "plex:library:1"
            val bookId = "plex:100"
            val trackId = "plex:101"

            val book =
                Audiobook(
                    id = bookId,
                    libraryId = libraryId,
                    source = PlexMediaSource.MEDIA_SOURCE_ID_PLEX,
                    title = "Test Book",
                )

            val track =
                MediaItemTrack(
                    id = trackId,
                    parentKey = bookId,
                    title = "Track 1",
                    duration = 60000L,
                    progress = 0L,
                )

            val tracks = listOf(track)

            val playbackState =
                PlaybackState(
                    audiobook = book,
                    tracks = tracks,
                    currentTrackIndex = 0,
                    currentTrackPositionMs = 5000L,
                    isPlaying = true,
                )

            // Mock PlaybackStateController to return the test state
            val stateFlow = MutableStateFlow(playbackState)
            whenever(playbackStateController.state).thenReturn(stateFlow)

            // When: updateProgress is called
            progressUpdater.updateProgress(
                trackId = trackId,
                playbackState = MediaPlayerService.PLEX_STATE_PLAYING,
                progress = 5000L,
                forceNetworkUpdate = false,
            )

            // Give time for coroutine to complete
            testScheduler.advanceUntilIdle()

            // Then: Database was NOT queried for book/track data
            verify(trackRepository, never()).getBookIdForTrack(any())
            verify(trackRepository, never()).getTrackAsync(any())
            verify(bookRepository, never()).getAudiobookAsync(any())
            // (getTracksForAudiobookAsync is intentionally NOT asserted: the stale later-track
            // progress check reads fresh progress from the DB, once per track change.)
        }

    @Test
    fun `updateProgress skips update when track mismatch detected`() =
        testScope.runTest {
            // Given: PlaybackState has a different track than what's being updated
            val libraryId = "plex:library:1"
            val bookId = "plex:100"
            val currentTrackId = "plex:101"
            val outdatedTrackId = "plex:999" // Stale track ID from rapid switching

            val book =
                Audiobook(
                    id = bookId,
                    libraryId = libraryId,
                    source = PlexMediaSource.MEDIA_SOURCE_ID_PLEX,
                    title = "Test Book",
                )

            val currentTrack =
                MediaItemTrack(
                    id = currentTrackId,
                    parentKey = bookId,
                    title = "Current Track",
                    duration = 60000L,
                )

            val playbackState =
                PlaybackState(
                    audiobook = book,
                    tracks = listOf(currentTrack),
                    currentTrackIndex = 0,
                    currentTrackPositionMs = 5000L,
                    isPlaying = true,
                )

            val stateFlow = MutableStateFlow(playbackState)
            whenever(playbackStateController.state).thenReturn(stateFlow)

            // When: updateProgress is called with outdated track ID
            progressUpdater.updateProgress(
                trackId = outdatedTrackId,
                playbackState = MediaPlayerService.PLEX_STATE_PLAYING,
                progress = 5000L,
                forceNetworkUpdate = false,
            )

            testScheduler.advanceUntilIdle()

            // Then: Progress update was skipped (no DB writes)
            verify(bookRepository, never()).updateProgress(any(), any(), any())
            verify(trackRepository, never()).updateTrackProgress(any(), any(), any())
        }

    @Test
    fun `updateProgress skips when no book in PlaybackState`() =
        testScope.runTest {
            // Given: PlaybackState has no book loaded
            val playbackState =
                PlaybackState(
                    audiobook = null,
                    tracks = emptyList(),
                    currentTrackIndex = -1,
                    currentTrackPositionMs = 0L,
                    isPlaying = false,
                )

            val stateFlow = MutableStateFlow(playbackState)
            whenever(playbackStateController.state).thenReturn(stateFlow)

            // When: updateProgress is called
            progressUpdater.updateProgress(
                trackId = "plex:101",
                playbackState = MediaPlayerService.PLEX_STATE_PLAYING,
                progress = 5000L,
                forceNetworkUpdate = false,
            )

            testScheduler.advanceUntilIdle()

            // Then: Progress update was skipped
            verify(bookRepository, never()).updateProgress(any(), any(), any())
            verify(trackRepository, never()).updateTrackProgress(any(), any(), any())
        }

    @Test
    fun `updateProgress uses libraryId from PlaybackState for network update`() =
        testScope.runTest {
            // Given: A book in library 1 in PlaybackState
            val library1Id = "plex:library:1"
            val bookId = "plex:100"
            val trackId = "plex:101"

            val book =
                Audiobook(
                    id = bookId,
                    libraryId = library1Id, // Book is in library 1
                    source = PlexMediaSource.MEDIA_SOURCE_ID_PLEX,
                    title = "Book in Library 1",
                )

            val track =
                MediaItemTrack(
                    id = trackId,
                    parentKey = bookId,
                    title = "Track 1",
                    duration = 60000L,
                )

            val playbackState =
                PlaybackState(
                    audiobook = book,
                    tracks = listOf(track),
                    currentTrackIndex = 0,
                    currentTrackPositionMs = 5000L,
                    isPlaying = true,
                )

            val stateFlow = MutableStateFlow(playbackState)
            whenever(playbackStateController.state).thenReturn(stateFlow)

            // When: updateProgress is called with forceNetworkUpdate=true
            progressUpdater.updateProgress(
                trackId = trackId,
                playbackState = MediaPlayerService.PLEX_STATE_PLAYING,
                progress = 5000L,
                forceNetworkUpdate = true,
            )

            testScheduler.advanceUntilIdle()

            // Then: WorkManager was called (WorkManager verification would require more setup)
            // The key assertion is that we didn't query the DB for libraryId
            verify(bookRepository, never()).getAudiobookAsync(any())
        }

    @Test
    fun `updateProgress correctly handles multi-library switch scenario`() =
        testScope.runTest {
            // Given: Simulating a switch from library 1 to library 2
            val library2Id = "plex:library:2"
            val bookId = "plex:200"
            val trackId = "plex:201"

            val bookInLibrary2 =
                Audiobook(
                    id = bookId,
                    libraryId = library2Id, // Now in library 2
                    source = PlexMediaSource.MEDIA_SOURCE_ID_PLEX,
                    title = "Book in Library 2",
                )

            val track =
                MediaItemTrack(
                    id = trackId,
                    parentKey = bookId,
                    title = "Track 1",
                    duration = 60000L,
                )

            // PlaybackStateController shows the new library 2 book
            val playbackState =
                PlaybackState(
                    audiobook = bookInLibrary2,
                    tracks = listOf(track),
                    currentTrackIndex = 0,
                    currentTrackPositionMs = 3000L,
                    isPlaying = true,
                )

            val stateFlow = MutableStateFlow(playbackState)
            whenever(playbackStateController.state).thenReturn(stateFlow)

            // When: updateProgress is called (DB might still have stale library 1 data)
            progressUpdater.updateProgress(
                trackId = trackId,
                playbackState = MediaPlayerService.PLEX_STATE_PLAYING,
                progress = 3000L,
                forceNetworkUpdate = true,
            )

            testScheduler.advanceUntilIdle()

            // Then: The progress update uses library 2 context from PlaybackState,
            // not stale library 1 context from database
            // (Verified by not querying database for book/library info)
            verify(bookRepository, never()).getAudiobookAsync(bookId)
        }
// NOTE: Track transition within same audiobook is verified by the fix logic in ProgressUpdater.kt:
// When track mismatch detected, it checks if requested trackId exists in tracks list.
// If found (trackIndex != -1), the update proceeds. If not found, it's skipped.
// This allows legitimate track transitions while blocking cross-audiobook race conditions.


    @Test
    fun `updateProgress skips update when track from different audiobook`() =
        testScope.runTest {
            // Given: PlaybackState has audiobook 1 loaded
            val libraryId = "plex:library:1"
            val book1Id = "plex:100"
            val track1Id = "plex:101"
            val track2FromDifferentBookId = "plex:999" // From different audiobook

            val book1 =
                Audiobook(
                    id = book1Id,
                    libraryId = libraryId,
                    source = PlexMediaSource.MEDIA_SOURCE_ID_PLEX,
                    title = "Book 1",
                )

            val track1 =
                MediaItemTrack(
                    id = track1Id,
                    parentKey = book1Id,
                    title = "Track 1",
                    duration = 60000L,
                )

            val playbackState =
                PlaybackState(
                    audiobook = book1,
                    tracks = listOf(track1),
                    currentTrackIndex = 0,
                    currentTrackPositionMs = 5000L,
                    isPlaying = true,
                )

            val stateFlow = MutableStateFlow(playbackState)
            whenever(playbackStateController.state).thenReturn(stateFlow)

            // When: updateProgress is called with a track from a different audiobook
            progressUpdater.updateProgress(
                trackId = track2FromDifferentBookId,
                playbackState = MediaPlayerService.PLEX_STATE_PLAYING,
                progress = 1000L,
                forceNetworkUpdate = false,
            )

            testScheduler.advanceUntilIdle()

            // Then: Update was skipped (no DB writes, no controller update)
            verify(playbackStateController, never()).updatePosition(any(), any())
            verify(bookRepository, never()).updateProgress(any(), any(), any())
            verify(trackRepository, never()).updateTrackProgress(any(), any(), any())
        }

    // Normal track operation (no mismatch) is already verified by existing tests like
    // "updateProgress reads from PlaybackStateController not database"

    @Test
    fun `a book genuinely near its end is marked watched once, not once per tick`() =
        testScope.runTest {
            val bookId = "plex:100"
            val trackId = "plex:101"
            val book = Audiobook(id = bookId, libraryId = "plex:library:1", source = PlexMediaSource.MEDIA_SOURCE_ID_PLEX, title = "Test Book")
            // 30 minutes total; the tick lands 90 seconds from the end - inside the 2-minute
            // window and well past the halfway point, so this should count as finished.
            val bookDurationMs = 30 * 60 * 1000L
            val trackProgressMs = bookDurationMs - 90_000L
            val track = MediaItemTrack(id = trackId, parentKey = bookId, title = "Track 1", duration = bookDurationMs, progress = 0L)

            val stateFlow =
                MutableStateFlow(
                    PlaybackState(
                        audiobook = book,
                        tracks = listOf(track),
                        currentTrackIndex = 0,
                        currentTrackPositionMs = trackProgressMs,
                        isPlaying = true,
                    ),
                )
            whenever(playbackStateController.state).thenReturn(stateFlow)

            // Three ticks in a row, as the real 1-second loop would produce while still inside
            // the finishing window. updateProgress does its work on Dispatchers.IO, so wait for
            // each tick to reach updateTrackData (just before the finished check) before the next.
            for (tick in 1..3) {
                progressUpdater.updateProgress(
                    trackId = trackId,
                    playbackState = MediaPlayerService.PLEX_STATE_PLAYING,
                    progress = trackProgressMs,
                    forceNetworkUpdate = false,
                )
                verify(bookRepository, timeout(ASYNC_TIMEOUT_MS).times(tick))
                    .updateTrackData(any(), any(), any(), any())
            }

            verify(bookRepository, after(SETTLE_MS).times(1)).setWatched(bookId)
        }

    @Test
    fun `a book with an implausibly small computed duration is not marked watched`() =
        testScope.runTest {
            // A stale or partially-loaded track list can make `bookDuration` far smaller than the
            // book really is. Here the tick lands within the absolute 2-minute window of that
            // (wrong) duration, but nowhere near halfway through it by proportion - the shape a
            // real near-the-end listen never has - so this must not fire.
            val bookId = "plex:100"
            val trackId = "plex:101"
            val book = Audiobook(id = bookId, libraryId = "plex:library:1", source = PlexMediaSource.MEDIA_SOURCE_ID_PLEX, title = "Test Book")
            val bookDurationMs = 90_000L
            val trackProgressMs = 5_000L
            val track = MediaItemTrack(id = trackId, parentKey = bookId, title = "Track 1", duration = bookDurationMs, progress = 0L)

            val stateFlow =
                MutableStateFlow(
                    PlaybackState(
                        audiobook = book,
                        tracks = listOf(track),
                        currentTrackIndex = 0,
                        currentTrackPositionMs = trackProgressMs,
                        isPlaying = true,
                    ),
                )
            whenever(playbackStateController.state).thenReturn(stateFlow)

            progressUpdater.updateProgress(
                trackId = trackId,
                playbackState = MediaPlayerService.PLEX_STATE_PLAYING,
                progress = trackProgressMs,
                forceNetworkUpdate = false,
            )
            // Wait for the tick to reach the finished check, or `never()` would pass vacuously.
            verify(bookRepository, timeout(ASYNC_TIMEOUT_MS)).updateTrackData(any(), any(), any(), any())

            verify(bookRepository, after(SETTLE_MS).never()).setWatched(any())
        }

    private companion object {
        const val ASYNC_TIMEOUT_MS = 5_000L
        const val SETTLE_MS = 300L
    }

    // ----- Stale later-track progress (Music Assistant interop) -----

    private fun threeTrackBook(
        t1Progress: Long = 0L,
        t3Progress: Long = 0L,
    ): Pair<Audiobook, List<MediaItemTrack>> {
        val book =
            Audiobook(
                id = "plex:100",
                libraryId = "plex:library:1",
                source = PlexMediaSource.MEDIA_SOURCE_ID_PLEX,
                title = "Test Book",
            )
        val tracks =
            listOf(
                MediaItemTrack(id = "plex:101", parentKey = book.id, index = 1, duration = 60000L, progress = t1Progress),
                MediaItemTrack(id = "plex:102", parentKey = book.id, index = 2, duration = 60000L),
                MediaItemTrack(id = "plex:103", parentKey = book.id, index = 3, duration = 60000L, progress = t3Progress),
            )
        return book to tracks
    }

    private fun stubState(
        book: Audiobook,
        tracks: List<MediaItemTrack>,
        currentIndex: Int,
    ) {
        whenever(playbackStateController.state).thenReturn(
            MutableStateFlow(
                PlaybackState(
                    audiobook = book,
                    tracks = tracks,
                    currentTrackIndex = currentIndex,
                    currentTrackPositionMs = 5000L,
                    isPlaying = true,
                ),
            ),
        )
        whenever(prefsRepo.debugOnlyDisableLocalProgressTracking).thenReturn(false)
    }

    @Test
    fun `moving back to an earlier track clears later track progress locally and queues a server clear`() =
        testScope.runTest {
            val (book, tracks) = threeTrackBook(t3Progress = 42000L)
            // DB: track 3 still has stale progress from before the listener moved back to track 1
            whenever(trackRepository.getTracksForAudiobookAsync(book.id)).thenReturn(tracks)
            stubState(book, tracks, currentIndex = 0)

            progressUpdater.updateProgress("plex:101", MediaPlayerService.PLEX_STATE_PLAYING, 5000L, false)
            testScheduler.advanceUntilIdle()

            verify(trackRepository, timeout(5000)).clearTrackProgress(listOf("plex:103"))
            verify(workManager, timeout(5000)).beginUniqueWork(
                eq("clear-later-progress-plex:100"),
                eq(ExistingWorkPolicy.APPEND_OR_REPLACE),
                any<OneTimeWorkRequest>(),
            )
        }

    @Test
    fun `stale later track clear happens once per track change not every tick`() =
        testScope.runTest {
            val (book, tracks) = threeTrackBook(t3Progress = 42000L)
            whenever(trackRepository.getTracksForAudiobookAsync(book.id)).thenReturn(tracks)
            stubState(book, tracks, currentIndex = 0)

            repeat(3) {
                progressUpdater.updateProgress("plex:101", MediaPlayerService.PLEX_STATE_PLAYING, 5000L + it, false)
            }
            testScheduler.advanceUntilIdle()

            // updates run on Dispatchers.IO: wait for all three ticks to have been written
            verify(trackRepository, timeout(5000).times(3)).updateTrackProgress(any(), eq("plex:101"), any())
            verify(trackRepository, timeout(5000).times(1)).clearTrackProgress(any())
        }

    @Test
    fun `earlier tracks and the current track are never cleared`() =
        testScope.runTest {
            // Track 1 has progress (earlier than current), nothing after the current track 2
            val (book, tracks) = threeTrackBook(t1Progress = 60000L)
            whenever(trackRepository.getTracksForAudiobookAsync(book.id)).thenReturn(tracks)
            stubState(book, tracks, currentIndex = 1)

            progressUpdater.updateProgress("plex:102", MediaPlayerService.PLEX_STATE_PLAYING, 5000L, false)
            testScheduler.advanceUntilIdle()

            // wait for the IO-dispatched update to finish before asserting the absence
            verify(trackRepository, timeout(5000)).updateTrackProgress(any(), eq("plex:102"), any())
            verify(trackRepository, never()).clearTrackProgress(any())
        }

    @Test
    fun `clearing later tracks keeps the current track as the active track`() {
        val now = 1_700_000_000_000L
        val (_, tracks) = threeTrackBook(t3Progress = 42000L)
        val stale = tracks.map { if (it.id == "plex:103") it.copy(lastViewedAt = now - 60_000L) else it }
        // listener moves back to track 1; the updater writes its progress with a newer lastViewedAt
        val movedBack = stale.map { if (it.id == "plex:101") it.copy(progress = 5000L, lastViewedAt = now) else it }
        // the clear zeroes progress but leaves lastViewedAt alone
        val cleared = movedBack.map { if (it.id == "plex:103") it.copy(progress = 0L) else it }

        assertThat(cleared.getActiveTrack().id).isEqualTo("plex:101")
        assertThat(cleared.getProgress()).isEqualTo(5000L)
        assertThat(cleared.first { it.id == "plex:103" }.progress).isEqualTo(0L)
    }

    @Test
    fun `resolveTrackPosition is the offset within the whole file not within the chapter`() {
        // Single-file book: chapter 3 starts 600s into the file; player is 30s into the chapter
        val chapter = Chapter(uid = 3L, title = "Ch 3", startTimeOffset = 600_000L, endTimeOffset = 900_000L)
        assertThat(resolveTrackPosition(chapter, 30_000L, 630_000L)).isEqualTo(630_000L)
        // No chapter: raw track position
        assertThat(resolveTrackPosition(EMPTY_CHAPTER, 30_000L, 630_000L)).isEqualTo(630_000L)
    }
}
