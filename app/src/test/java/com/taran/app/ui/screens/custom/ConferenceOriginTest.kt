package com.taran.app.ui.screens.custom

import org.junit.Assert.*
import org.junit.Test

class ConferenceOriginTest {
    @Test fun allowsHttpsAndNormalizesOrigin() {
        assertEquals("https://meet.example", conferenceOrigin("https://MEET.example:443/room?token=x"))
        assertEquals("https://meet.example:8443", conferenceOrigin("https://meet.example:8443/room"))
    }
    @Test fun rejectsUnsafeNavigationAndEmbeddedCredentials() {
        for (url in listOf("http://meet.example", "javascript:alert(1)", "file:///etc/passwd", "https://u:p@meet.example", "intent://room", "https://meet.example:99999", "https://meet.example:0")) {
            assertNull(url, conferenceOrigin(url))
        }
    }
}
