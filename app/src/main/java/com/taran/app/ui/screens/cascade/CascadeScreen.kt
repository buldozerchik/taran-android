@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.taran.app.ui.screens.cascade

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.taran.app.R
import com.taran.app.data.config.ClientConfig
import com.taran.app.data.server.Cascade
import com.taran.app.data.server.Server
import com.taran.app.data.server.ServersSnapshot
import com.taran.app.domain.server.CascadeAction
import com.taran.app.ui.components.*
import com.taran.app.ui.screens.setup.SetupSshStep
import com.taran.app.ui.theme.Spacing
import com.taran.app.ui.util.redact
import com.taran.app.viewmodel.server.CascadeForm
import com.taran.app.viewmodel.server.CascadeViewModel
import com.taran.app.viewmodel.server.SetupSshDraft
import org.koin.androidx.compose.koinViewModel

@Composable
internal fun CascadeEntry(client: ClientConfig?, onClick: () -> Unit) {
    SettingsEntryRow(
        iconRes = R.drawable.cascade_24px,
        title = stringResource(R.string.cascade),
        subtitle = when {
            client == null || client.cascadeId.isEmpty() -> stringResource(R.string.cascade_off)
            client.effectivePeer.isBlank() -> stringResource(R.string.cascade_invalid)
            else -> client.cascade?.name
        },
        enabled = client != null,
        onClick = onClick
    )
}

