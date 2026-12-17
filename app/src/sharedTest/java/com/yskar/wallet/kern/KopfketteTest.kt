package com.yskar.wallet.kern

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/**
 * Header-Kette gegen die Testvektoren des Knotens (SPV, Phase 2).
 *
 * spv/spv-kopf-vektoren.json und spv/spv-kopf-mainnet.json stammen
 * unveraendert aus tests/fixtures/ des Knoten-Repos (docs/SPV_HEADERS.md).
 * Weicht hier etwas ab, ist der Port falsch - nicht der Vektor.
 */
class KopfketteTest {

    private fun json(name: String): JSONObject =
        JSONObject(javaClass.getResourceAsStream("/spv/$name")!!.use { it.readBytes() }.toString(Charsets.UTF_8))

    private val v by lazy { json("spv-kopf-vektoren.json") }
    private val m by lazy { json("spv-kopf-mainnet.json") }

    private fun netz(o: JSONObject) = KopfNetz(
        name = o.getString("name"),
        targetBlockTime = o.getString("targetBlockTime").toLong(),
        minDifficulty = BigInteger(o.getString("minDifficulty")),
        genesisDifficulty = BigInteger(o.getString("genesisDifficulty")),
        lwmaWindow = o.getInt("lwmaWindow"),
        lwmaClamp = o.getString("lwmaClamp").toLong(),
        solvetimeCap = o.getString("solvetimeCap").toLong(),
        v5Height = o.getLong("v5Height"),
        v6Height = o.getLong("v6Height"),
    )

    private fun hexListe(a: JSONArray): List<ByteArray> = (0 until a.length()).map { Hex.fromHex(a.getString(it)) }

    @Test
    fun mainnetParameterGleichDemKnoten() {
        assertEquals(netz(v.getJSONObject("mainnetNetz")), KopfNetz.MAINNET)
        assertEquals(47, Kopfkette.ankerLaenge())
    }

    @Test
    fun difficultyFeldUndAbrunden() {
        val decode = v.getJSONObject("funktionen").getJSONArray("decode")
        var unlesbar = 0
        for (i in 0 until decode.length()) {
            val d = decode.getJSONObject(i)
            val ist = try {
                Schwierigkeit.decode(d.getLong("feld"), d.getLong("height")).toString()
            } catch (e: IllegalArgumentException) {
                "unlesbar"
            }
            assertEquals("decode ${d.getLong("feld")} @${d.getLong("height")}", d.getString("wert"), ist)
            if (ist == "unlesbar") unlesbar++
        }
        assertTrue(unlesbar > 0)
        val floor = v.getJSONObject("funktionen").getJSONArray("floor")
        for (i in 0 until floor.length()) {
            val f = floor.getJSONObject(i)
            assertEquals(f.getString("f"), Schwierigkeit.floor(BigInteger(f.getString("v"))).toString())
        }
    }

    @Test
    fun lwmaNotfallregelMedian() {
        val f = v.getJSONObject("funktionen")
        val regtest = netz(v.getJSONObject("netz"))
        val lwma = f.getJSONArray("lwma")
        for (i in 0 until lwma.length()) {
            val l = lwma.getJSONObject(i)
            val n = if (l.getString("netz") == KopfNetz.MAINNET.name) KopfNetz.MAINNET else regtest
            val t = l.getJSONArray("timings")
            val timings = (0 until t.length()).map {
                val p = t.getJSONArray(it)
                Loesung(BigInteger(p.getString(0)), p.getString(1).toLong())
            }
            assertEquals("lwma $i", l.getString("next"), Anpassung.erwartet(timings, n).toString())
        }
        val notfall = f.getJSONArray("notfall")
        for (i in 0 until notfall.length()) {
            val e = notfall.getJSONObject(i)
            assertEquals(
                e.getString("eased"),
                Anpassung.gelockert(BigInteger(e.getString("base")), e.getString("elapsed").toLong(), KopfNetz.MAINNET).toString(),
            )
        }
        val median = f.getJSONArray("median")
        for (i in 0 until median.length()) {
            val o = median.getJSONObject(i)
            val z = o.getJSONArray("zeiten")
            assertEquals(o.getString("median").toLong(), Anpassung.median((0 until z.length()).map { z.getString(it).toLong() }))
        }
    }

