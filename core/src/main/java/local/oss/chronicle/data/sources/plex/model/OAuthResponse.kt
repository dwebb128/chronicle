package local.oss.chronicle.data.sources.plex.model

import com.squareup.moshi.JsonClass
import local.oss.chronicle.util.tokenState

@JsonClass(generateAdapter = true)
data class OAuthResponse(
    val id: Long,
    val clientIdentifier: String,
    val code: String,
    val authToken: String? = null,
) {
    // Never include [authToken]: instances end up in log messages.
    override fun toString() = "OAuthResponse(id=$id, code=$code, authToken=${tokenState(authToken)})"
}
