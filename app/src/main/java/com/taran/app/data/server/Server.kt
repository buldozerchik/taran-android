package com.taran.app.data.server

import com.taran.app.data.config.ClientConfig
import com.taran.app.data.config.SshConfig
import java.util.UUID

/**
 * Именованный сервер: SSH-доступ + клиентские параметры + серверные опции.
 * Список сериализуется в DataStore (SERVERS_JSON) через [ServerJson].
 */
data class Server(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val ssh: SshConfig = SshConfig(),
    val client: ClientConfig = ClientConfig(),
    val proxyListen: String = "0.0.0.0:53530",
    val proxyConnect: String = "127.0.0.1:40537",
    val opts: ServerOpts = ServerOpts()
)

data class ServersSnapshot(
    val list: List<Server> = emptyList(),
    val activeId: String? = null,
    /** false = initial-значение stateIn до первой эмиссии DataStore. */
    val loaded: Boolean = false,
    val cascades: List<Cascade> = emptyList()
) {
    val active: Server? get() = list.firstOrNull { it.id == activeId }
}
