package com.yskar.wallet.netz

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Antwortet der Spiegel beim Konto nicht, springt der Knoten ein
 * ([Spiegel.konto]).
 *
 * Anlass, 17.12.2026: Fuer eine Adresse mit 88.660 Eingaengen brauchte der
 * Spiegel 30 s, die App gab nach 20 s auf - die Wallet liess sich nicht
 * oeffnen. Werte hier sind erfunden; Feldnamen und -typen sind die der
 * echten Antwort von GET /api/v2/account auf dem Knoten.
 */
class KontoAusweichTest {

    private val spiegelUrl = "https://spiegel.test"
    private val knotenUrl = "https://knoten.test"

    /** Antworten je Rechner; fehlt einer, ist er nicht erreichbar. */
    private class Netz(
        val spiegel: (() -> Spiegel.Antwort)?,
        val knoten: (() -> Spiegel.Antwort)?,
    ) : Spiegel.Transport {
        val gerufen = ArrayList<String>()
        override fun anfrage(methode: String, url: String, rumpf: String?): Spiegel.Antwort {
            gerufen.add("$methode $url")
            val quelle = when {
                url.startsWith("https://spiegel.test") -> spiegel
                url.startsWith("https://knoten.test") || url.startsWith("https://eigen.test") -> knoten
                else -> null
            }
            return quelle?.invoke() ?: throw NetzFehler(NetzFehler.Ursache.OFFLINE)
        }
    }

    private fun spiegelMit(netz: Netz) = Spiegel(netz, spiegelUrl, knotenFest = knotenUrl)

    private fun ok(o: JSONObject) = Spiegel.Antwort(200, o.toString())

    private fun knotenKonto(
        mitStelle: Boolean = true,
        guthaben: String = "250000000",
        nonce: String = "3",
        verlauf: Boolean = true,
    ): JSONObject {
        val eintraege = org.json.JSONArray()
        if (verlauf) {
            // Absichtlich in der Reihenfolge des Knotens: im Block aufsteigend.
            for ((h, i, art) in listOf(Triple(900, 1, "in"), Triple(900, 4, "out"), Triple(870, 0, "reward"))) {
                val e = JSONObject()
                    .put("txid", "%064x".format(h * 10 + i))
                    .put("height", h)
                    .put("timestamp", (1_797_000_000L + h).toString())
                    .put("kind", art)
                    .put("counterparty", if (art == "reward") JSONObject.NULL else "ysr1gegenseite")
                    .put("amount", "100000000")
                    .put("fee", if (art == "reward") "0" else "1740")
                    .put("memo", "")
                if (mitStelle) e.put("idx", i)
                eintraege.put(e)
            }
        }
        return JSONObject()
            .put("address", "ysr1testkonto")
            .put("balance", guthaben)
            .put("nonce", nonce)
            .put("nextNonce", "4")
            .put("blocksFound", 1)
            .put("poolRewards", 0)
            .put("pending", org.json.JSONArray().put(
                JSONObject().put("txid", "ab".repeat(32)).put("kind", "out")
                    .put("from", "ysr1testkonto").put("to", "ysr1gegenseite")
                    .put("amount", "5000").put("fee", "1740").put("nonce", "3").put("memo", ""),
            ))
            .put("history", eintraege)
            .put("historyDepth", 5000)
    }

    @Test
    fun spiegelZuLangsamDannKnoten() {
        val netz = Netz(spiegel = null, knoten = { ok(knotenKonto()) })
        val k = spiegelMit(netz).konto("ysr1testkonto")

        assertEquals(250_000_000L, k.guthaben)
        assertEquals(3L, k.nonce)
        assertEquals(4L, k.naechsteNonce)
        // Wartendes vom Knoten ist verlaesslich - danach richtet sich Sendestatus.
        assertEquals("fullnode", k.wartendQuelle)
        assertEquals(1, k.wartend.size)
        assertTrue(k.verlaufBekannt)
        // Wie beim Spiegel: juengste zuerst, im Block die hoehere Stelle zuerst.
        assertEquals(listOf(900L to 4, 900L to 1, 870L to 0), k.verlauf.map { it.height to it.idx })
        // Unterster Block noch einmal ganz, der Knoten kann mitten darin aufgehoert haben.
        assertEquals("870:999999", k.verlaufWeiter)
        assertEquals(
            listOf("GET $spiegelUrl/api/v2/account/ysr1testkonto", "GET $knotenUrl/api/v2/account/ysr1testkonto"),
            netz.gerufen,
        )
    }

    @Test
    fun spiegelMitServerfehlerDannKnoten() {
        val netz = Netz(spiegel = { Spiegel.Antwort(504, "Gateway Timeout") }, knoten = { ok(knotenKonto()) })
        assertEquals(250_000_000L, spiegelMit(netz).konto("ysr1testkonto").guthaben)
    }

