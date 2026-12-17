package com.yskar.wallet.netz

import com.yskar.wallet.kern.Anker
import com.yskar.wallet.kern.Hashes
import com.yskar.wallet.kern.Hex
import com.yskar.wallet.kern.Kopfkette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/**
 * Header-Abgleich und Pruefung gegen ECHTE Antworten von pool.yskar.app
 * (spv/live-pool.json, aufgenommen am 17.12.2026). Kein Netz: Ein
 * nachgebauter Knoten beantwortet /headers und /beweis aus der Aufnahme.
 */
class PruefungTest {

    @Suppress("UNCHECKED_CAST")
    private val auf: Map<String, Any?> by lazy {
        JsonBaum.lies(javaClass.getResourceAsStream("/spv/live-pool.json")!!.use { it.readBytes() }.toString(Charsets.UTF_8)) as Map<String, Any?>
    }
    private val jetzt get() = (auf["jetzt"] as Number).toLong()
    private val adresse get() = auf["adresse"] as String
    private val spiegel get() = (auf["spiegelGuthaben"] as String).toLong()
    private val ab get() = (auf["headersAb"] as Number).toLong()
    private val echt: List<String> by lazy { (auf["headers"] as List<*>).map { it as String } }
    private val beweisText: String by lazy {
        org.json.JSONObject(org.json.JSONObject(javaClass.getResourceAsStream("/spv/live-pool.json")!!
            .use { it.readBytes() }.toString(Charsets.UTF_8)).getJSONObject("beweis").toString()).toString()
    }

    /** Nachgebauter Knoten. [koepfe] laesst sich je Test aendern. */
    private inner class Knoten(
        var koepfe: List<String> = echt,
        var beweis: String? = beweisText,
        var status: Int = 200,
        /** Verfaelscht die /headers-Antwort (Text) - fuer die Gegenpruefung SPV-2. */
        var verfaelschen: (String) -> String = { it },
    ) : Spiegel.Transport {
        val abrufe = ArrayList<String>()
        override fun anfrage(methode: String, url: String, rumpf: String?): Spiegel.Antwort {
            abrufe += url
            if (status != 200) return Spiegel.Antwort(status, """{"error":"not_found"}""")
            val pfad = url.substringAfter("https://knoten.test/api/v2")
            if (pfad.startsWith("/beweis/konto/")) return Spiegel.Antwort(200, beweis!!)
            if (pfad.startsWith("/headers?")) {
                val q = pfad.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
                val von = q.getValue("from").toLong()
                val n = q.getValue("count").toInt()
                if (von < ab) return Spiegel.Antwort(500, "{}")
                val tip = ab + koepfe.size - 1
                val stueck = koepfe.drop((von - ab).toInt()).take(n)
                val tipHash = Hex.toHex(Hashes.sha256d(Hex.fromHex(koepfe.last())))
                val liste = stueck.joinToString(",") { "\"$it\"" }
                return Spiegel.Antwort(200, verfaelschen("""{"format":"yskar-headers-1","from":$von,"tip":$tip,"tipHash":"$tipHash","headers":[$liste]}"""))
            }
            return Spiegel.Antwort(404, "{}")
        }
    }

    private class Speicher(var text: String? = null) : Kopfabgleich.Ablage {
        override fun lesen() = text
        override fun schreiben(text: String) { this.text = text }
    }

    private fun pruefung(k: Knoten, s: Speicher = Speicher(), uhr: Long = jetzt): Pair<Pruefung, Kopfabgleich> {
        val a = Kopfabgleich(k, { "https://knoten.test" }, s)
        return Pruefung(k, { "https://knoten.test" }, a, { uhr }) to a
    }

