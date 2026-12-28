package com.taran.app.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.taran.app.data.backup.BackupCrypto
import com.taran.app.data.backup.BackupData
import com.taran.app.data.backup.SettingsBackup
import com.taran.app.data.config.ClientConfig
import com.taran.app.data.config.Provider
import com.taran.app.data.config.SshConfig
import com.taran.app.data.config.toCoreJson
import com.taran.app.data.control.ControlResponseParser
import com.taran.app.data.server.Cascade
import com.taran.app.data.server.CascadeStore
import com.taran.app.data.server.Server
import com.taran.app.data.server.ServerJson
import com.taran.app.data.share.ShareInfo
import com.taran.app.data.share.ShareLinkBuilder
import com.taran.app.data.share.taranLink
import com.taran.app.domain.server.CascadeAction
import com.taran.app.viewmodel.server.CascadeForm
import com.taran.app.viewmodel.server.SetupSshDraft
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class CascadeTest {
    private val route = Cascade(
        id = "a".repeat(32), name = "East", ip = "11.22.33.44", port = 32320,
        target = "1.2.3.4:53530", sshPort = 2222, username = "sshuser", fingerprint = "SHA256:test",
        installed = true
    )
    private val client = ClientConfig(
        serverAddress = route.target, clientId = "b".repeat(32), callLink = "link",
        cascadeId = route.id, cascade = route
    )
    private val server = Server(name = "Origin", client = client,
        ssh = SshConfig(ip = "1.2.3.4", password = "ssh-secret"))
    private val backup = BackupData(
        servers = listOf(server), activeId = server.id, cascades = listOf(route),
        ownClientId = "f".repeat(32), dynamicTheme = true, nerdMode = false, privacyMode = true,
        seasonalDecor = true, restartServerOnSwitch = false, autoConnect = false, hotspotProxy = false,
        suppressUpdatePrompt = false, suppressTgPrompt = false
    )

    @Test fun peerIsIndependentOfProviderAndMainAddress() {
        for (provider in listOf(Provider.DIRECT, Provider.RELAY)) {
            val c = client.copy(provider = provider)
            val config = JSONObject(c.toCoreJson(server.opts))
            assertEquals(provider, config.getString("provider"))
            assertEquals(route.endpoint, config.getString("peer"))
            assertEquals(c.clientId, config.getString("clientId"))
            assertEquals(route.target, c.serverAddress)
            assertEquals(route.target, c.copy(cascadeId = "").effectivePeer)
            assertEquals(route.endpoint, c.selectWorkspace(true).effectivePeer)
        }
    }

    @Test fun staleOrMissingRoutesDoNotFallBack() {
        for (c in listOf(
            client.copy(cascade = null), client.copy(cascadeId = "other"),
            client.copy(serverAddress = "1.2.3.4:53531"),
            client.copy(cascade = route.copy(installed = false))
        )) {
            assertEquals("", c.effectivePeer)
            assertEquals("", JSONObject(c.toCoreJson(server.opts)).getString("peer"))
        }
    }

    @Test fun shareContainsOnlyTheUsableEndpoint() {
        val uri = ShareLinkBuilder.build(server, ShareInfo(), "guest", null)
        val decoded = taranLink.parse(uri).getOrThrow()
        assertEquals(route.endpoint, decoded.peer)
        val body = String(Base64.getUrlDecoder().decode(uri.removePrefix("taran://")))
        for (secret in listOf(route.target, route.id, route.username, route.fingerprint, "ssh-secret")) {
            assertFalse(body.contains(secret))
        }
    }

    @Test fun selectionAndSplitRulesComeFromSameSnapshot() {
        val prefs = mutablePreferencesOf(
            AppPreferences.ACTIVE_SERVER_ID to server.id,
            AppPreferences.SERVERS_JSON to ServerJson.encodeList(listOf(server)),
            AppPreferences.CASCADES_JSON to CascadeStore.encode(listOf(route))
        )
        prefs.updateSplitShared(true)
        assertEquals(route.endpoint, prefs.activeSplitClient().effectivePeer)
        assertTrue(prefs.activeSplitClient().splitTunnelShared)
        prefs[AppPreferences.CASCADES_JSON] = "[]"
        assertEquals("", prefs.activeSplitClient().effectivePeer)
        prefs[AppPreferences.CASCADES_JSON] = "{"
        assertEquals("", prefs.activeSplitClient().effectivePeer)
    }

    @Test fun restoreAndLegacyProfiles() {
        val saved = SettingsBackup.encode(backup)
        val restored = SettingsBackup.decode(saved)
        assertEquals(route, restored.cascades.single())
        assertEquals(route.endpoint, restored.servers.single().client.effectivePeer)
        val old = JSONObject(saved).apply {
            remove("cascades")
            getJSONArray("servers").getJSONObject(0).getJSONObject("client").remove("cascadeId")
        }
        assertEquals(route.target, SettingsBackup.decode(old.toString()).servers.single().client.effectivePeer)
    }

    @Test(expected = BackupCrypto.FormatException::class)
    fun missingRegistryRejectsBackupWithActiveRoute() {
        SettingsBackup.decode(JSONObject(SettingsBackup.encode(backup)).apply { remove("cascades") }.toString())
    }

    @Test fun defaultPortIsSuggestedIndependentlyForEachVps() {
        val form = CascadeForm(target = "5.6.7.8:53530")
        assertEquals("32320", form.port)
        val host = SetupSshDraft(ip = route.ip)
        val second = form.withSsh(host, listOf(route))
        assertEquals("32321", second.port)
        assertEquals("32320", second.withSsh(host.copy(ip = "11.22.33.45"), listOf(route)).port)
        val reserved = route.copy(id = "c".repeat(32), port = 32321, installed = false)
        assertEquals("32322", form.withSsh(host, listOf(route, reserved)).port)
    }

    @Test fun manualAndPreviouslyInstalledPortsArePreserved() {
        val old = route.copy(port = 62000)
        val host = SetupSshDraft(ip = old.ip)
        val custom = CascadeForm(target = old.target, port = "41000", portEdited = true)
        assertEquals("41000", custom.withSsh(host, listOf(route)).port)
        val restored = CascadeStore.decode(CascadeStore.encode(listOf(old)))!!.single()
        val form = CascadeForm(target = old.target, port = restored.port.toString(), existing = restored)
        assertEquals("62000", form.withSsh(host, listOf(old)).port)
        assertEquals("62000", CascadeAction.CHECK.arguments(restored)[2])
        assertEquals("32320", CascadeForm(target = old.target).withSsh(host, listOf(old)).port)
    }

    @Test fun noPrivateTargetsNoInjectionNoDuplicatePort() {
        assertTrue(route.valid())
        for (bad in listOf("127.0.0.1", "0.0.0.0", "10.0.0.1", "169.254.169.254", "100.64.1.2",
            "172.31.0.1", "192.168.1.1", "bad", "2.3.4.999", "8.8.08.8", "8.8.8.8\n", "224.0.0.1")) {
            assertFalse(bad, Cascade.publicIPv4(bad))
        }
        assertFalse(route.copy(ip = "1.2.3.4").valid())
        assertFalse(route.copy(port = 22).valid())
        assertFalse(route.copy(target = "8.8.8.8:123;reboot").valid())
        assertFalse(route.copy(id = "../bad").valid())
        assertNull(CascadeStore.decode(CascadeStore.encode(listOf(route, route.copy(id = "f".repeat(32))))))
        val form = CascadeForm(name = "A", target = route.target,
            ssh = SetupSshDraft(ip = route.ip, password = "pass"))
        assertNull(form.validate(emptyList()))
        assertNotNull(form.validate(listOf(route)))
        assertNull(form.copy(port = "32321").validate(listOf(route)))
    }

    @Test fun changingActiveProfileRebootsOnlyItsClientAndBlocksAccidentalRemoval() {
        val second = server.copy(id = "second", client = client.copy(cascadeId = ""))
        val prefs = mutablePreferencesOf(
            AppPreferences.ACTIVE_SERVER_ID to server.id,
            AppPreferences.SERVERS_JSON to ServerJson.encodeList(listOf(server, second))
        )
        prefs.saveRoute(route)
        assertFalse(prefs.selectRoute(second.id, route.id))
        assertTrue(prefs.selectRoute(server.id, ""))
        assertEquals(route.target, prefs.activeSplitClient().effectivePeer)
        assertFalse(prefs.selectRoute(server.id, ""))
        assertTrue(runCatching { prefs.retireRoute(route.id, true) }.isFailure)
        assertFalse(prefs.selectRoute(second.id, ""))
        prefs.retireRoute(route.id, false)
        assertTrue(runCatching { prefs.selectRoute(server.id, route.id) }.isFailure)
        prefs.saveRoute(route)
        assertTrue(prefs.selectRoute(server.id, route.id))
        assertEquals(route.endpoint, prefs.activeSplitClient().effectivePeer)
        assertEquals(server.ssh, ServerJson.decodeList(prefs[AppPreferences.SERVERS_JSON]).first().ssh)
    }

    @Test fun routeOwnershipCannotBeReassigned() {
        val prefs = mutablePreferencesOf()
        prefs.saveRoute(route)
        assertTrue(runCatching { prefs.saveRoute(route.copy(target = "5.6.7.8:1234")) }.isFailure)
        val another = route.copy(id = "e".repeat(32), port = 32321, target = "5.6.7.8:1234")
        assertTrue(runCatching { prefs.saveRoute(another.copy(fingerprint = "SHA256:other")) }.isFailure)
        prefs.saveRoute(another)
        prefs.retireRoute(route.id, true)
        assertEquals(listOf(another), CascadeStore.decode(prefs[AppPreferences.CASCADES_JSON]))
    }

    @Test fun rpcIsBoundToActionAndOwner() {
        val action = CascadeAction.APPLY
        assertEquals(listOf("apply", route.id, "32320", "1.2.3.4", "53530"), action.arguments(route))
        val reply = ControlResponseParser.parse(
            """{"proto":3,"result":"ok","data":{"id":"${route.id}","action":"apply"}}"""
        )
        assertTrue(action.confirmed(reply, route))
        assertFalse(CascadeAction.REMOVE.confirmed(reply, route))
        assertFalse(action.confirmed(reply, route.copy(id = "b".repeat(32))))
        assertFalse(action.confirmed(ControlResponseParser.parse(""), route))
    }
}
