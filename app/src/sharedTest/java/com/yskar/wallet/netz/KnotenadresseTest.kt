package com.yskar.wallet.netz

import com.yskar.wallet.kern.Anker
import com.yskar.wallet.kern.Hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Eigener Knoten": welche Adressen gelten, und wie sie geprueft werden. */
class KnotenadresseTest {

    private fun ok(e: String) = (Knotenadresse.pruefe(e) as? Knotenadresse.Ergebnis.Ok)?.adresse
    private fun grund(e: String) = (Knotenadresse.pruefe(e) as? Knotenadresse.Ergebnis.Falsch)?.grund

    @Test
    fun httpsUeberall() {
        assertEquals("https://pool.yskar.app", ok("https://pool.yskar.app/"))
        assertEquals("https://knoten.example.org:8443", ok("  HTTPS://Knoten.Example.org:8443  "))
        assertEquals("https://203.0.113.7", ok("https://203.0.113.7"))
    }

    @Test
    fun httpNurPrivateIpv4() {
        assertEquals("http://192.168.1.20:8645", ok("http://192.168.1.20:8645"))
        assertEquals("http://10.0.0.5:8645", ok("http://10.0.0.5:8645"))
        assertEquals("http://172.20.1.1", ok("http://172.20.1.1"))
        assertEquals("http://100.101.102.103:8645", ok("http://100.101.102.103:8645"))   // Tailscale
        for (e in listOf(
            "http://203.0.113.7:8645",      // oeffentlich
            "http://172.32.0.1",            // knapp ausserhalb 172.16/12
            "http://100.128.0.1",           // knapp ausserhalb 100.64/10
            "http://127.0.0.1:8645",        // das Handy selbst
            "http://pool.yskar.app",        // Name: DNS koennte luegen
            "http://knoten.local:8645",
            "http://192.168.1.20.nip.io",
        )) assertEquals(e, Knotenadresse.Grund.HTTP_NUR_PRIVAT, grund(e))
    }

    @Test
    fun unsinnWirdAbgelehnt() {
        for (e in listOf(
            "", "pool.yskar.app", "ftp://pool.yskar.app", "https://pool.yskar.app/api",
            "https://user@pool.yskar.app", "https://pool.yskar.app?x=1", "https://pool .yskar.app",
            "http://192.168.001.20", "http://192.168.1.256", "https://pool.yskar.app:0", "https://-x.org",
        )) assertEquals(e, Knotenadresse.Grund.FORMAT, grund(e))
    }

    @Test
    fun transportLaesstKlartextNurPrivatZu() {
        assertTrue(Knotenadresse.klartextErlaubt("http", "192.168.1.20"))
        assertTrue(Knotenadresse.klartextErlaubt("http", "100.64.0.1"))
        assertFalse(Knotenadresse.klartextErlaubt("http", "8.8.8.8"))
        assertFalse(Knotenadresse.klartextErlaubt("http", "pool.yskar.app"))
        assertFalse(Knotenadresse.klartextErlaubt("ftp", "192.168.1.20"))
        assertFalse(Knotenadresse.klartextErlaubt("http", null))
    }

    // ------------------------------------------------------------ Knotentest

    private val ankerKopf: String by lazy {
        val t = javaClass.getResourceAsStream("/spv/live-pool.json")!!.use { it.readBytes() }.toString(Charsets.UTF_8)
        @Suppress("UNCHECKED_CAST")
        val m = JsonBaum.lies(t) as Map<String, Any?>
        val ab = (m["headersAb"] as Number).toLong()
        (m["headers"] as List<*>)[(Anker.MAINNET.hoehe - ab).toInt()] as String
    }

    private class Fest(val status: Int, val text: String, val offline: Boolean = false) : Spiegel.Transport {
        val urls = ArrayList<String>()
        override fun anfrage(methode: String, url: String, rumpf: String?): Spiegel.Antwort {
            urls += url
            if (offline) throw NetzFehler(NetzFehler.Ursache.OFFLINE)
            return Spiegel.Antwort(status, text)
        }
    }

    private fun antwort(kopf: String) =
        """{"format":"yskar-headers-1","from":${Anker.MAINNET.hoehe},"tip":13790,"tipHash":"${"00".repeat(32)}","headers":["$kopf"]}"""

    @Test
    fun knotentestErkenntDenAnker() {
        val t = Fest(200, antwort(ankerKopf))
        assertEquals(Knotentest.Ergebnis.Ok("http://192.168.1.20:8645"), Knotentest.pruefen(t, "http://192.168.1.20:8645/"))
        assertEquals("http://192.168.1.20:8645/api/v2/headers?from=13700&count=1", t.urls.single())
    }

    @Test
    fun knotentestMeldetFehler() {
        fun f(t: Spiegel.Transport, e: String = "https://knoten.test") = (Knotentest.pruefen(t, e) as Knotentest.Ergebnis.Falsch).fehler
        assertEquals(Knotentest.Fehler.HTTP_NUR_PRIVAT, f(Fest(200, ""), "http://8.8.8.8"))
        assertEquals(Knotentest.Fehler.NICHT_ERREICHBAR, f(Fest(0, "", offline = true)))
        assertEquals(Knotentest.Fehler.KEIN_SPV, f(Fest(404, "{}")))
        assertEquals(Knotentest.Fehler.KEIN_SPV, f(Fest(200, "<html>")))
        // Anderer Header auf Hoehe 13700 (z. B. Testnetz): ein Byte im stateRoot anders.
        val fremd = ankerKopf.substring(0, 144) + (if (ankerKopf[144] == '0') "1" else "0") + ankerKopf.substring(145)
        assertEquals(Knotentest.Fehler.ANDERE_KETTE, f(Fest(200, antwort(fremd))))
        assertEquals(Knotentest.Fehler.ANDERE_KETTE, f(Fest(200, antwort("zz"))))
    }

    @Test
    fun spiegelNimmtDenEigenenKnotenZuerst() {
        val t = Fest(410, """{"fullnode":"https://pool.yskar.app"}""")
        var eigener: String? = "http://192.168.1.20:8645"
        val s = Spiegel(t, eigenerKnoten = { eigener })
        assertEquals("http://192.168.1.20:8645", s.knotenAdresse())
        assertTrue("Spiegel nicht gefragt", t.urls.isEmpty())
        // Unzulaessiges in den Vorlieben wird nicht benutzt.
        eigener = "http://8.8.8.8"
        assertEquals("https://pool.yskar.app", s.knotenAdresse())
        eigener = null
        assertEquals("https://pool.yskar.app", s.knotenAdresse())
        assertEquals(Hex.toHex(Anker.MAINNET.hash).length, 64)
    }
}
