package fr.hadrienrose.prisme

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    @Test fun verrouille() {
        val cid = "2b32c65c-0000-4000-8000-000000000000"
        val h = "chat.hadrien-rose.com"
        assertTrue(Rules.lockedAllows(true, "https", h, "/", cid))
        assertFalse(Rules.lockedAllows(true, "https", h, "/mails", cid))
        assertTrue(Rules.lockedAllows(false, "https", h, "/static/app.js", cid))
        assertTrue(Rules.lockedAllows(false, "https", h, "/api/conversations/$cid", cid))
        assertTrue(Rules.lockedAllows(false, "https", h, "/api/conversations/$cid/send", cid))
        assertFalse(Rules.lockedAllows(false, "https", h, "/api/conversations", cid))
        assertFalse(Rules.lockedAllows(false, "https", h, "/api/conversations/${cid}x", cid))
        assertFalse(Rules.lockedAllows(false, "https", h, "/api/conversations/11111111-0000-4000-8000-000000000000", cid))
        assertFalse(Rules.lockedAllows(false, "https", h, "/api/mails/message", cid))
        assertTrue(Rules.lockedAllows(false, "https", h, "/api/verrou/ouvrir", cid))
        assertFalse(Rules.lockedAllows(false, "https", h, "/api/verrou/appareils", cid))
        assertTrue(Rules.lockedAllows(false, "https", h, "/api/vive-voix/ouvrir", cid))
        assertTrue(Rules.lockedAllows(false, "https", h, "/api/vive-voix/abc/son/3", cid))
        assertFalse(Rules.lockedAllows(false, "https", h, "/api/vive-voix/../mails", cid))
        assertFalse(Rules.lockedAllows(true, "https", h, "/api/vive-voix/ouvrir", cid))
        assertFalse(Rules.lockedAllows(false, "https", h, "/api/conversations/$cid/../x", cid))
        assertFalse(Rules.lockedAllows(false, "https", "notes.hadrien-rose.com", "/", cid))
        assertFalse(Rules.lockedAllows(true, "https", h, "/", null))
        assertTrue(Rules.lockedAllows(true, "https", "hadrien-rose.cloudflareaccess.com", "/cdn-cgi/access/login", cid))
    }

    @Test fun navigation() {
        assertTrue(Rules.canNavigate("https", "chat.hadrien-rose.com", "/"))
        assertTrue(Rules.canNavigate("https", "chat.hadrien-rose.com", "/pieces/d-exemple"))
        assertTrue(Rules.canNavigate("https", "hadrien-rose.cloudflareaccess.com", "/cdn-cgi/access/login"))
        assertFalse(Rules.canNavigate("https", "notes.hadrien-rose.com", "/"))
        assertFalse(Rules.canNavigate("https", "chat.hadrien-rose.com.evil.com", "/"))
        assertFalse(Rules.canNavigate("http", "chat.hadrien-rose.com", "/"))
        assertFalse(Rules.canNavigate("https", "chat.hadrien-rose.com", "/a/../b"))
    }

    @Test fun chargement() {
        assertTrue(Rules.canLoad("chat.hadrien-rose.com", "https", "chat.hadrien-rose.com", "/api/status"))
        assertTrue(Rules.canLoad("chat.hadrien-rose.com", "https", "files.hadrien-rose.com", "/x.pdf"))
        assertFalse(Rules.canLoad("chat.hadrien-rose.com", "https", "evil-hadrien-rose.com", "/x"))
        assertFalse(Rules.canLoad("chat.hadrien-rose.com", "https", "cdn.example.com", "/x.js"))
        assertTrue(Rules.canLoad("x.cloudflareaccess.com", "https", "challenges.cloudflare.com", "/x.js"))
    }

    @Test fun fichiers() {
        assertEquals("Conclusions v2.docx", Rules.shareName("/a/Conclusions v2.docx", 0))
        assertEquals("piece-3", Rules.shareName("..", 2))
        assertEquals("application/pdf", Rules.shareMime("application/pdf"))
        assertEquals("application/octet-stream", Rules.shareMime("nimporte quoi"))
        assertEquals("note.docx", Rules.downloadName("../note.docx"))
        assertEquals("Écriture.docx", Rules.dispositionName("attachment; filename=\"x.docx\"; filename*=UTF-8''%C3%89criture.docx"))
        assertEquals("x.docx", Rules.dispositionName("attachment; filename=\"x.docx\""))
        assertNull(Rules.dispositionName(null))
    }

    @Test fun notifications() {
        assertEquals("https://s/?conv=1b2c3d4e-0000-4000-8000-123456789abc", Rules.convUrl("https://s", "1b2c3d4e-0000-4000-8000-123456789abc"))
        assertEquals("https://s/", Rules.convUrl("https://s", "<script>"))
        assertEquals("fcm:abcDEF0123456789_-:xyz", Rules.fcmEndpoint("abcDEF0123456789_-:xyz"))
        assertNull(Rules.fcmEndpoint("court"))
        assertNull(Rules.fcmEndpoint("a b c d e f g h i j k l m n"))
    }

    /** Le vecteur de la RFC 8291, annexe A : le corps chiffré par le serveur se relit au mot près. */
    @Test fun webPushRfc8291() {
        val ua = WebPush.privateFrom(WebPush.b64uDec("q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94"))
        val uaPub = WebPush.b64uDec("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4")
        val auth = WebPush.b64uDec("BTBZMqHH6r4Tts7J_aSIgg")
        val body = WebPush.b64uDec("DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN")
        assertEquals("When I grow up, I want to be a watermelon", String(WebPush.decrypt(body, ua, uaPub, auth)))
    }

    @Test fun webPushCles() {
        val kp = WebPush.newKeyPair()
        val pub = WebPush.publicBytes(kp.public as java.security.interfaces.ECPublicKey)
        assertEquals(65, pub.size)
        assertArrayEquals(pub, WebPush.publicBytes(WebPush.publicFrom(pub)))
    }

    @Test fun webPushRefuseUnCorpsAbime() {
        val ua = WebPush.privateFrom(WebPush.b64uDec("q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94"))
        val uaPub = WebPush.b64uDec("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4")
        val auth = WebPush.b64uDec("BTBZMqHH6r4Tts7J_aSIgg")
        val body = WebPush.b64uDec("DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN")
        body[body.size - 1] = (body[body.size - 1] + 1).toByte()
        var refused = false
        try { WebPush.decrypt(body, ua, uaPub, auth) } catch (_: Exception) { refused = true }
        assertTrue(refused)
    }

    @Test fun versions() {
        assertTrue(Rules.isNewer(102, 101))
        assertTrue(Rules.isReleaseApk("https://github.com/hadrien-rose/prisme-android/releases/download/v1.0.3/prisme-1.0.3.apk"))
        assertFalse(Rules.isReleaseApk("https://github.com/hadrien-rose/notes-android/releases/download/v1/a.apk"))
    }

    @org.junit.Test
    fun actions() {
        assertTrue(Rules.timerOk(600)); assertFalse(Rules.timerOk(0)); assertFalse(Rules.timerOk(Rules.TIMER_MAX_S + 1))
        assertEquals("Pâtes al dente", Rules.timerLabel("  Pâtes\nal dente "))
        assertTrue(Rules.actionUrlOk("https://www.google.com/maps/search/?api=1&query=Louvre"))
        assertFalse(Rules.actionUrlOk("http://exemple.fr"))
        assertFalse(Rules.actionUrlOk("intent://x#Intent;end"))
        assertFalse(Rules.actionUrlOk("https://user@evil.com/"))
        assertFalse(Rules.actionUrlOk("javascript:alert(1)"))
        assertEquals("https://www.google.com/maps/dir/?api=1&destination=10+rue+de+Rivoli%2C+Paris", Rules.mapsDirUrl("10 rue de Rivoli, Paris"))
        assertEquals(null, Rules.mapsDirUrl("  "))
    }
}
