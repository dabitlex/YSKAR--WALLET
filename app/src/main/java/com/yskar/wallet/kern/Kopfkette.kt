package com.yskar.wallet.kern

import java.math.BigInteger

/**
 * Header-Kette pruefen (SPV, Phase 2).
 *
 * Portiert aus src/lib/core/kopfKette.ts des Knotens (YSKAR), Regeln in
 * docs/SPV_HEADERS.md. Die Wallet laedt nur Header (GET /api/v2/headers) und
 * prueft jeden selbst - mit GENAU den Kopf-Regeln des Knotens und in seiner
 * Reihenfolge. Ob sie gleich rechnet, zeigen die Testvektoren des Knotens
 * (KopfketteTest).
 *
 * Nur java.math und java.security: laeuft unveraendert im JVM-Unittest und
 * auf dem Geraet.
 */

/** Netzparameter, soweit die Kopf-Regeln sie brauchen (networks.ts). */
data class KopfNetz(
    val name: String,
    val targetBlockTime: Long,
    val minDifficulty: BigInteger,
    val genesisDifficulty: BigInteger,
    val lwmaWindow: Int,
    val lwmaClamp: Long,
    val solvetimeCap: Long,
    val v5Height: Long,
    val v6Height: Long,
) {
    companion object {
        val MAINNET = KopfNetz(
            name = Params.NETWORK,
            targetBlockTime = 600,
            minDifficulty = BigInteger.valueOf(4_096),
            genesisDifficulty = BigInteger.valueOf(24_576),
            lwmaWindow = 45,
            lwmaClamp = 4,
            solvetimeCap = 6,
            v5Height = 7_000,
            v6Height = Params.V6_HEIGHT.toLong(),
        )
    }
}

/** Ein gelesener 136-Byte-Header. `roh` und `hash` gehoeren dazu. */
class Kopf(
    val version: Long,
    val height: Long,
    val prevHash: ByteArray,
    val merkleRoot: ByteArray,
    val stateRoot: ByteArray,
    /** Unix-Sekunden. null, wenn das u64 ueber 2^63 liegt - dann ist er sicher zu weit in der Zukunft. */
    val timestamp: Long?,
    val difficulty: BigInteger,
    val roh: ByteArray,
    val hash: ByteArray,
)

/** Schwierigkeit: Feld im Header, Abrunden, Ziel (PROTOCOL.md "Encoding of the difficulty field"). */
object Schwierigkeit {
    /** Ab dieser Hoehe Gleitkomma-Feld und floorDifficulty - in JEDEM Netz (params.ts). */
    const val DIFF_V4_HEIGHT = 6_000L
    private val KLARTEXT_GRENZE: BigInteger = BigInteger.ONE.shiftLeft(31)
    private const val MANTISSE_BITS = 24
    val MAX_DIFFICULTY: BigInteger = BigInteger.ONE.shiftLeft(MANTISSE_BITS).subtract(BigInteger.ONE).shiftLeft(216)
    private val SHIFT: BigInteger = BigInteger.ONE.shiftLeft(240)

    /** 4-Byte-Feld (0 .. 2^32-1) -> Wert. Wirft bei unzulaessigem Exponenten. */
    fun decode(feld: Long, height: Long): BigInteger {
        require(feld in 0..0xffff_ffffL) { "difficulty-Feld ausserhalb u32: $feld" }
        val f = BigInteger.valueOf(feld)
        if (height < DIFF_V4_HEIGHT || f < KLARTEXT_GRENZE) return f
        val e = ((feld ushr 23) and 0xff).toInt()
        val m = (feld and 0x7f_ffffL) or (1L shl 23)
        require(e in 8..216) { "difficulty-Exponent unzulaessig: $e" }
        return BigInteger.valueOf(m).shiftLeft(e)
    }

    fun floor(v: BigInteger): BigInteger {
        if (v < KLARTEXT_GRENZE) return v
        if (v >= MAX_DIFFICULTY) return MAX_DIFFICULTY
        val e = v.bitLength() - MANTISSE_BITS
        return v.shiftRight(e).shiftLeft(e)
    }

    fun anHoehe(v: BigInteger, height: Long): BigInteger = if (height >= DIFF_V4_HEIGHT) floor(v) else v

