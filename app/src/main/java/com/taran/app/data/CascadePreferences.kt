package com.taran.app.data

import androidx.datastore.preferences.core.MutablePreferences
import com.taran.app.data.AppPreferences.Companion.ACTIVE_SERVER_ID
import com.taran.app.data.AppPreferences.Companion.CASCADES_JSON
import com.taran.app.data.AppPreferences.Companion.SERVERS_JSON
import com.taran.app.data.server.Cascade
import com.taran.app.data.server.CascadeStore
import com.taran.app.data.server.ServerJson

// Called only in DataStore.edit. Validate ownership and references in the same transaction.
internal fun MutablePreferences.saveRoute(route: Cascade) {
    val routes = checkNotNull(CascadeStore.decode(this[CASCADES_JSON]))
    val previous = routes.find { it.id == route.id }
    require(previous == null || previous.copy(installed = route.installed) == route)
    val updated = if (previous == null) routes + route
        else routes.map { if (it.id == route.id) route else it }
    require(CascadeStore.valid(updated))
    this[CASCADES_JSON] = CascadeStore.encode(updated)
}

/** Block new selections while SSH cleanup is in progress. Keep the record for retries. */
internal fun MutablePreferences.retireRoute(id: String, forget: Boolean) {
    val servers = checkNotNull(ServerJson.decodeListOrNull(this[SERVERS_JSON]))
    require(servers.none { it.client.cascadeId == id })
    val routes = checkNotNull(CascadeStore.decode(this[CASCADES_JSON]))
    this[CASCADES_JSON] = CascadeStore.encode(
        if (forget) routes.filterNot { it.id == id }
        else routes.map { if (it.id == id) it.copy(installed = false) else it }
    )
}

/** True if the currently active client needs to reconnect. */
internal fun MutablePreferences.selectRoute(serverId: String, id: String): Boolean {
    val servers = checkNotNull(ServerJson.decodeListOrNull(this[SERVERS_JSON]))
    val server = servers.first { it.id == serverId }
    if (server.client.cascadeId == id) return false
    val routes = CascadeStore.decode(this[CASCADES_JSON]).orEmpty()
    require(id.isEmpty() || routes.any { it.id == id && it.matches(server.client.serverAddress) })
    this[SERVERS_JSON] = ServerJson.encodeList(servers.map {
        if (it.id == serverId) it.copy(client = it.client.copy(cascadeId = id)) else it
    })
    return this[ACTIVE_SERVER_ID] == serverId
}
