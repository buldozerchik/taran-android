package com.taran.app.data.server

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A single UDP mapping. No password, sudo password or private key is persisted. */
@Serializable
data class Cascade(
    val id: String,
    val name: String,
    val ip: String,
    val port: Int,
    val target: String,
    val sshPort: Int,
    val username: String,
    val fingerprint: String,
    val installed: Boolean = false
) {
    val endpoint: String get() = "$ip:$port"

    fun valid(): Boolean =
        id.matches(Regex("[a-f0-9]{32}")) && name.isNotBlank() && name.length <= 64 &&
            publicIPv4(ip) && port in 1024..65535 && validTarget(target) &&
            ip != target.substringBefore(':') && sshPort in 1..65535 &&
            username.isNotBlank() && fingerprint.isNotBlank()

    fun matches(address: String) = installed && target == address && valid()

    companion object {
        fun validTarget(address: String): Boolean {
            val port = address.substringAfter(':', "")
            return publicIPv4(address.substringBefore(':')) &&
                port.matches(Regex("[1-9][0-9]{0,4}")) && port.toInt() <= 65535
        }

        /** An Internet-facing forwarder must never target loopback, LAN or metadata addresses. */
        fun publicIPv4(value: String): Boolean {
            val parts = value.split('.')
            if (parts.size != 4) return false
            val (a, b, c) = parts.map {
                if (!it.matches(Regex("0|[1-9][0-9]{0,2}")) || it.toInt() > 255) return false
                it.toInt()
            }
            return a in 1..223 && a != 10 && a != 127 &&
                !(a == 100 && b in 64..127) && !(a == 169 && b == 254) &&
                !(a == 172 && b in 16..31) && !(a == 192 && (b == 168 ||
                    (b == 0 && c in setOf(0, 2)) || (b == 88 && c == 99))) &&
                !(a == 198 && (b in 18..19 || (b == 51 && c == 100))) &&
                !(a == 203 && b == 0 && c == 113)
        }
    }
}

internal object CascadeStore {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(routes: List<Cascade>): String = json.encodeToString(routes)

    fun valid(routes: List<Cascade>) =
        routes.all { it.valid() } &&
            routes.distinctBy { it.id }.size == routes.size &&
            routes.distinctBy { it.endpoint }.size == routes.size &&
            routes.groupBy { it.ip to it.sshPort }.values.all { group ->
                group.distinctBy { it.fingerprint }.size == 1
            }

    fun decode(raw: String?): List<Cascade>? {
        if (raw == null) return emptyList()
        return runCatching {
            json.decodeFromString<List<Cascade>>(raw).takeIf(::valid)
        }.getOrNull()
    }
}
