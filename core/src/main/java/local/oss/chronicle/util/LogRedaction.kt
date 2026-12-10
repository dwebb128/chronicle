package local.oss.chronicle.util

import okhttp3.logging.HttpLoggingInterceptor
import timber.log.Timber

/**
 * Helpers that keep Plex auth tokens out of logcat.
 *
 * Rule: nothing that reaches a log sink may contain a token, a token prefix or a token hash.
 * Log presence ("token=SET") instead, and run any URL / HTTP text through [redactPlexTokens].
 */
const val REDACTED = "<redacted>"

private const val PLEX_TOKEN_NAME = "X-Plex-Token"

/** `X-Plex-Token=<v>` (query param, plain or percent-encoded) and `X-Plex-Token: <v>` (header / JSON). */
private val PLEX_TOKEN_REGEX =
    Regex(
        "($PLEX_TOKEN_NAME[\"']?\\s*(?:=|:|%3D|%3A)\\s*[\"']?)(?!null(?:[&\\s\"'#,;)}]|$))[^&\\s\"'#,;)}]+",
        RegexOption.IGNORE_CASE,
    )

/** Token-bearing JSON / XML fields such as `"authToken":"<v>"` or `accessToken="<v>"`. */
private val TOKEN_FIELD_REGEX =
    Regex(
        "((?:auth|access|authentication|user|server|account)[_-]?token[\"']?\\s*[:=]\\s*[\"']?)(?!null(?:[&\\s\"'#,;)}]|$))[^&\\s\"'#,;)}]+",
        RegexOption.IGNORE_CASE,
    )

/** Replaces Plex token values found in [text] with [REDACTED]. Safe to call on any string. */
fun redactPlexTokens(text: String): String =
    text
        .replace(PLEX_TOKEN_REGEX) { it.groupValues[1] + REDACTED }
        .replace(TOKEN_FIELD_REGEX) { it.groupValues[1] + REDACTED }

/** Convenience for logging `Any` values (Uri, HttpUrl, exceptions...) that may embed a token. */
fun Any?.redacted(): String = redactPlexTokens(toString())

/** Describes whether a token is present without revealing anything about it. */
fun tokenState(token: String?): String = if (token.isNullOrEmpty()) "UNSET" else "SET"

/**
 * Builds the app's [HttpLoggingInterceptor]. Tokens are scrubbed in two layers: sensitive headers
 * are redacted by OkHttp itself, and every emitted line (URLs with an `X-Plex-Token` query
 * parameter, bodies) is additionally passed through [redactPlexTokens]. (OkHttp 4.12 has no
 * `redactQueryParams`, so the query parameter relies on the line scrubbing.)
 */
fun createRedactingLoggingInterceptor(
    level: HttpLoggingInterceptor.Level,
    sink: (String) -> Unit = { Timber.d(it) },
): HttpLoggingInterceptor =
    HttpLoggingInterceptor { message -> sink(redactPlexTokens(message)) }.apply {
        redactHeader(PLEX_TOKEN_NAME)
        redactHeader("Authorization")
        redactHeader("Cookie")
        redactHeader("Set-Cookie")
        setLevel(level)
    }

/** Debug log tree that scrubs tokens from every message and stack trace it prints. */
class RedactingDebugTree : Timber.DebugTree() {
    override fun log(
        priority: Int,
        tag: String?,
        message: String,
        t: Throwable?,
    ) {
        super.log(priority, tag, redactPlexTokens(message), t)
    }
}
