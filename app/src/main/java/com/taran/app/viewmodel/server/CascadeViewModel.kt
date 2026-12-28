package com.taran.app.viewmodel.server

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.taran.app.R
import com.taran.app.data.AppPreferences
import com.taran.app.data.config.SshConfig
import com.taran.app.data.server.Cascade
import com.taran.app.data.server.ServersSnapshot
import com.taran.app.domain.proxy.ProxyServiceLauncher
import com.taran.app.domain.server.CascadeAction
import com.taran.app.domain.server.ServerControl
import com.taran.app.domain.ssh.SSHManager
import com.taran.app.domain.ssh.SshResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

private const val DEFAULT_CASCADE_PORT = 32320

data class CascadeForm(
    val id: String = UUID.randomUUID().toString().replace("-", ""),
    val name: String = "",
    val port: String = DEFAULT_CASCADE_PORT.toString(),
    val target: String,
    val ssh: SetupSshDraft = SetupSshDraft(),
    val existing: Cascade? = null,
    val portEdited: Boolean = false
) {
    /** A UDP port is reserved only on its own VPS. Keep explicit choices and installed routes intact. */
    fun withSsh(draft: SetupSshDraft, routes: List<Cascade>): CascadeForm {
        val ip = draft.ip.trim()
        if (existing != null || portEdited || ip == ssh.ip.trim()) return copy(ssh = draft)
        val used = routes.filter { it.ip == ip }.mapTo(mutableSetOf()) { it.port }
        val free = (DEFAULT_CASCADE_PORT..65535).firstOrNull { it !in used }
            ?: (1024 until DEFAULT_CASCADE_PORT).firstOrNull { it !in used }
        return copy(ssh = draft, port = free?.toString().orEmpty())
    }

    fun validate(routes: List<Cascade>): Int? {
        val cfg = ssh.toSshConfig()
        return when {
            !Cascade.validTarget(target) -> R.string.cascade_invalid_target
            !Cascade.publicIPv4(cfg.ip) || cfg.ip == target.substringBefore(':') -> R.string.cascade_invalid_ip
            port.toIntOrNull()?.let { it in 1024..65535 } != true -> R.string.cascade_invalid_port
            routes.any { it.id != id && it.ip == cfg.ip && it.port == port.toInt() } -> R.string.cascade_conflict
            name.isBlank() || name.trim().length > 64 -> R.string.cascade_invalid_name
            !ssh.valid || cfg.username.isBlank() || listOf(cfg.sudoPassword, cfg.password).any {
                it.contains('\n') || it.contains('\r')
            } -> R.string.cascade_invalid_ssh
            else -> null
        }
    }
}

data class CascadeUi(
    val form: CascadeForm? = null,
    val busy: Boolean = false,
    val error: Int? = null,
    val message: Int? = null,
    val pendingFingerprint: String? = null,
    val fingerprint: String? = null,
    val completed: Boolean = false
)

