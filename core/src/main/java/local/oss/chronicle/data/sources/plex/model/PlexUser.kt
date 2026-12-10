package local.oss.chronicle.data.sources.plex.model

import android.os.Parcelable
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import kotlinx.parcelize.Parcelize
import local.oss.chronicle.util.tokenState

@JsonClass(generateAdapter = true)
@Parcelize
data class PlexUser(
    val id: Long = 0L,
    val uuid: String = "",
    val title: String = "",
    val username: String? = "",
    val thumb: String = "",
    // PIN REQUIRED IF TRUE
    val hasPassword: Boolean = true,
    val admin: Boolean = false,
    val guest: Boolean = false,
    val authToken: String? = "",
) : Parcelable {
    // Never include [authToken]: instances end up in log messages.
    override fun toString() =
        "PlexUser(id=$id, uuid=$uuid, title=$title, username=$username, hasPassword=$hasPassword, " +
            "admin=$admin, guest=$guest, authToken=${tokenState(authToken)})"
}

@JsonClass(generateAdapter = true)
data class UsersResponse(
    @Json(name = "users") val users: List<PlexUser>,
)
