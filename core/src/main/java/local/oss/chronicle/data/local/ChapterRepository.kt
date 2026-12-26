package local.oss.chronicle.data.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import local.oss.chronicle.data.model.Chapter
import local.oss.chronicle.data.model.MediaItemTrack
import local.oss.chronicle.data.model.asChapter
import local.oss.chronicle.data.model.filterTransitionMarkers
import local.oss.chronicle.data.sources.plex.PlexPrefsRepo
import local.oss.chronicle.data.sources.plex.ScopedPlexServiceFactory
import local.oss.chronicle.data.sources.plex.ServerConnectionResolver
import local.oss.chronicle.data.sources.plex.model.toChapter
import local.oss.chronicle.data.sources.plex.withConnection
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A repository abstracting all [Chapter]s
 *
 * TODO: this is a work in progress- usage is not recommended. Eventually we will silently move
 *       all chapters from being an attribute of [Audiobook] into this repo
 *
 * */
interface IChapterRepository {
    /**
     * Loads m4b chapter data and any other audiobook details which are not loaded in by default
     * by [BookRepository] or [TrackRepository] and saves results to the DB
     */
    suspend fun loadChapterData(
        bookId: String,
        isAudiobookCached: Boolean,
        tracks: List<MediaItemTrack>,
    )
}

@Singleton
class ChapterRepository
    @Inject
    constructor(
        private val chapterDao: ChapterDao,
        private val prefsRepo: PrefsRepo,
        private val plexPrefsRepo: PlexPrefsRepo,
        private val scopedPlexServiceFactory: ScopedPlexServiceFactory,
        private val serverConnectionResolver: ServerConnectionResolver,
    ) : IChapterRepository {
        override suspend fun loadChapterData(
            bookId: String,
            isAudiobookCached: Boolean,
            tracks: List<MediaItemTrack>,
        ) = withContext(Dispatchers.IO) {
            Timber.i("Loading chapter data for book $bookId (${tracks.size} tracks)")
            // Chapters already stored for this book, by track. A track whose fetch fails keeps
            // these: the rows are replaced below, and writing nothing for a failed track used to
            // wipe the book's chapters, so it showed as one long chapter per file after a single
            // timeout.
            val storedByTrack: Map<String, List<Chapter>> by lazy {
                try {
                    chapterDao.getChapters().filter { it.bookId == bookId }.groupBy { it.trackId }
                } catch (e: Exception) {
                    Timber.e(e, "Failed to read stored chapters for book $bookId")
                    emptyMap()
                }
            }
            var failedTracks = 0
            val chapters: List<Chapter> =
                tracks
                    .flatMap { track ->
                        val fetched =
                            try {
                                fetchTrackChapters(bookId, isAudiobookCached, track)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Timber.e("Failed to load chapters for track ${track.id}: $e")
                                null
                            }
                        fetched ?: run {
                            failedTracks++
                            storedByTrack[track.id].orEmpty().map { it.copy(uid = 0L) }
                        }
                    }.sorted()
            if (failedTracks > 0) {
                Timber.w(
                    "Chapter fetch failed for $failedTracks of ${tracks.size} tracks of book $bookId; " +
                        "kept their stored chapters",
                )
            }
            // Delete existing chapters for this book to prevent duplicates
            // (uid auto-generation means OnConflictStrategy.REPLACE won't detect duplicates)
            chapterDao.deleteByBookId(bookId)
            chapterDao.insertAll(chapters)
        }

        /**
         * Fetches [track]'s chapters from Plex. Returns `null` when they couldn't be fetched (no
         * library, no server connection), so the caller keeps what's stored. A track Plex
         * answers for without chapters becomes a single chapter spanning the track.
         */
        private suspend fun fetchTrackChapters(
            bookId: String,
            isAudiobookCached: Boolean,
            track: MediaItemTrack,
        ): List<Chapter>? {
            // Extract numeric ID for Plex API call
            val numericTrackId = track.id.removePrefix("plex:").toIntOrNull() ?: return null

            // Get libraryId from the track
            val libraryId = track.libraryId
            if (libraryId.isEmpty()) {
                Timber.w("Track ${track.id} has no libraryId, skipping chapter load")
                return null
            }

            // Re-probes and retries once if the resolved server address is unreachable.
            val networkChapters =
                serverConnectionResolver.withConnection(libraryId) { connection ->
                    // Validate connection has required fields
                    if (connection.serverUrl == null || connection.authToken == null) {
                        Timber.e("No valid server connection for library $libraryId (track ${track.id})")
                        return null
                    }
                    scopedPlexServiceFactory
                        .getOrCreateService(connection)
                        .retrieveChapterInfo(numericTrackId)
                        .plexMediaContainer.metadata
                        .firstOrNull()
                        ?.plexChapters
                }
            if (networkChapters.isNullOrEmpty()) {
                Timber.i("Plex has no chapters for track ${track.id}; using one chapter for the whole track")
            } else {
                Timber.d("Network chapters for track ${track.id}: ${networkChapters.size}")
            }
            // If no chapters for this track, make a chapter from the current track
            return networkChapters
                ?.map { plexChapter ->
                    plexChapter.toChapter(
                        trackId = track.id,
                        trackDiscNumber = track.discNumber,
                        downloaded = isAudiobookCached,
                        bookId = bookId,
                    )
                }?.filterTransitionMarkers()
                .takeIf { !it.isNullOrEmpty() }
                ?: listOf(track.asChapter(0L, bookId))
        }
    }