    @Test
    fun echteKetteUndBeweisGeprueft() {
        val k = Knoten()
        val s = Speicher()
        val (p, a) = pruefung(k, s)
        val b = p.pruefe(adresse, spiegel)
        assertTrue(b.toString(), b is Pruefung.Befund.Geprueft)
        b as Pruefung.Befund.Geprueft
        assertEquals((auf["tip"] as Number).toLong(), b.hoehe)
        assertEquals(BigInteger.valueOf(spiegel), b.guthaben)
        assertEquals(auf["tipHash"], Hex.toHex(a.letzterStand()!!.tipHash))

        // Neuer Start mit derselben Ablage: kein Anker-Abruf mehr, nur ab der Spitze.
        val k2 = Knoten()
        val (p2, _) = pruefung(k2, Speicher(s.text))
        assertTrue(p2.pruefe(adresse, spiegel) is Pruefung.Befund.Geprueft)
        val ersterAbruf = k2.abrufe.first()
        assertTrue(ersterAbruf, ersterAbruf.contains("from=${(auf["tip"] as Number).toLong() + 1}"))
    }

    @Test
    fun spiegelNenntAnderesGuthaben() {
        val b = pruefung(Knoten()).first.pruefe(adresse, spiegel + 1)
        assertTrue(b.toString(), b is Pruefung.Befund.Abweichung)
        assertEquals(BigInteger.valueOf(spiegel), (b as Pruefung.Befund.Abweichung).geprueft)
    }

    @Test
    fun alteSpitzeIstNichtAktuell() {
        val b = pruefung(Knoten(), uhr = jetzt + 3 * 3600).first.pruefe(adresse, spiegel)
        assertEquals(Pruefung.Grund.NICHT_AKTUELL, (b as Pruefung.Befund.NichtGeprueft).grund)
    }

    @Test
    fun knotenOhneSpv() {
        val b = pruefung(Knoten(status = 404)).first.pruefe(adresse, spiegel)
        assertEquals(Pruefung.Grund.KNOTEN_OHNE_SPV, (b as Pruefung.Befund.NichtGeprueft).grund)
    }

    @Test
    fun falscherAnkerWirdAbgelehnt() {
        val k = Knoten()
        val fremd = Anker(Anker.MAINNET.hoehe, Anker.MAINNET.hash.copyOf().also { it[31] = (it[31].toInt() xor 1).toByte() })
        val a = Kopfabgleich(k, { "https://knoten.test" }, Speicher(), fremd)
        val e = a.abgleichen(jetzt)
        assertTrue(e is Kopfabgleich.Ergebnis.Fehler)
        assertEquals("anker:anker_hash", (e as Kopfabgleich.Ergebnis.Fehler).grund)
    }

    @Test
    fun gefaelschterHeaderWirdNichtUebernommen() {
        val k = Knoten()
        val ankerEnde = (Anker.MAINNET.hoehe - ab).toInt()
        // Ein Header nach dem Anker: Zeitstempel geaendert -> PoW passt nicht mehr.
        k.koepfe = echt.mapIndexed { i, h ->
            if (i == ankerEnde + 20) h.substring(0, 208) + "ff" + h.substring(210) else h
        }
        val (p, a) = pruefung(k)
        val b = p.pruefe(adresse, spiegel)
        assertEquals(Pruefung.Grund.UNGUELTIG, (b as Pruefung.Befund.NichtGeprueft).grund)
        assertTrue(b.detail, b.detail.startsWith("kopf_ungueltig:"))
        // Bis davor ist alles geprueft und abgelegt - nicht weiter.
        assertEquals(Anker.MAINNET.hoehe + 19, a.letzterStand()!!.tip.height)
    }

    @Test
    fun gefaelschterBeweisWirdAbgelehnt() {
        val k = Knoten(beweis = beweisText.replace("\"balance\":\"$spiegel\"", "\"balance\":\"${spiegel + 1}\""))
        assertTrue(k.beweis != beweisText)
        val b = pruefung(k).first.pruefe(adresse, spiegel + 1)
        assertEquals(Pruefung.Grund.UNGUELTIG, (b as Pruefung.Befund.NichtGeprueft).grund)
        assertEquals("account", b.detail)
    }

