package com.yskar.wallet.kern

import java.math.BigInteger

/**
 * Kontobeweis pruefen (SPV, Phase 1 im Knoten, Kotlin-Seite in Phase 2).
 *
 * Portiert aus src/lib/core/smt.ts (verifySmtProof, smtProofFromJson) und
 * src/lib/core/kontoBeweis.ts (verifyKontoBeweis) des Knotens; Format in
 * docs/SPV_PROOFS.md. Ob die Kotlin-Seite gleich entscheidet, zeigen die
 * Vektoren des Knotens (KontobeweisTest).
 *
 * Eingabe ist bereits gelesenes JSON als Map/List/String/Number/Boolean -
 * so bleibt dieses Paket frei von Android und Bibliotheken. Das Lesen aus
 * dem Netz macht netz/Beweisabruf.kt.
 *
 * Was die Pruefung zusichert: Der Header ist genau dieser (Hash), und seine
 * Zustandswurzel enthaelt dieses Konto mit diesem Stand - oder enthaelt es
 * nicht (0 / 0). Dass der Header zur Kette mit der meisten Arbeit gehoert,
 * sichert erst die Header-Kette (Kopfkette) - darum `blockHash` erwarten.
 */
object SmtBeweis {
    const val MAX_TIEFE = 256
    const val MAX_WERT = 1024
    private val LEER = ByteArray(32)

    sealed class Ende {
        object Leer : Ende()
        class Blatt(val key: ByteArray, val value: ByteArray) : Ende()
    }

    class Beweis(val siblings: List<ByteArray>, val ende: Ende)

    sealed class Ergebnis {
        class Enthalten(val value: ByteArray) : Ergebnis()
        object NichtEnthalten : Ergebnis()
        class Falsch(val grund: String) : Ergebnis()
    }

    fun key(rohadresse: ByteArray): ByteArray = Hashes.sha256(rohadresse)

    fun blatt(key: ByteArray, value: ByteArray): ByteArray {
        val b = ByteArray(1 + 32 + value.size)
        key.copyInto(b, 1)
        value.copyInto(b, 33)
        return Hashes.sha256d(b)
    }

    fun knoten(links: ByteArray, rechts: ByteArray): ByteArray {
        val b = ByteArray(65)
        b[0] = 0x01
        links.copyInto(b, 1)
        rechts.copyInto(b, 33)
        return Hashes.sha256d(b)
    }

    private fun bit(k: ByteArray, d: Int): Int = (k[d shr 3].toInt() shr (7 - (d and 7))) and 1

    /** Strenges Hex: nur 0-9a-f, gerade Laenge, optional feste Bytezahl. Sonst null. */
    fun strengHex(s: Any?, bytes: Int? = null): ByteArray? {
        if (s !is String || s.length % 2 != 0) return null
        if (bytes != null && s.length != bytes * 2) return null
        for (c in s) if (c !in '0'..'9' && c !in 'a'..'f') return null
        return Hex.fromHex(s)
    }

    private fun nurFelder(o: Map<*, *>, erlaubt: Set<String>) = o.keys.all { it in erlaubt }

    /** JSON-Form (smtProofFromJson) streng lesen; null bei jeder Abweichung. */
    fun ausJson(j: Any?): Beweis? {
        if (j !is Map<*, *> || !nurFelder(j, setOf("siblings", "terminal"))) return null
        val sib = j["siblings"] as? List<*> ?: return null
        if (sib.size > MAX_TIEFE) return null
        val siblings = sib.map { strengHex(it, 32) ?: return null }
        val t = j["terminal"] as? Map<*, *> ?: return null
        return when (t["type"]) {
            "empty" -> if (nurFelder(t, setOf("type"))) Beweis(siblings, Ende.Leer) else null
            "leaf" -> {
                if (!nurFelder(t, setOf("type", "key", "value"))) return null
                val key = strengHex(t["key"], 32) ?: return null
                val value = strengHex(t["value"]) ?: return null
                if (value.size > MAX_WERT) return null
                Beweis(siblings, Ende.Blatt(key, value))
            }
            else -> null
        }
    }