    @Test
    fun regtestKetteAngenommenUndJedeFaelschungMitIhremGrund() {
        val n = netz(v.getJSONObject("netz"))
        val jetzt = v.getString("jetzt").toLong()
        val k = v.getJSONObject("kette")
        val (anker, fehler) = Kopfkette.ankerPruefen(hexListe(k.getJSONArray("anker")), Hex.fromHex(k.getString("ankerHash")), n)
        assertNull(fehler)
        val (stand, index, f) = Kopfkette.kettePruefen(anker!!, hexListe(k.getJSONArray("neu")), jetzt, n)
        assertEquals("Fehler bei $index: ${f?.grund} ${f?.detail}", -1, index)
        assertEquals(k.getString("tipHash"), Hex.toHex(stand.tipHash))
        assertEquals(k.getLong("tipHeight"), stand.tip.height)
        assertEquals(k.getString("arbeitSeitAnker"), stand.arbeitSeitAnker.toString())

        assertTrue(Kopfkette.anhaengen(stand, Hex.fromHex(v.getString("gueltigerFolgekopf")), jetzt, n) is KopfErgebnis.Ok)

        val falsch = v.getJSONArray("falsch")
        val gruende = HashSet<String>()
        for (i in 0 until falsch.length()) {
            val o = falsch.getJSONObject(i)
            val r = Kopfkette.anhaengen(stand, Hex.fromHex(o.getString("kopf")), jetzt, n)
            assertTrue(o.getString("name"), r is KopfErgebnis.Fehler)
            r as KopfErgebnis.Fehler
            assertEquals(o.getString("name"), o.getString("grund"), r.grund)
            if (o.has("detail")) assertEquals(o.getString("name"), o.getString("detail"), r.detail)
            gruende.add(r.grund)
        }
        assertEquals(setOf("pow_failed", "bad_version", "higher_revision", "height", "prev_hash", "timestamp", "difficulty"), gruende)
    }

    @Test
    fun echteMainnetHeaderUmDieFassungsgrenzen() {
        val jetzt = m.getString("jetzt").toLong()
        val segmente = m.getJSONArray("segmente")
        assertTrue(segmente.length() >= 4)
        for (i in 0 until segmente.length()) {
            val s = segmente.getJSONObject(i)
            val (anker, fehler) = Kopfkette.ankerPruefen(hexListe(s.getJSONArray("anker")), Hex.fromHex(s.getString("ankerHash")))
            assertNull(fehler)
            val (stand, index, f) = Kopfkette.kettePruefen(anker!!, hexListe(s.getJSONArray("neu")), jetzt)
            assertEquals("Abschnitt $i, Fehler bei $index: ${f?.grund} ${f?.detail}", -1, index)
            assertEquals(s.getString("tipHash"), Hex.toHex(stand.tipHash))
            assertEquals(s.getString("arbeitSeitAnker"), stand.arbeitSeitAnker.toString())

            // Mit einer Uhr aus 2001 sind dieselben Header "aus der Zukunft".
            val (_, idx2, f2) = Kopfkette.kettePruefen(anker, hexListe(s.getJSONArray("neu")), 1_000_000_000L)
            assertEquals(0, idx2)
            assertEquals("timestamp", f2?.grund)
            assertEquals("too_far_ahead", f2?.detail)
        }
    }

    @Test
    fun ankerFehler() {
        val s = m.getJSONArray("segmente").getJSONObject(0)
        val anker = hexListe(s.getJSONArray("anker"))
        val hash = Hex.fromHex(s.getString("ankerHash"))
        assertNotNull(Kopfkette.ankerPruefen(anker, hash).first)
        val fremd = hash.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertEquals("anker_hash", Kopfkette.ankerPruefen(anker, fremd).second)
        assertEquals("laenge", Kopfkette.ankerPruefen(anker.drop(1), hash).second)
        assertEquals("laenge", Kopfkette.ankerPruefen(anker.takeLast(5), hash).second)
        assertEquals("height", Kopfkette.ankerPruefen(anker.take(10) + anker.drop(11), hash).second)
        assertEquals("unlesbar", Kopfkette.ankerPruefen(anker.dropLast(1) + anker.last().copyOf(135), hash).second)
        assertEquals("leer", Kopfkette.ankerPruefen(emptyList(), hash).second)
        assertEquals("vertrauter_hash", Kopfkette.ankerPruefen(anker, ByteArray(31)).second)
    }

    @Test
    fun muellWirdAbgelehntUndWirftNicht() {
        val s = m.getJSONArray("segmente").getJSONObject(3)
        val stand = Kopfkette.ankerPruefen(hexListe(s.getJSONArray("anker")), Hex.fromHex(s.getString("ankerHash"))).first!!
        val jetzt = m.getString("jetzt").toLong()
        for (roh in listOf(ByteArray(0), ByteArray(135), ByteArray(136), ByteArray(137), ByteArray(136) { 0xff.toByte() })) {
            assertTrue(Kopfkette.anhaengen(stand, roh, jetzt) is KopfErgebnis.Fehler)
        }
        // Der Stand haelt hoechstens ankerLaenge Header.
        val (ende, idx, _) = Kopfkette.kettePruefen(stand, hexListe(s.getJSONArray("neu")), jetzt)
        assertEquals(-1, idx)
        assertEquals(Kopfkette.ankerLaenge(), ende.koepfe.size)
    }
}