    /** sha256d(Header) als Big-Endian-Zahl <= floor(2^240 / difficulty). Difficulty <= 0: kein Ziel, Fehler. */
    fun erfuellt(hash: ByteArray, difficulty: BigInteger): Boolean {
        require(difficulty.signum() > 0) { "difficulty muss > 0 sein" }
        return BigInteger(1, hash) <= SHIFT.divide(difficulty)
    }
}

/** Eine Loesungszeit mit der Difficulty des Blocks (difficulty.ts BlockTiming). */
data class Loesung(val difficulty: BigInteger, val sekunden: Long)

/** LWMA, Notfallregel, Median - difficulty.ts, nur ganzzahlig. */
object Anpassung {
    private const val EMERGENCY_FACTOR = 3L
    private const val MEDIAN_TIME_BLOCKS = 11
    const val MAX_FUTURE_DRIFT = 120L

    fun naechste(recent: List<Loesung>, netz: KopfNetz): BigInteger {
        if (recent.isEmpty()) return netz.minDifficulty
        val n = minOf(recent.size, netz.lwmaWindow)
        val win = recent.takeLast(n)
        val cap = netz.solvetimeCap * netz.targetBlockTime
        var weighted = BigInteger.ZERO
        var sumDiff = BigInteger.ZERO
        for (i in win.indices) {
            var s = win[i].sekunden
            if (s < 1) s = 1
            if (s > cap) s = cap
            weighted += BigInteger.valueOf(s) * BigInteger.valueOf(i + 1L)
            sumDiff += win[i].difficulty
        }
        if (weighted.signum() <= 0) return netz.minDifficulty
        val nb = BigInteger.valueOf(n.toLong())
        val k = nb * (nb + BigInteger.ONE) / BigInteger.TWO
        var next = (sumDiff * BigInteger.valueOf(netz.targetBlockTime) * k) / (nb * weighted)
        val last = win.last().difficulty
        val upper = last * BigInteger.valueOf(netz.lwmaClamp)
        val lower = last / BigInteger.valueOf(netz.lwmaClamp)
        if (next > upper) next = upper
        if (next < lower) next = lower
        return if (next < netz.minDifficulty) netz.minDifficulty else next
    }

    /** validate.ts expectedDifficulty: ohne Messwerte die Genesis-Vorgabe. */
    fun erwartet(timings: List<Loesung>, netz: KopfNetz): BigInteger =
        if (timings.isEmpty()) netz.genesisDifficulty else naechste(timings, netz)

    fun gelockert(base: BigInteger, sekundenSeitLetztem: Long, netz: KopfNetz): BigInteger {
        val threshold = EMERGENCY_FACTOR * netz.targetBlockTime
        if (sekundenSeitLetztem <= threshold) return base
        val eased = base * BigInteger.valueOf(threshold) / BigInteger.valueOf(sekundenSeitLetztem)
        return if (eased < netz.minDifficulty) netz.minDifficulty else eased
    }

    fun median(zeiten: List<Long>): Long {
        if (zeiten.isEmpty()) return 0
        val w = zeiten.takeLast(MEDIAN_TIME_BLOCKS).sorted()
        return w[w.size / 2]
    }

    const val MEDIAN_FENSTER = MEDIAN_TIME_BLOCKS
}

/** Was die Wallet sich merkt, um den naechsten Header zu pruefen. */
class KopfStand(
    /** Die letzten ankerLaenge() Header, aeltester zuerst. */
    val koepfe: List<Kopf>,
    val tipHash: ByteArray,
    /** Summe der Difficulty aller Header nach dem Anker. */
    val arbeitSeitAnker: BigInteger,
) {
    val tip: Kopf get() = koepfe.last()
}

sealed class KopfErgebnis {
    class Ok(val stand: KopfStand) : KopfErgebnis()
    /** `grund` wie im Knoten: unlesbar, pow_failed, bad_version, higher_revision, height, prev_hash, timestamp, difficulty. */
    class Fehler(val grund: String, val detail: String? = null) : KopfErgebnis()
}

object Kopfkette {
    const val HEADER_BYTES = 136

    fun ankerLaenge(netz: KopfNetz = KopfNetz.MAINNET): Int = maxOf(netz.lwmaWindow + 2, Anpassung.MEDIAN_FENSTER)