    /**
     * Umbau: Die abgelegte Kette endet auf 5 Headern, die der Knoten nicht
     * kennt (anderer Zweig); der Knoten hat 10 Header ab derselben Stelle.
     * Gleiche Difficulty je Header -> der Knoten-Zweig hat mehr Arbeit und
     * wird uebernommen. Nennen die eigenen 5 Header die 6-fache Difficulty,
     * hat der eigene Zweig mehr Arbeit und bleibt.
     */
    @Test
    fun umbauNurMitMehrArbeit() {
        val (_, a) = pruefung(Knoten())
        a.abgleichen(jetzt)
        val stand = a.letzterStand()!!
        val behalten = stand.koepfe.dropLast(10)

        fun ablage(schwerer: Boolean): Pair<Speicher, ByteArray> {
            val fremd = ArrayList<ByteArray>()
            var prev = behalten.last().hash
            var weg = BigInteger.ZERO
            var dazu = BigInteger.ZERO
            for (i in 0 until 5) {
                val r = stand.koepfe[behalten.size + i].roh.copyOf()
                prev.copyInto(r, 8)
                r[72] = (r[72].toInt() xor 0x55).toByte()
                if (schwerer) {
                    // Difficulty-Feld (Klartext unter 2^31) x6.
                    var d = 0L
                    for (j in 0 until 4) d = d or ((r[112 + j].toLong() and 0xff) shl (8 * j))
                    d *= 6
                    for (j in 0 until 4) r[112 + j] = (d shr (8 * j)).toByte()
                }
                weg += stand.koepfe[behalten.size + i].difficulty
                dazu += Kopfkette.lies(r).difficulty
                fremd += r
                prev = Hashes.sha256d(r)
            }
            val arbeit = stand.arbeitSeitAnker -
                stand.koepfe.takeLast(5).fold(BigInteger.ZERO) { x, k -> x + k.difficulty } - weg + dazu
            return Speicher(buildString {
                append("yskar-kopfstand-1\n")
                append("${Anker.MAINNET.hoehe} ${Hex.toHex(Anker.MAINNET.hash)}\n")
                append("$arbeit\n")
                behalten.forEach { append(Hex.toHex(it.roh)).append('\n') }
                fremd.forEach { append(Hex.toHex(it)).append('\n') }
            }) to prev
        }

        val (leicht, _) = ablage(schwerer = false)
        val wenig = Kopfabgleich(Knoten(), { "https://knoten.test" }, leicht, ablagePruefen = false).abgleichen(jetzt)
        assertTrue(wenig.toString(), wenig is Kopfabgleich.Ergebnis.Ok && wenig.umgebaut)
        assertEquals(Hex.toHex(stand.tipHash), Hex.toHex((wenig as Kopfabgleich.Ergebnis.Ok).stand.tipHash))
        assertEquals(stand.arbeitSeitAnker, wenig.stand.arbeitSeitAnker)

        val (schwer, eigeneSpitze) = ablage(schwerer = true)
        val viel = Kopfabgleich(Knoten(), { "https://knoten.test" }, schwer, ablagePruefen = false).abgleichen(jetzt)
        assertTrue(viel.toString(), viel is Kopfabgleich.Ergebnis.Fehler)
        assertEquals("umbau_weniger_arbeit", (viel as Kopfabgleich.Ergebnis.Fehler).grund)
        assertEquals(Hex.toHex(eigeneSpitze), Hex.toHex(viel.stand!!.tipHash))
    }
    @Test
    fun kaputteAblageBeginntNeuAmAnker() {
        val k = Knoten()
        val (p, a) = pruefung(k, Speicher("Muell\n1 2\n3\nzz"))
        assertTrue(p.pruefe(adresse, spiegel) is Pruefung.Befund.Geprueft)
        assertNotNull(a.letzterStand())
        assertTrue(k.abrufe.first(), k.abrufe.first().contains("from=${Anker.MAINNET.hoehe - Kopfkette.ankerLaenge() + 1}"))
    }

    // ------------------------------------------------ Gegenpruefung SPV-1

    /** Eine echte, gepruefte Ablage - Grundlage fuer die Manipulationen. */
    private fun echteAblage(): String {
        val s = Speicher()
        val (p, _) = pruefung(Knoten(), s)
        assertTrue(p.pruefe(adresse, spiegel) is Pruefung.Befund.Geprueft)
        return s.text!!
    }

    private fun beginntAmAnker(ablage: String) {
        val k = Knoten()
        val (p, _) = pruefung(k, Speicher(ablage))
        assertTrue(p.pruefe(adresse, spiegel) is Pruefung.Befund.Geprueft)
        val ankerStart = Anker.MAINNET.hoehe - Kopfkette.ankerLaenge() + 1
        assertTrue(k.abrufe.first(), k.abrufe.first().contains("from=$ankerStart"))
    }