class CascadeViewModel(
    context: Context,
    private val prefs: AppPreferences,
    private val ssh: SSHManager,
    private val launcher: ProxyServiceLauncher
) : ViewModel() {
    private val control = ServerControl(context, ssh)
    val snapshot = prefs.serversSnapshot.stateIn(viewModelScope, SharingStarted.Eagerly, ServersSnapshot())
    val privacy = prefs.privacyModeFlow.stateIn(viewModelScope, SharingStarted.Eagerly, true)
    private val state = MutableStateFlow(CascadeUi())
    val ui = state.asStateFlow()
    // Credentials survive a rotation, but never go into SavedStateHandle, logs or DataStore.
    private var prepared: SshConfig? = null

    fun edit(form: CascadeForm?) {
        if (state.value.busy) return
        prepared = null
        state.value = CascadeUi(form = form)
    }

    fun manage(route: Cascade) = edit(CascadeForm(
        id = route.id, name = route.name, port = route.port.toString(), target = route.target,
        ssh = SetupSshDraft(ip = route.ip, port = route.sshPort.toString(), username = route.username),
        existing = route
    ))

    private fun job(block: suspend () -> Unit) {
        if (state.value.busy) return
        state.update { it.copy(busy = true, error = null, message = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                state.update { it.copy(error = R.string.cascade_failed) }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    fun select(serverId: String, id: String) = job { activate(serverId, id) }

    private suspend fun activate(serverId: String, id: String) {
        if (prefs.selectCascade(serverId, id)) launcher.restartIfRunning()
        state.value = CascadeUi(completed = true)
    }

    fun probe() = job {
        val f = state.value.form ?: return@job
        val routes = snapshot.value.cascades
        f.validate(routes)?.let { error ->
            state.update { it.copy(error = error) }
            return@job
        }
        val cfg = f.ssh.toSshConfig()
        val known = f.existing ?: routes.firstOrNull { it.ip == cfg.ip && it.sshPort == cfg.port }
        val main = snapshot.value.list.firstOrNull { it.ssh.sameHost(cfg) }?.ssh
        val expected = known?.fingerprint ?: main?.hostFingerprint?.takeIf { it.isNotBlank() }
            ?: state.value.pendingFingerprint
        if (expected == null) {
            val key = ssh.inspectHostKey(cfg.ip, cfg.port, cfg.username)
            state.update {
                if (key == null) it.copy(error = R.string.cascade_ssh_error)
                else it.copy(pendingFingerprint = key)
            }
            return@job
        }
        state.update { it.copy(pendingFingerprint = null) }
        val pinned = cfg.copy(hostFingerprint = expected)
        when (val result = control.probeSsh(pinned)) {
            is SshResult.Failure -> state.update {
                it.copy(error = if (result.hostKeyChanged) R.string.error_ssh_host_key_changed
                    else R.string.cascade_ssh_error)
            }
            is SshResult.Output -> {
                val fingerprint = checkNotNull(ssh.lastSeenFingerprint)
                val mode = ServerControl.classifyRootMode(result.text)
                if (mode == SshConfig.SUDO_PASS && cfg.authType == SshConfig.AUTH_SSH_KEY &&
                    cfg.sudoPassword.isBlank()) {
                    state.update { it.copy(error = R.string.cascade_sudo) }
                    return@job
                }
                prepared = pinned.copy(hostFingerprint = fingerprint, rootMode = mode)
                state.update { it.copy(fingerprint = fingerprint) }
            }
        }
    }

    fun submit(action: CascadeAction, serverId: String?) = job {
        val f = state.value.form ?: return@job
        val cfg = prepared ?: return@job
        val route = f.existing ?: Cascade(
            f.id, f.name.trim(), cfg.ip, f.port.toInt(), f.target,
            cfg.port, cfg.username, cfg.hostFingerprint
        )
        // Persist ownership before submitting. A dropped SSH connection or process death
        // must leave enough information to check, repair or remove the same remote rule.
        if (action == CascadeAction.APPLY && f.existing == null) {
            prefs.saveCascade(route)
            state.update { it.copy(form = f.copy(existing = route)) }
        }
        if (action == CascadeAction.REMOVE) prefs.retireCascade(route.id, forget = false)
        val reply = control.cascade(cfg, route, action)
        if (!action.confirmed(reply, route)) {
            // These errors are returned before the remote rule is created. Let the
            // user correct a busy port without leaving a phantom entry behind.
            if (f.existing == null && reply.code in setOf("port_busy", "conflict", "target",
                    "bad_arg", "unsupported", "packages", "needs_root", "sudo_auth_failed")) {
                prefs.retireCascade(route.id, forget = true)
                prepared = null
                state.update { it.copy(form = f, fingerprint = null) }
            }
            state.update { it.copy(error = errorText(reply.code)) }
            return@job
        }
        if (action == CascadeAction.REMOVE) {
            prefs.retireCascade(route.id, forget = true)
        } else {
            prefs.saveCascade(route.copy(installed = true))
        }
        prepared = null
        if (serverId != null && action == CascadeAction.APPLY) {
            activate(serverId, route.id)
        } else {
            val message = when (action) {
                CascadeAction.APPLY -> R.string.cascade_installed
                CascadeAction.CHECK -> R.string.cascade_verified
                CascadeAction.REMOVE -> R.string.cascade_removed
            }
            state.value = CascadeUi(message = message)
        }
    }

    fun forget(route: Cascade) = job {
        prefs.retireCascade(route.id, forget = true)
        prepared = null
        state.value = CascadeUi(message = R.string.cascade_forgotten)
    }

    private fun errorText(code: String?) = when (code) {
        "host_key_changed" -> R.string.error_ssh_host_key_changed
        "needs_root", "sudo_auth_failed", "sudo_requiretty" -> R.string.cascade_sudo
        "transport" -> R.string.cascade_transport
        "target", "bad_arg" -> R.string.cascade_invalid_target
        "unsupported" -> R.string.cascade_unsupported
        "packages" -> R.string.cascade_packages
        "port_busy", "conflict" -> R.string.cascade_conflict
        "inactive" -> R.string.cascade_inactive
        "firewall", "service" -> R.string.cascade_firewall
        "cleanup" -> R.string.cascade_cleanup
        else -> R.string.cascade_failed
    }
}