    /** verifySmtProof. Wirft nie. */
    fun pruefen(root: ByteArray, key: ByteArray, p: Beweis, wertLaenge: Int? = null): Ergebnis {
        if (root.size != 32) return Ergebnis.Falsch("wurzel")
        if (key.size != 32) return Ergebnis.Falsch("schluessel")
        val d = p.siblings.size
        if (d > MAX_TIEFE) return Ergebnis.Falsch("zu_tief")
        if (p.siblings.any { it.size != 32 }) return Ergebnis.Falsch("sibling_form")
        if (d > 0 && p.siblings[d - 1].contentEquals(LEER)) return Ergebnis.Falsch("nicht_kanonisch")
        var h: ByteArray
        val ergebnis: Ergebnis
        when (val e = p.ende) {
            is Ende.Leer -> {
                if (d == MAX_TIEFE) return Ergebnis.Falsch("nicht_kanonisch")
                h = LEER
                ergebnis = Ergebnis.NichtEnthalten
            }
            is Ende.Blatt -> {
                if (e.key.size != 32) return Ergebnis.Falsch("blatt_schluessel")
                val laengeOk = if (wertLaenge != null) e.value.size == wertLaenge else e.value.size <= MAX_WERT
                if (!laengeOk) return Ergebnis.Falsch("blatt_wert_laenge")
                for (i in 0 until d) if (bit(e.key, i) != bit(key, i)) return Ergebnis.Falsch("blatt_abseits")
                h = blatt(e.key, e.value)
                ergebnis = if (e.key.contentEquals(key)) Ergebnis.Enthalten(e.value.copyOf()) else Ergebnis.NichtEnthalten
            }
        }
        for (i in d - 1 downTo 0) {
            val s = p.siblings[i]
            h = if (bit(key, i) == 0) knoten(h, s) else knoten(s, h)
        }
        return if (h.contentEquals(root)) ergebnis else Ergebnis.Falsch("wurzel_falsch")
    }
}

