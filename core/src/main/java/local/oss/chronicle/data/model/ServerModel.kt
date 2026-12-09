package local.oss.chronicle.data.model

import local.oss.chronicle.data.sources.plex.model.Connection
import local.oss.chronicle.data.sources.plex.model.PlexServer
import local.oss.chronicle.util.tokenState

data class ServerModel(
    val name: String,
    val connections: List<Connection>,
    val serverId: String,
    // Access token for the server, needed for accessing shared servers
    val accessToken: String = "",
    val owned: Boolean = true,
) {
    // Never include [accessToken]: instances end up in log messages.
    override fun toString() =
        "ServerModel(name=$name, connections=$connections, serverId=$serverId, " +
            "accessToken=${tokenState(accessToken)}, owned=$owned)"
}

fun PlexServer.asServer(): ServerModel {
    return ServerModel(
        name = this.name,
        connections = this.connections,
        serverId = this.clientIdentifier,
        accessToken = this.accessToken ?: "",
        owned = this.owned,
    )
}
