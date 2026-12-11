package com.photobooth.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransatShareApiTest {
    /** Same vector as the backend's TestSignatureVectorSharedWithTheBooth: both signers must keep agreeing. */
    @Test
    fun signatureMatchesTheBackend() {
        val credential = BoothCredential.parse("booth-1.$SECRET")!!
        val canonical = TransatShareApi.canonical(
            "post", "/photobooth/booth/sessions/s1/finalize", "1800000000", "nonce-aaaaaaaaaaaaaaaa", """{"photo_count":3}""".toByteArray(),
        )
        assertEquals("ZSBBT88kJFyWXylOzKAQ63XxQga5e_UfZk8s_dPkuVY", TransatShareApi.signature(credential.secret, canonical))
    }

    @Test
    fun credentialNeedsAnIdAndALongSecret() {
        assertNull(BoothCredential.parse("no-dot"))
        assertNull(BoothCredential.parse("booth-1.short"))
        assertNull(BoothCredential.parse("bad*id.$SECRET"))
        assertEquals("booth-1", BoothCredential.parse("  booth-1.$SECRET ")?.keyId)
        assertEquals(32, BoothCredential.parse("booth-1. $SECRET")?.secret?.size)
    }

    /** Shaped like the server's answer to GET /photobooth/booth/events/code/:code. */
    @Test
    fun readsAnEventAndItsCollages() {
        val event = RemoteEvent.parse(
            org.json.JSONObject(
                """{"id":42,"code":"ABCDEF","name":"Gala","date":"2026-12-24","photo_aspect":"RATIO_3_2","countdown_seconds":3,
                   "max_prints_per_session":2,"allow_retakes":false,"digital_share":true,"attract_slideshow":false,
                   "mirror_live_preview":true,"designs":[{"code":"PWWXHQ","name":"Cadre","revision":7},{"code":"QQQQQQ"}]}""",
            ),
        )
        assertEquals(42L, event.id)
        assertEquals("ABCDEF", event.code)
        assertEquals(3, event.countdownSeconds)
        assertEquals(false, event.allowRetakes)
        assertEquals(listOf(RemoteDesign("PWWXHQ", "Cadre", 7), RemoteDesign("QQQQQQ", "", 1)), event.designs)
    }

    private companion object {
        const val SECRET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFG"
    }
}