object Kontobeweis {
    const val FORMAT = "yskar-account-proof-1"
    const val RECORD_BYTES = 81
    private const val STATE_ROOT_OFFSET = 72
    private val U64_MAX: BigInteger = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE)

    data class Stand(val balance: BigInteger, val nonce: BigInteger)

    sealed class Ergebnis {
        class Ok(
            val height: Long,
            val blockHash: ByteArray,
            val stateRoot: ByteArray,
            val rawAddress: ByteArray,
            val included: Boolean,
            val balance: BigInteger,
            val nonce: BigInteger,
        ) : Ergebnis()

        class Falsch(val grund: String) : Ergebnis()
    }

    private fun u64le(b: ByteArray, o: Int): BigInteger {
        val be = ByteArray(8) { b[o + 7 - it] }
        return BigInteger(1, be)
    }

    /** Kontoeintrag Fassung 1 (CONSENSUS_V6.md 5.1) streng lesen; sonst null. */
    fun record(v: ByteArray): Stand? {
        if (v.size != RECORD_BYTES || v[0].toInt() != 1) return null
        for (i in 17 until RECORD_BYTES) if (v[i].toInt() != 0) return null
        val s = Stand(u64le(v, 1), u64le(v, 9))
        return if (s.balance.signum() == 0 && s.nonce.signum() == 0) null else s
    }

    private fun dezimalU64(s: Any?): BigInteger? {
        if (s !is String || !Regex("^(0|[1-9][0-9]{0,19})$").matches(s)) return null
        val v = BigInteger(s)
        return if (v <= U64_MAX) v else null
    }

    private fun ganzzahl(x: Any?): Long? = when (x) {
        is Int -> x.toLong()
        is Long -> x
        else -> null
    }

    private fun rohOk(raw: ByteArray) = try { Address.splitRaw(raw); true } catch (e: RuntimeException) { false }

    /**
     * Antwort von GET /api/v2/beweis/konto/<adresse> pruefen. Wirft nie.
     * PFLICHT: die erfragte Adresse (`adresse`) - sonst koennte der Knoten
     * ein anderes Konto beweisen. `blockHash` (aus der Header-Kette) und
     * `height` optional, aber streng.
     */
    fun pruefen(antwort: Any?, adresse: String?, blockHash: ByteArray? = null, height: Long? = null): Ergebnis =
        try {
            pruefe(antwort, adresse, blockHash, height)
        } catch (e: RuntimeException) {
            Ergebnis.Falsch("unlesbar")
        }

    private fun pruefe(j: Any?, adresse: String?, exHash: ByteArray?, exHeight: Long?): Ergebnis {
        fun nein(g: String) = Ergebnis.Falsch(g)
        if (j !is Map<*, *>) return nein("form")
        if (j["format"] != FORMAT) return nein("format")
        if (adresse.isNullOrEmpty()) return nein("address_erwartet")
        val erwartet = try { Address.decode(adresse) } catch (e: RuntimeException) { return nein("address_erwartet") }
        if (exHash != null && exHash.size != 32) return nein("block_hash_erwartet")
        if (exHeight != null && exHeight < 0) return nein("hoehe_erwartet")

        val header = SmtBeweis.strengHex(j["header"], Kopfkette.HEADER_BYTES) ?: return nein("header")
        val blockHash = SmtBeweis.strengHex(j["blockHash"], 32) ?: return nein("block_hash")
        if (!Hashes.sha256d(header).contentEquals(blockHash)) return nein("block_hash")
        if (exHash != null && !exHash.contentEquals(blockHash)) return nein("block_hash_erwartet")
        val height = ganzzahl(j["height"]) ?: return nein("hoehe")
        val kopfHoehe = Reader(header.copyOfRange(4, 8)).u32()
        if (height < 0 || height != kopfHoehe) return nein("hoehe")
        if (exHeight != null && exHeight != height) return nein("hoehe_erwartet")
        val stateRoot = header.copyOfRange(STATE_ROOT_OFFSET, STATE_ROOT_OFFSET + 32)
        val rootFeld = SmtBeweis.strengHex(j["stateRoot"], 32)
        if (rootFeld == null || !rootFeld.contentEquals(stateRoot)) return nein("state_root")

        val raw = SmtBeweis.strengHex(j["rawAddress"]) ?: return nein("raw_address")
        if (!rohOk(raw)) return nein("raw_address")
        val text = j["address"] as? String ?: return nein("address")
        val ausText = try { Address.decode(text) } catch (e: RuntimeException) { return nein("address") }
        if (!ausText.contentEquals(raw)) return nein("address")
        if (!erwartet.contentEquals(raw)) return nein("address_erwartet")
        val key = SmtBeweis.key(raw)
        val keyFeld = SmtBeweis.strengHex(j["key"], 32)
        if (keyFeld == null || !keyFeld.contentEquals(key)) return nein("key")

        val beweis = SmtBeweis.ausJson(j["proof"]) ?: return nein("proof_form")
        var stand = Stand(BigInteger.ZERO, BigInteger.ZERO)
        val included = when (val r = SmtBeweis.pruefen(stateRoot, key, beweis, RECORD_BYTES)) {
            is SmtBeweis.Ergebnis.Falsch -> return nein("proof:${r.grund}")
            is SmtBeweis.Ergebnis.Enthalten -> {
                stand = record(r.value) ?: return nein("record")
                true
            }
            SmtBeweis.Ergebnis.NichtEnthalten -> false
        }

        if (j["included"] != included) return nein("included")
        val acc = j["account"] as? Map<*, *> ?: return nein("account")
        if (dezimalU64(acc["balance"]) != stand.balance || dezimalU64(acc["nonce"]) != stand.nonce) return nein("account")

        return Ergebnis.Ok(height, blockHash, stateRoot, raw, included, stand.balance, stand.nonce)
    }
}
