package com.taran.app.data.config

import com.taran.app.data.server.Server
import com.taran.app.data.server.ServerJson
import com.taran.app.data.server.ServerOpts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class CustomProviderTest {
    @Test fun customLinkDoesNotReplaceVkOrWorkspaceLinks() {
        val vk = "https://vk.ru/call/join/vk"
        val workspace = "https://calls.myteam.mail.ru/join/ws"
        val custom = "https://meet.example/join/a?token=x,y#room"
        val config = ClientConfig(callLink = vk).selectWorkspace(true).withCallLink(workspace)
            .copy(provider = Provider.CUSTOM).withCallLink(custom)
        assertEquals(custom, config.connectionLink)
        assertFalse(config.requiresVkAccount)
        assertFalse(config.usesWorkspace)
        val restored = ServerJson.decodeList(ServerJson.encodeList(listOf(Server(name = "custom", client = config)))).single().client
        assertEquals(custom, restored.connectionLink)
        assertEquals(workspace, restored.copy(provider = Provider.RELAY).connectionLink)
        assertEquals(vk, restored.copy(provider = Provider.RELAY).selectWorkspace(false).connectionLink)
    }

    @Test fun coreGetsCustomSourceWithoutBrowserCredentials() {
        val url = "https://meet.example/room?token=a,b"
        val raw = ClientConfig(provider = Provider.CUSTOM, customCallLink = url).toCoreJson(ServerOpts())
        val parsed = Json.parseToJsonElement(raw).jsonObject
        assertEquals("custom", parsed["provider"]!!.jsonPrimitive.content)
        assertTrue(parsed["vk"]!!.jsonObject["links"].toString().contains(url))
        assertFalse(raw.contains("credential"))
        assertFalse(raw.contains("iceServers"))
        assertFalse(raw.contains("cookies"))
    }
}