    /** 136 Byte lesen (block.ts deserializeHeader). Wirft bei falscher Laenge oder unlesbarer Difficulty. */
    fun lies(roh: ByteArray): Kopf {
        require(roh.size == HEADER_BYTES) { "Header muss $HEADER_BYTES Byte sein, ist ${roh.size}" }
        fun u32(o: Int): Long {
            var v = 0L
            for (i in 0 until 4) v = v or ((roh[o + i].toLong() and 0xff) shl (8 * i))
            return v
        }
        fun u64(o: Int): Long {
            var v = 0L
            for (i in 0 until 8) v = v or ((roh[o + i].toLong() and 0xff) shl (8 * i))
            return v
        }
        val height = u32(4)
        val ts = u64(104)
        return Kopf(
            version = u32(0),
            height = height,
            prevHash = roh.copyOfRange(8, 40),
            merkleRoot = roh.copyOfRange(40, 72),
            stateRoot = roh.copyOfRange(72, 104),
            timestamp = if (ts < 0) null else ts,
            difficulty = Schwierigkeit.decode(u32(112), height),
            roh = roh.copyOf(),
            hash = Hashes.sha256d(roh),
        )
    }

    /**
     * Anker pruefen: lesbar, lueckenlos verkettet, letzter Hash = fester Hash.
     * Kein Proof of Work - dem Anker wird ueber den Hash vertraut. Kuerzer
     * als ankerLaenge() nur ab dem Genesis-Block. Liefert den Stand oder den
     * Grund (leer, vertrauter_hash, unlesbar, height, prev_hash, laenge, anker_hash).
     */
    fun ankerPruefen(roh: List<ByteArray>, vertrauterHash: ByteArray, netz: KopfNetz = KopfNetz.MAINNET): Pair<KopfStand?, String?> {
        if (roh.isEmpty()) return null to "leer"
        if (vertrauterHash.size != 32) return null to "vertrauter_hash"
        val koepfe = ArrayList<Kopf>(roh.size)
        for (r in roh) {
            val k = try { lies(r) } catch (e: IllegalArgumentException) { return null to "unlesbar" }
            val vor = koepfe.lastOrNull()
            if (vor != null) {
                if (k.height != vor.height + 1) return null to "height"
                if (!k.prevHash.contentEquals(vor.hash)) return null to "prev_hash"
            }
            koepfe.add(k)
        }
        val noetig = ankerLaenge(netz)
        if (koepfe.size != noetig && !(koepfe[0].height == 0L && koepfe.size < noetig)) return null to "laenge"
        if (!koepfe.last().hash.contentEquals(vertrauterHash)) return null to "anker_hash"
        return KopfStand(koepfe, koepfe.last().hash, BigInteger.ZERO) to null
    }

    /** Einen Header anhaengen. Wirft nie. `jetzt`: Unix-Sekunden der Uhr des Geraets. */
    fun anhaengen(
        stand: KopfStand,
        roh: ByteArray,
        jetzt: Long,
        netz: KopfNetz = KopfNetz.MAINNET,
        /** Wie viele Header der Stand behaelt - mindestens ankerLaenge(); mehr, um Umbauten zurueckzugehen. */
        behalten: Int = ankerLaenge(netz),
    ): KopfErgebnis =
        try {
            pruefe(stand, roh, jetzt, netz, maxOf(behalten, ankerLaenge(netz)))
        } catch (e: RuntimeException) {
            KopfErgebnis.Fehler("unlesbar", e.message)
        }

