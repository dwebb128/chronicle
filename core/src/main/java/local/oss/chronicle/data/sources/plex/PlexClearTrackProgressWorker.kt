package local.oss.chronicle.data.sources.plex

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import local.oss.chronicle.application.Injector
import timber.log.Timber

/**
 * Clears the server-side progress (viewOffset) of tracks that come AFTER the one the listener is
 * now on, so other Plex players that resume from the last non-zero offset (Music Assistant) land
 * on the same track as Chronicle. Enqueued with a network constraint, so a clear requested
 * offline runs once connectivity returns.
 *
 * @see PlexProgressReporter.clearTrackProgress
 */
class PlexClearTrackProgressWorker(
    context: Context,
    workerParameters: WorkerParameters,
) : CoroutineWorker(context, workerParameters) {
    override suspend fun doWork(): Result {
        val libraryId = inputData.getString(LIBRARY_ID_ARG)
        val trackIds = inputData.getStringArray(TRACK_IDS_ARG)?.toList()
        if (libraryId.isNullOrEmpty() || trackIds.isNullOrEmpty()) {
            return Result.failure()
        }
        return try {
            val connection = Injector.get().serverConnectionResolver().resolve(libraryId)
            if (Injector.get().progressReporter().clearTrackProgress(connection, trackIds)) {
                Result.success()
            } else {
                Result.retry()
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to clear later-track progress")
            Result.retry()
        }
    }

    companion object {
        const val LIBRARY_ID_ARG = "Library ID"
        const val TRACK_IDS_ARG = "Track IDs"

        fun makeWorkerData(
            trackIds: List<String>,
            libraryId: String,
        ): Data =
            workDataOf(
                LIBRARY_ID_ARG to libraryId,
                TRACK_IDS_ARG to trackIds.toTypedArray(),
            )
    }
}