    @Test
    fun echteAblageWirdUebernommen() {
        val k = Knoten()
        val (p, _) = pruefung(k, Speicher(echteAblage()))
        assertTrue(p.pruefe(adresse, spiegel) is Pruefung.Befund.Geprueft)
        assertTrue(k.abrufe.first(), k.abrufe.first().contains("from=${(auf["tip"] as Number).toLong() + 1}"))
    }

    @Test
    fun ablageMitFalscherArbeitWirdVerworfen() {
        val z = echteAblage().lines().toMutableList()
        z[2] = (BigInteger(z[2]) + BigInteger.TEN.pow(30)).toString()
        beginntAmAnker(z.joinToString("\n"))
    }

    @Test
    fun ablageMitFremderSpitzeWirdVerworfen() {
        // Spitze mit anderem stateRoot: verkettet bleibt alles, aber der PoW passt nicht mehr.
        val z = echteAblage().lines().filter { it.isNotBlank() }.toMutableList()
        val letzte = z.last()
        z[z.size - 1] = letzte.substring(0, 144) + (if (letzte[144] == '0') "1" else "0") + letzte.substring(145)
        beginntAmAnker(z.joinToString("\n"))
    }

    @Test
    fun ablageMitUnterschlagenemHeaderWirdVerworfen() {
        // Ein Header aus der Mitte fehlt: Hoehen und Verkettung brechen.
        val z = echteAblage().lines().filter { it.isNotBlank() }.toMutableList()
        z.removeAt(60)
        beginntAmAnker(z.joinToString("\n"))
    }

    // ------------------------------------------------ Gegenpruefung SPV-2

    private fun abgleichMit(verfaelschen: (String) -> String): Kopfabgleich.Ergebnis =
        Kopfabgleich(Knoten(verfaelschen = verfaelschen), { "https://knoten.test" }, Speicher()).abgleichen(jetzt)

    @Test
    fun antwortMitFalschemFromWirdAbgelehnt() {
        val e = abgleichMit { t -> Regex("\"from\":(\\d+)").replace(t) { m -> "\"from\":${m.groupValues[1].toLong() + 1}" } }
        assertEquals("antwort_widerspruch:from", (e as Kopfabgleich.Ergebnis.Fehler).grund)
    }

    @Test
    fun antwortMitFalschemTipHashWirdAbgelehnt() {
        val e = abgleichMit { t ->
            // Nur die zweite Antwort (ab der Ankerspitze) reicht bis zur Spitze.
            if (t.contains("\"from\":${Anker.MAINNET.hoehe + 1}")) t.replace(Regex("\"tipHash\":\"[0-9a-f]{64}\""), "\"tipHash\":\"${"ab".repeat(32)}\"") else t
        }
        assertEquals("antwort_widerspruch:tipHash", (e as Kopfabgleich.Ergebnis.Fehler).grund)
        // Der Anker steht, mehr nicht.
        assertEquals(Anker.MAINNET.hoehe, e.stand!!.tip.height)
    }

    @Test
    fun verschwiegeneHeaderWerdenErkannt() {
        // Der Knoten nennt die echte Spitze, liefert aber nur die Haelfte - ohne Grund.
        val e = abgleichMit { t ->
            if (!t.contains("\"from\":${Anker.MAINNET.hoehe + 1}")) return@abgleichMit t
            val h = Regex("\"headers\":\\[(.*)]").find(t)!!.groupValues[1].split(",")
            t.replace(Regex("\"headers\":\\[.*]"), "\"headers\":[" + h.take(h.size / 2).joinToString(",") + "]")
        }
        assertEquals("antwort_widerspruch:anzahl", (e as Kopfabgleich.Ergebnis.Fehler).grund)
    }

    @Test
    fun kurzerTipHashWirdAbgelehnt() {
        val e = abgleichMit { it.replace(Regex("\"tipHash\":\"[0-9a-f]{64}\""), "\"tipHash\":\"abcd\"") }
        assertEquals("json", (e as Kopfabgleich.Ergebnis.Fehler).grund)
    }
}