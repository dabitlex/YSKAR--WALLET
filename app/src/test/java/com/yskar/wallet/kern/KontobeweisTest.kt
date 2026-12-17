package com.yskar.wallet.kern

import com.yskar.wallet.netz.JsonBaum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kontobeweise gegen die Vektoren des Knotens.
 *
 * spv/spv-konto-beweis-vektoren.json stammt unveraendert aus
 * tests/fixtures/ des Knoten-Repos (docs/SPV_PROOFS.md). `expect.ok` ist
 * verbindlich; auch die Gruende vergleichen wir, damit Fehlermeldungen in
 * beiden Welten dasselbe heissen.
 */
class KontobeweisTest {

    @Suppress("UNCHECKED_CAST")
    private val v: Map<String, Any?> by lazy {
        JsonBaum.lies(javaClass.getResourceAsStream("/spv/spv-konto-beweis-vektoren.json")!!
            .use { it.readBytes() }.toString(Charsets.UTF_8)) as Map<String, Any?>
    }

    @Suppress("UNCHECKED_CAST")
    private fun liste(name: String) = v[name] as List<Map<String, Any?>>

    @Suppress("UNCHECKED_CAST")
    private fun obj(o: Map<String, Any?>, k: String) = o[k] as Map<String, Any?>

    @Test
    fun smtBeweise() {
        val faelle = liste("smt")
        assertTrue(faelle.size >= 20)
        for (f in faelle) {
            val name = f["name"] as String
            val ex = obj(f, "expect")
            val beweis = SmtBeweis.ausJson(f["proof"])
            val r = if (beweis == null) {
                SmtBeweis.Ergebnis.Falsch("json")
            } else {
                SmtBeweis.pruefen(Hex.fromHex(f["root"] as String), Hex.fromHex(f["key"] as String), beweis,
                    (f["valueLength"] as Number?)?.toInt())
            }
            when (r) {
                is SmtBeweis.Ergebnis.Falsch -> {
                    assertEquals(name, false, ex["ok"])
                    assertEquals(name, ex["reason"], r.grund)
                }
                is SmtBeweis.Ergebnis.Enthalten -> {
                    assertEquals(name, true, ex["ok"])
                    assertEquals(name, true, ex["included"])
                    assertEquals(name, ex["value"], Hex.toHex(r.value))
                }
                SmtBeweis.Ergebnis.NichtEnthalten -> {
                    assertEquals(name, true, ex["ok"])
                    assertEquals(name, false, ex["included"])
                }
            }
        }
    }

    @Test
    fun kontobeweise() {
        val faelle = liste("account")
        var gut = 0
        var falsch = 0
        for (f in faelle) {
            val name = f["name"] as String
            val ex = obj(f, "expect")
            val erwartet = obj(f, "expected")
            val r = Kontobeweis.pruefen(
                f["response"],
                adresse = erwartet["address"] as String?,
                blockHash = (erwartet["blockHash"] as String?)?.let { Hex.fromHex(it) },
                height = (erwartet["height"] as Number?)?.toLong(),
            )
            when (r) {
                is Kontobeweis.Ergebnis.Falsch -> {
                    assertEquals(name, false, ex["ok"])
                    assertEquals(name, ex["reason"], r.grund)
                    falsch++
                }
                is Kontobeweis.Ergebnis.Ok -> {
                    assertEquals("$name: sollte abgelehnt werden (${ex["reason"]})", true, ex["ok"])
                    assertEquals(name, ex["included"], r.included)
                    assertEquals(name, ex["balance"], r.balance.toString())
                    assertEquals(name, ex["nonce"], r.nonce.toString())
                    assertEquals(name, (ex["height"] as Number).toLong(), r.height)
                    gut++
                }
            }
        }
        assertTrue(gut >= 6 && falsch >= 10)
    }

    @Test
    fun ohneAdresseOderMitMuellNieOk() {
        val gut = liste("account").first()["response"]
        val adr = (obj(liste("account").first(), "expected"))["address"] as String
        assertTrue(Kontobeweis.pruefen(gut, adr) is Kontobeweis.Ergebnis.Ok)
        for (a in listOf(null, "", "ysr1kaputt", adr.uppercase() + "x")) {
            assertEquals("address_erwartet", (Kontobeweis.pruefen(gut, a) as Kontobeweis.Ergebnis.Falsch).grund)
        }
        assertEquals("block_hash_erwartet", (Kontobeweis.pruefen(gut, adr, ByteArray(31)) as Kontobeweis.Ergebnis.Falsch).grund)
        for (muell in listOf(null, "x", 5, emptyList<Any>(), mapOf("format" to Kontobeweis.FORMAT))) {
            assertTrue(Kontobeweis.pruefen(muell, adr) is Kontobeweis.Ergebnis.Falsch)
        }
    }
}