    @Test
    fun knotenOhneStelleLiefertGuthabenAberKeinenVerlauf() {
        val netz = Netz(spiegel = null, knoten = { ok(knotenKonto(mitStelle = false)) })
        val k = spiegelMit(netz).konto("ysr1testkonto")

        assertEquals(250_000_000L, k.guthaben)
        assertEquals("fullnode", k.wartendQuelle)
        assertFalse(k.verlaufBekannt)
        assertTrue(k.verlauf.isEmpty())
        assertEquals(null, k.verlaufWeiter)
    }

    @Test
    fun leeresKontoVomKnotenIstZuEnde() {
        val netz = Netz(spiegel = null, knoten = { ok(knotenKonto(guthaben = "0", nonce = "0", verlauf = false)) })
        val k = spiegelMit(netz).konto("ysr1testkonto")
        assertTrue(k.verlaufBekannt)
        assertEquals(null, k.verlaufWeiter)
    }

    @Test
    fun guthabenOhneEintraegeImFensterBeginntSpaeterOben() {
        // Der Knoten sieht nur die letzten 5.000 Bloecke. Kein Eintrag dort
        // heisst nicht, dass es keinen gibt.
        val netz = Netz(spiegel = null, knoten = { ok(knotenKonto(verlauf = false)) })
        assertEquals(Spiegel.VON_OBEN, spiegelMit(netz).konto("ysr1testkonto").verlaufWeiter)
    }

    @Test
    fun ungueltigeAdresseFragtDenKnotenNicht() {
        val netz = Netz(spiegel = { Spiegel.Antwort(400, """{"error":"bad_address"}""") }, knoten = { ok(knotenKonto()) })
        try {
            spiegelMit(netz).konto("kaputt")
            fail("400 muss als Fehler ankommen")
        } catch (e: NetzFehler) {
            assertEquals(400, e.status)
        }
        assertEquals(1, netz.gerufen.size)
    }

    @Test
    fun beideStummDannFehlerDesSpiegels() {
        val netz = Netz(spiegel = null, knoten = null)
        try {
            spiegelMit(netz).konto("ysr1testkonto")
            fail("ohne Antwort kein Konto")
        } catch (e: NetzFehler) {
            assertTrue(e.offline)
        }
    }

    @Test
    fun knotenMitFehlerDannFehlerDesSpiegels() {
        val netz = Netz(spiegel = { Spiegel.Antwort(503, "") }, knoten = { Spiegel.Antwort(500, "kaputt") })
        try {
            spiegelMit(netz).konto("ysr1testkonto")
            fail("ohne Antwort kein Konto")
        } catch (e: NetzFehler) {
            assertEquals(503, e.status)
        }
    }

    @Test
    fun eigenerKnotenSpringtEin() {
        val netz = Netz(spiegel = null, knoten = { ok(knotenKonto()) })
        val s = Spiegel(netz, spiegelUrl, eigenerKnoten = { "https://eigen.test" })
        assertEquals(250_000_000L, s.konto("ysr1testkonto").guthaben)
        assertEquals("GET https://eigen.test/api/v2/account/ysr1testkonto", netz.gerufen.last())
    }

    @Test
    fun spiegelAntwortetDannKeinKnoten() {
        val spiegelKonto = JSONObject()
            .put("address", "ysr1testkonto").put("balance", 7).put("nonce", 0).put("nextNonce", "0")
            .put("pending", org.json.JSONArray()).put("pendingSource", "fullnode")
            .put("history", org.json.JSONArray()).put("historyWeiter", JSONObject.NULL)
        val netz = Netz(spiegel = { ok(spiegelKonto) }, knoten = { ok(knotenKonto()) })
        assertEquals(7L, spiegelMit(netz).konto("ysr1testkonto").guthaben)
        assertEquals(1, netz.gerufen.size)
    }

    /**
     * Derselbe Eintrag, einmal vom Spiegel, einmal vom Knoten, muss fuer den
     * Waechter derselbe sein - sonst meldet er Bekanntes als neu.
     */
    @Test
    fun waechterErkenntEintragVomKnotenWieder() {
        val s = spiegelMit(Netz(null, null))
        val vomSpiegel = s.eintragAus(
            JSONObject().put("txid", "%064x".format(9001)).put("height", 900).put("idx", 1)
                .put("timestamp", "1797000900").put("kind", "in").put("counterparty", "ysr1gegenseite")
                .put("amount", "100000000").put("fee", "1740").put("memo", JSONObject.NULL),
        )
        val vomKnoten = s.kontoVomKnotenAus(knotenKonto()).verlauf.single { it.height == 900L && it.idx == 1 }
        assertEquals(Waechter.schluessel(vomSpiegel), Waechter.schluessel(vomKnoten))
    }
}