@Composable
internal fun CascadeScreen(
    serverId: String?,
    onBack: () -> Unit,
    vm: CascadeViewModel = koinViewModel()
) {
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val privacy by vm.privacy.collectAsStateWithLifecycle()
    val server = snap.list.find { it.id == serverId }
    val form = ui.form
    val back: () -> Unit = {
        when {
            ui.busy -> Unit
            ui.fingerprint != null -> vm.edit(form)
            form != null -> vm.edit(null)
            else -> onBack()
        }
    }
    BackHandler(enabled = form != null || ui.busy, onBack = back)
    if (form != null && !ui.busy) {
        ui.pendingFingerprint?.let { fingerprint ->
            AlertDialog(
                onDismissRequest = { vm.edit(form) },
                title = { Text(stringResource(R.string.cascade_fingerprint)) },
                text = {
                    val host = (form.ssh.ip.trim() + ":" + form.ssh.port).redact(privacy)
                    Text(host + "\n\n" + fingerprint + "\n\n" + stringResource(R.string.cascade_verify_key))
                },
                confirmButton = {
                    TextButton(onClick = vm::probe) { Text(stringResource(R.string.cascade_trust_key)) }
                },
                dismissButton = {
                    TextButton(onClick = { vm.edit(form) }) { Text(stringResource(R.string.cancel)) }
                }
            )
        }
    }
    LaunchedEffect(ui.completed, snap.loaded, server) {
        if (ui.completed || (serverId != null && snap.loaded && server == null)) onBack()
    }
    val title = when {
        form?.existing != null -> form.name
        form != null -> stringResource(R.string.cascade_add)
        serverId != null -> stringResource(R.string.cascade)
        else -> stringResource(R.string.cascade_servers)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                navigationIcon = { SettingsBackButton(back) }
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { padding ->
        key(form?.id, ui.fingerprint, ui.busy) {
            val scroll = rememberScrollState()
            LaunchedEffect(ui.error) {
                if (ui.error != null) scroll.scrollTo(0)
            }
            Column(
                Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(scroll),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(
                    Modifier.widthIn(max = SettingsContentMaxWidth).fillMaxWidth().padding(Spacing.lg),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md)
                ) {
                    when {
                        ui.busy || !snap.loaded -> {
                            BusyProgressIndicator()
                            Hint(R.string.cascade_working)
                        }
                        form == null -> {
                            ui.message?.let { Hint(it) }
                            ui.error?.let { InlineErrorCard(stringResource(it)) }
                            RouteList(snap, server, privacy, vm)
                        }
                        else -> {
                            ui.error?.let { InlineErrorCard(stringResource(it)) }
                            RouteForm(form, snap, serverId, privacy, ui.fingerprint, vm)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Hint(res: Int) {
    Text(stringResource(res), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun RouteList(snap: ServersSnapshot, server: Server?, privacy: Boolean, vm: CascadeViewModel) {
    val address = server?.client?.serverAddress
    val selectable = snap.list.filter { Cascade.validTarget(it.client.serverAddress) }
    val defaultTarget = server ?: selectable.find { it.id == snap.activeId } ?: selectable.firstOrNull()
    if (server != null) {
        SectionLabel(server.name)
        Hint(R.string.cascade_choose)
        if (server.client.cascadeId.isNotEmpty() && server.client.effectivePeer.isBlank()) {
            InlineErrorCard(stringResource(R.string.cascade_stale))
        }
        SettingsCard {
            RouteRow(
                stringResource(R.string.cascade_none), address.orEmpty().redact(privacy),
                selected = server.client.cascadeId.isEmpty(),
                onClick = { vm.select(server.id, "") }
            )
        }
    } else {
        Hint(R.string.cascade_manage_hint)
    }
    val routes = snap.cascades.filter { address == null || it.target == address }
    if (routes.isNotEmpty()) {
        SettingsGroup {
            routes.forEachIndexed { index, route ->
                SettingsGroupItem(index, routes.size) {
                    val users = snap.list.count { it.client.cascadeId == route.id }
                    val details = when {
                        !route.installed -> stringResource(R.string.cascade_pending)
                        server != null -> route.endpoint.redact(privacy)
                        else -> route.path(privacy) + "\n" + stringResource(R.string.cascade_used, users)
                    }
                    val choose = server != null && route.installed
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            RouteRow(route.name, details,
                                selected = if (choose) server.client.cascadeId == route.id else null,
                                onClick = {
                                    if (server != null && choose) vm.select(server.id, route.id)
                                    else vm.manage(route)
                                })
                        }
                        if (choose) {
                            IconButton(onClick = { vm.manage(route) }) {
                                Icon(painterResource(R.drawable.settings_outlined_24px),
                                    stringResource(R.string.cascade_manage, route.name))
                            }
                        }
                    }
                }
            }
        }
    } else if (server != null && Cascade.validTarget(server.client.serverAddress)) {
        Hint(R.string.cascade_empty)
    }
    if (snap.list.isEmpty()) {
        Hint(R.string.cascade_no_servers)
        return
    }
    if (defaultTarget == null || !Cascade.validTarget(defaultTarget.client.serverAddress)) {
        InlineErrorCard(stringResource(R.string.cascade_invalid_target))
        return
    }
    fun add(host: Cascade? = null) {
        val form = CascadeForm(
            name = host?.name.orEmpty(),
            target = defaultTarget.client.serverAddress
        )
        vm.edit(if (host == null) form else form.withSsh(
            SetupSshDraft(ip = host.ip, port = host.sshPort.toString(), username = host.username),
            snap.cascades
        ))
    }
    val otherHosts = snap.cascades.filter { c ->
        c.installed && routes.none { it.ip == c.ip }
    }.distinctBy { it.ip }
    if (server != null && otherHosts.isNotEmpty()) {
        SectionLabel(stringResource(R.string.cascade_other_hosts))
        SettingsGroup {
            otherHosts.forEachIndexed { index, host ->
                SettingsGroupItem(index, otherHosts.size) {
                    RouteRow(host.name, stringResource(R.string.cascade_new_port), null) { add(host) }
                }
            }
        }
    }
    Button(
        onClick = { add() },
        modifier = Modifier.fillMaxWidth()
    ) {
        Icon(painterResource(R.drawable.add_24px), null)
        Spacer(Modifier.width(Spacing.sm))
        Text(stringResource(R.string.cascade_add))
    }
}

@Composable
private fun RouteRow(name: String, subtitle: String, selected: Boolean?, onClick: () -> Unit) {
    SettingsEntryRow(
        iconRes = when (selected) {
            null -> R.drawable.cascade_24px
            true -> R.drawable.radio_button_checked_24px
            false -> R.drawable.radio_button_unchecked_24px
        },
        title = name, subtitle = subtitle,
        trailingRes = if (selected == null) R.drawable.chevron_right_24px else null,
        onClick = onClick
    )
}

private fun Cascade.path(privacy: Boolean) = endpoint.redact(privacy) + "  →  " + target.redact(privacy)

@Composable
private fun RouteForm(
    f: CascadeForm, snap: ServersSnapshot, serverId: String?, privacy: Boolean,
    fingerprint: String?, vm: CascadeViewModel
) {
    val existing = f.existing
    val inUse = snap.list.any { it.client.cascadeId == f.id }
    var removal by remember { mutableStateOf<Boolean?>(null) }
    if (fingerprint == null) {
        if (existing == null) {
            val targets = snap.list.filter { Cascade.validTarget(it.client.serverAddress) }
                .distinctBy { it.client.serverAddress }
            val targetLabel = stringResource(R.string.cascade_target)
            if (serverId == null && targets.size > 1) {
                OptionDropdown(
                    label = targetLabel,
                    options = targets.map {
                        ChoiceOption(it.client.serverAddress, it.name + " · " + it.client.serverAddress.redact(privacy))
                    },
                    selected = f.target,
                    onSelect = { vm.edit(f.copy(target = it)) }
                )
            } else {
                val main = snap.list.find { it.id == serverId } ?: targets.firstOrNull()
                SettingsCard {
                    SettingsFieldSlot {
                        SettingsControlLabel(targetLabel, listOfNotNull(main?.name, f.target.redact(privacy)).joinToString(" · "))
                    }
                }
            }
            OutlinedTextField(
                value = f.name, onValueChange = { vm.edit(f.copy(name = it.take(64))) },
                label = { Text(stringResource(R.string.cascade_name)) },
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = f.port,
                onValueChange = { vm.edit(f.copy(port = it.filter(Char::isDigit).take(5), portEdited = true)) },
                label = { Text(stringResource(R.string.cascade_port)) },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            SectionLabel(existing.path(privacy))
        }
        Hint(R.string.cascade_ssh_hint)
        SetupSshStep(
            draft = f.ssh, checking = false, error = null, showErrors = false,
            fixedHost = existing != null, hideHost = existing != null && privacy,
            onDraftChange = { vm.edit(f.withSsh(it, snap.cascades)) }
        )
        Button(onClick = vm::probe, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.cascade_probe))
        }
    } else {
        SettingsCard {
            SettingsFieldSlot {
                SettingsControlLabel(f.name, (f.ssh.ip.trim() + ":" + f.port).redact(privacy) +
                    "  →  " + f.target.redact(privacy))
                SettingsRowDivider()
                SettingsControlLabel(stringResource(R.string.cascade_fingerprint), fingerprint)
            }
        }
        Hint(R.string.cascade_confirm)
        if (existing != null) {
            OutlinedButton(
                onClick = { vm.submit(CascadeAction.CHECK, serverId) },
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.cascade_check)) }
        }
        Button(
            onClick = { vm.submit(CascadeAction.APPLY, serverId) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(if (serverId == null) R.string.cascade_apply else R.string.cascade_apply_select))
        }
    }
    if (existing != null) {
        if (inUse) {
            Hint(R.string.cascade_detach_first)
        } else {
            TextButton(onClick = { removal = fingerprint != null }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (fingerprint != null) R.string.cascade_delete else R.string.cascade_forget),
                    color = MaterialTheme.colorScheme.error)
            }
        }
        removal?.let { remote ->
            val label = stringResource(if (remote) R.string.cascade_delete else R.string.cascade_forget)
            AlertDialog(
                onDismissRequest = { removal = null },
                title = { Text(label) },
                text = { Text(stringResource(if (remote) R.string.cascade_delete_hint else R.string.cascade_forget_hint)) },
                confirmButton = {
                    TextButton(onClick = {
                        removal = null
                        if (remote) vm.submit(CascadeAction.REMOVE, serverId) else vm.forget(existing)
                    }) { Text(label, color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = { removal = null }) { Text(stringResource(R.string.cancel)) }
                }
            )
        }
    }
}