    private fun pruefe(stand: KopfStand, roh: ByteArray, jetzt: Long, netz: KopfNetz, behalten: Int): KopfErgebnis {
        // 1. lesbar, Proof of Work gegen die genannte Difficulty, Versionsregel (block.ts precheckHeader)
        if (roh.size != HEADER_BYTES) return KopfErgebnis.Fehler("unlesbar")
        val h = try { lies(roh) } catch (e: IllegalArgumentException) { return KopfErgebnis.Fehler("unlesbar", e.message) }
        val pow = try { Schwierigkeit.erfuellt(h.hash, h.difficulty) } catch (e: IllegalArgumentException) {
            return KopfErgebnis.Fehler("unlesbar", e.message)
        }
        if (!pow) return KopfErgebnis.Fehler("pow_failed")
        val sollVersion = if (h.height >= netz.v6Height) Params.BLOCK_VERSION_V6.toLong() else 1L
        if (h.version != sollVersion) {
            return KopfErgebnis.Fehler(if (h.version > Params.BLOCK_VERSION_V6) "higher_revision" else "bad_version")
        }

        // 2. Einordnung
        val vor = stand.tip
        if (h.height != vor.height + 1) return KopfErgebnis.Fehler("height", "erwartet ${vor.height + 1}, erhalten ${h.height}")
        if (!h.prevHash.contentEquals(stand.tipHash)) return KopfErgebnis.Fehler("prev_hash")

        // 3. Zeitstempel (difficulty.ts checkTimestamp, validate.ts checkParentTimestamp)
        val zeiten = stand.koepfe.map { it.timestamp!! }.takeLast(Anpassung.MEDIAN_FENSTER)
        val ts = h.timestamp
        if (zeiten.isNotEmpty() && ts != null && ts <= Anpassung.median(zeiten)) return KopfErgebnis.Fehler("timestamp", "too_early")
        if (ts == null || ts > jetzt + Anpassung.MAX_FUTURE_DRIFT) return KopfErgebnis.Fehler("timestamp", "too_far_ahead")
        if (h.height >= netz.v5Height && ts < vor.timestamp!!) return KopfErgebnis.Fehler("timestamp", "before_parent")

        // 4. Difficulty (validate.ts checkDifficulty)
        val timings = stand.koepfe.takeLast(ankerLaenge(netz)).zipWithNext { a, b -> Loesung(b.difficulty, b.timestamp!! - a.timestamp!!) }
            .takeLast(netz.lwmaWindow + 1)
        val roh0 = Anpassung.erwartet(timings, netz)
        val elapsed = if (ts > vor.timestamp!!) ts - vor.timestamp else 0L
        val regular = Schwierigkeit.anHoehe(roh0, h.height)
        val eased = Schwierigkeit.anHoehe(Anpassung.gelockert(roh0, elapsed, netz), h.height)
        if (h.difficulty > regular || h.difficulty < eased) {
            return KopfErgebnis.Fehler("difficulty", "${h.difficulty} liegt nicht zwischen $eased und $regular")
        }
        if (h.difficulty < netz.minDifficulty) return KopfErgebnis.Fehler("difficulty", "unter der Untergrenze ${netz.minDifficulty}")

        val koepfe = (stand.koepfe.takeLast(behalten - 1) + h)
        return KopfErgebnis.Ok(KopfStand(koepfe, h.hash, stand.arbeitSeitAnker + h.difficulty))
    }

    /** Mehrere Header nacheinander; beim ersten Fehler Schluss. Liefert Stand, Index des Fehlers (oder -1) und Fehler. */
    fun kettePruefen(
        stand: KopfStand,
        roh: List<ByteArray>,
        jetzt: Long,
        netz: KopfNetz = KopfNetz.MAINNET,
        behalten: Int = ankerLaenge(netz),
    ): Triple<KopfStand, Int, KopfErgebnis.Fehler?> {
        var s = stand
        for (i in roh.indices) {
            when (val r = anhaengen(s, roh[i], jetzt, netz, behalten)) {
                is KopfErgebnis.Ok -> s = r.stand
                is KopfErgebnis.Fehler -> return Triple(s, i, r)
            }
        }
        return Triple(s, -1, null)
    }

    /**
     * Den Stand auf Hoehe [hoehe] zuruecksetzen - fuer einen Umbau der Kette.
     * Null, wenn [hoehe] nicht im Fenster liegt oder danach weniger als
     * ankerLaenge() Header uebrig blieben (dann laesst sich der naechste
     * Header nicht mehr nachrechnen). Die Arbeit der verworfenen Header geht ab.
     */
    fun zurueckBis(stand: KopfStand, hoehe: Long, netz: KopfNetz = KopfNetz.MAINNET): KopfStand? {
        val i = stand.koepfe.indexOfFirst { it.height == hoehe }
        if (i < 0) return null
        val bleibt = stand.koepfe.subList(0, i + 1).toList()
        val erstHoehe = bleibt.first().height
        if (bleibt.size < ankerLaenge(netz) && erstHoehe != 0L) return null
        val weg = stand.koepfe.subList(i + 1, stand.koepfe.size).fold(BigInteger.ZERO) { a, k -> a + k.difficulty }
        return KopfStand(bleibt, bleibt.last().hash, stand.arbeitSeitAnker - weg)
    }

    /** Der Header auf Hoehe [hoehe], wenn er im Fenster liegt. */
    fun kopfAuf(stand: KopfStand, hoehe: Long): Kopf? = stand.koepfe.firstOrNull { it.height == hoehe }
}