package local.oss.chronicle.data.sources.plex

import kotlinx.coroutines.CancellationException
import local.oss.chronicle.data.model.ServerConnection
import timber.log.Timber
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Runs [block] against [libraryId]'s server connection and, if the server can't be reached,
 * re-probes the library's connections once and retries on the address that answers.
 *
 * [ServerConnectionResolver.resolve] can hand out an address that no longer works: a connection
 * cached before the phone changed networks, or a LAN address stored when the library was added
 * at home. Requests to it time out after 30 s, and before this every caller simply failed:
 * the book details sync never stored tracks or chapters for a user who is never on the server's
 * LAN, while playback (which re-probes on errors) worked.
 *
 * Only unreachable-server failures (connect timeout, refused, no route, unknown host) retry.
 * The retry is skipped when the re-probe returns the same address, since it would fail again.
 *
 * Inline so callers can return from their own function inside [block].
 */
suspend inline fun <T> ServerConnectionResolver.withConnection(
    libraryId: String,
    block: (ServerConnection) -> T,
): T {
    val first = resolve(libraryId)
    try {
        return block(first)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (!isServerUnreachable(e)) throw e
        val fresh = reResolve(libraryId)
        if (fresh.serverUrl == first.serverUrl) {
            Timber.w(
                "Library $libraryId: ${connectionHostOf(first)} unreachable and re-probing found no other address; " +
                    "the library may need re-syncing to refresh its connection list",
            )
            throw e
        }
        Timber.i("Library $libraryId: ${connectionHostOf(first)} unreachable; retrying on ${connectionHostOf(fresh)}")
        return block(fresh)
    }
}

/** True when [error]'s cause chain shows the server couldn't be reached at all. */
@PublishedApi
internal fun isServerUnreachable(error: Throwable): Boolean {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < 16) {
        when (current) {
            is SocketTimeoutException,
            is ConnectException,
            is NoRouteToHostException,
            is UnknownHostException,
            -> return true
        }
        current = current.cause
        depth++
    }
    return false
}

@PublishedApi
internal fun connectionHostOf(connection: ServerConnection): String =
    connection.serverUrl
        ?.let { runCatching { java.net.URI(it).let { uri -> "${uri.host}:${uri.port}" } }.getOrNull() }
        ?: "no server"
