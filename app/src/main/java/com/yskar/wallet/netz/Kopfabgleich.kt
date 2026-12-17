package com.yskar.wallet.netz

import com.yskar.wallet.kern.Anker
import com.yskar.wallet.kern.Hex
import com.yskar.wallet.kern.KopfNetz
import com.yskar.wallet.kern.KopfStand
import com.yskar.wallet.kern.Kopfkette
import java.math.BigInteger

/**
 * Header-Kette mit dem Knoten abgleichen (SPV, Phase 3).
 *
 * Ab dem festen [Anker] holt die Wallet nur Header (GET /api/v2/headers) und
 * prueft jeden selbst ([Kopfkette]). Sie behaelt die letzten [FENSTER]
 * Header in einer kleinen Datei ([Ablage]) - mehr als die 47, die die
 * Regeln brauchen, damit sie bei einem Umbau der Kette zum gemeinsamen
 * Vorgaenger zurueckgehen kann.
 *
 * UMBAU. Passt der naechste Header des Knotens nicht an die eigene Spitze,
 * sucht der Abgleich im Fenster den letzten gemeinsamen Header, prueft den
 * neuen Zweig und uebernimmt ihn NUR, wenn er mehr Arbeit hat. Reicht das
 * Fenster nicht, beginnt er neu ab dem Anker - und vergleicht wieder die
 * Arbeit (beide zaehlen ab demselben Anker).
 *
 * Der Knoten muss nichts davon richtig machen: Was nicht passt, wird nicht
 * uebernommen. Er kann nur verschweigen - dagegen hilft die Frische-Regel
 * in [Pruefung] (die Spitze darf nicht zu alt sein).
 *
 * Blockiert (Netz): nur auf einem Hintergrund-Dispatcher aufrufen.
 */
class Kopfabgleich(
    private val transport: Spiegel.Transport,
    /** https-Adresse des Knotens, etwa aus [Spiegel.knotenAdresse]. */
    private val knoten: () -> String,
    private val ablage: Ablage,
    private val anker: Anker = Anker.MAINNET,
    private val netz: KopfNetz = KopfNetz.MAINNET,
) {
    companion object {
        const val FENSTER = 200
        const val JE_ABRUF = 2000
        /** Hoechstens so viele Abrufe je Abgleich - danach beim naechsten Mal weiter. */
        const val MAX_RUNDEN = 20
        private const val FORMAT = "yskar-kopfstand-1"
    }

    /** Wo der Stand zwischen zwei Starts liegt (App: eine Datei im privaten Speicher). */
    interface Ablage {
        fun lesen(): String?
        fun schreiben(text: String)
    }

    sealed class Ergebnis {
        /** [umgebaut]: die Kette wurde auf einen anderen Zweig umgestellt. */
        data class Ok(val stand: KopfStand, val umgebaut: Boolean) : Ergebnis()
        /** [stand]: was bis dahin sicher geprueft ist (kann null sein, wenn nicht einmal der Anker steht). */
        data class Fehler(val grund: String, val stand: KopfStand?) : Ergebnis()
    }

    class AbrufFehler(val grund: String) : Exception(grund)

    private var gemerkt: KopfStand? = null

    /** Den Stand ohne Netz: was zuletzt geprueft und abgelegt wurde. */
    fun letzterStand(): KopfStand? = gemerkt ?: laden()?.also { gemerkt = it }

    fun abgleichen(jetzt: Long): Ergebnis {
        var stand = letzterStand()
        var umgebaut = false
        try {
            if (stand == null) {
                stand = ankerHolen()
                gemerkt = stand
                speichern(stand)
            }
            for (runde in 0 until MAX_RUNDEN) {
                val antwort = koepfe(stand!!.tip.height + 1, JE_ABRUF)
                if (antwort.headers.isEmpty()) {
                    // Gleich hoch, aber ein anderer Hash an der Spitze: Umbau ohne Zuwachs.
                    if (antwort.tip == stand.tip.height && !antwort.tipHash.contentEquals(stand.tipHash)) {
                        val neu = umbauen(stand, jetzt) ?: break
                        stand = neu
                        umgebaut = true
                        continue
                    }
                    break
                }
                val (neu, index, fehler) = Kopfkette.kettePruefen(stand, antwort.headers, jetzt, netz, FENSTER)
                if (fehler == null) {
                    stand = neu
                    if (antwort.headers.size < JE_ABRUF) break
                    continue
                }
                if (index == 0 && fehler.grund == "prev_hash") {
                    val umbau = umbauen(stand, jetzt)
                    if (umbau == null) return beenden(stand, Ergebnis.Fehler("umbau_weniger_arbeit", stand))
                    stand = umbau
                    umgebaut = true
                    continue
                }
                // Der Knoten lieferte einen Header, der die Regeln verletzt.
                // Was davor lag, ist geprueft und bleibt.
                return beenden(neu, Ergebnis.Fehler("kopf_ungueltig:${fehler.grund}", neu))
            }
            return beenden(stand!!, Ergebnis.Ok(stand, umgebaut))
        } catch (e: AbrufFehler) {
            return beenden(stand, Ergebnis.Fehler(e.grund, stand))
        } catch (e: NetzFehler) {
            return beenden(stand, Ergebnis.Fehler(if (e.ursache == NetzFehler.Ursache.OFFLINE) "offline" else "antwort", stand))
        }
    }

    private fun beenden(stand: KopfStand?, e: Ergebnis): Ergebnis {
        if (stand != null) {
            gemerkt = stand
            speichern(stand)
        }
        return e
    }

    // ------------------------------------------------------------ Anker

    private fun ankerHolen(): KopfStand {
        val n = Kopfkette.ankerLaenge(netz)
        val von = maxOf(0L, anker.hoehe - n + 1)
        val antwort = koepfe(von, (anker.hoehe - von + 1).toInt())
        val (stand, grund) = Kopfkette.ankerPruefen(antwort.headers, anker.hash, netz)
        return stand ?: throw AbrufFehler("anker:$grund")
    }

    // ------------------------------------------------------------ Umbau

    /**
     * Gemeinsamen Vorgaenger im Fenster suchen, neuen Zweig pruefen, nur
     * mit mehr Arbeit uebernehmen. Null: neuer Zweig hat nicht mehr Arbeit.
     */
    private fun umbauen(alt: KopfStand, jetzt: Long): KopfStand? {
        val n = Kopfkette.ankerLaenge(netz)
        val erste = alt.koepfe.first().height
        // Ab hier blieben nach dem Zuruecksetzen noch mindestens n Header.
        val von = if (erste == 0L) 0L else erste + n - 1
        val antwort = koepfe(von, JE_ABRUF)
        var gemeinsam = -1L
        for ((i, roh) in antwort.headers.withIndex()) {
            val hoehe = von + i
            val eigen = Kopfkette.kopfAuf(alt, hoehe) ?: break
            val fremd = try { Kopfkette.lies(roh) } catch (e: RuntimeException) { break }
            if (!fremd.hash.contentEquals(eigen.hash)) break
            gemeinsam = hoehe
        }
        val kandidat: KopfStand = if (gemeinsam < 0) {
            // Zu tief fuer das Fenster: neu ab dem Anker.
            val frisch = ankerHolen()
            kettePruefenGanz(frisch, jetzt) ?: return null
        } else {
            val basis = Kopfkette.zurueckBis(alt, gemeinsam, netz) ?: return null
            val rest = antwort.headers.drop((gemeinsam - von + 1).toInt())
            val (neu, _, fehler) = Kopfkette.kettePruefen(basis, rest, jetzt, netz, FENSTER)
            if (fehler != null) return null
            // Der Abruf reichte vielleicht nicht bis zur Spitze.
            if (rest.size + (gemeinsam - von + 1) >= JE_ABRUF) kettePruefenGanz(neu, jetzt) ?: return null else neu
        }
        return if (kandidat.arbeitSeitAnker > alt.arbeitSeitAnker) kandidat else null
    }

    /** Vom Stand aus alles bis zur Spitze des Knotens pruefen; null bei einem Regelverstoss. */
    private fun kettePruefenGanz(start: KopfStand, jetzt: Long): KopfStand? {
        var s = start
        for (runde in 0 until MAX_RUNDEN) {
            val a = koepfe(s.tip.height + 1, JE_ABRUF)
            if (a.headers.isEmpty()) return s
            val (neu, _, fehler) = Kopfkette.kettePruefen(s, a.headers, jetzt, netz, FENSTER)
            if (fehler != null) return null
            s = neu
            if (a.headers.size < JE_ABRUF) return s
        }
        return s
    }

    // ------------------------------------------------------------ Netz

    private class Koepfe(val tip: Long, val tipHash: ByteArray, val headers: List<ByteArray>)

    private fun koepfe(von: Long, anzahl: Int): Koepfe {
        val url = knoten().trimEnd('/') + "/api/v2/headers?from=$von&count=$anzahl"
        val a = transport.anfrage("GET", url)
        if (a.status == 404) throw AbrufFehler("knoten_ohne_headers")
        if (a.status !in 200..299) throw AbrufFehler("http_${a.status}")
        val j = try { JsonBaum.lies(a.text) as? Map<*, *> } catch (e: RuntimeException) { null }
            ?: throw AbrufFehler("json")
        if (j["format"] != "yskar-headers-1") throw AbrufFehler("format")
        val tip = (j["tip"] as? Number)?.toLong() ?: throw AbrufFehler("json")
        val tipHash = (j["tipHash"] as? String)?.let { runCatching { Hex.fromHex(it) }.getOrNull() } ?: throw AbrufFehler("json")
        val liste = j["headers"] as? List<*> ?: throw AbrufFehler("json")
        if (liste.size > anzahl) throw AbrufFehler("zu_viele")
        val roh = liste.map { s ->
            val h = (s as? String)?.let { runCatching { Hex.fromHex(it) }.getOrNull() } ?: throw AbrufFehler("json")
            if (h.size != Kopfkette.HEADER_BYTES) throw AbrufFehler("json")
            h
        }
        return Koepfe(tip, tipHash, roh)
    }

    // ------------------------------------------------------------ Ablage

    private fun speichern(s: KopfStand) {
        val b = StringBuilder()
        b.append(FORMAT).append('\n')
        b.append(anker.hoehe).append(' ').append(Hex.toHex(anker.hash)).append('\n')
        b.append(s.arbeitSeitAnker.toString()).append('\n')
        for (k in s.koepfe) b.append(Hex.toHex(k.roh)).append('\n')
        runCatching { ablage.schreiben(b.toString()) }
    }

    /** Abgelegten Stand lesen. Gehoert er zu einem anderen Anker oder ist er kaputt: null (neu ab Anker). */
    private fun laden(): KopfStand? = runCatching {
        val zeilen = (ablage.lesen() ?: return null).lines().filter { it.isNotBlank() }
        if (zeilen.size < 4 || zeilen[0] != FORMAT) return null
        val (h, hash) = zeilen[1].split(' ')
        if (h.toLong() != anker.hoehe || hash != Hex.toHex(anker.hash)) return null
        val arbeit = BigInteger(zeilen[2])
        val koepfe = zeilen.drop(3).map { Kopfkette.lies(Hex.fromHex(it)) }
        for (i in 1 until koepfe.size) {
            if (koepfe[i].height != koepfe[i - 1].height + 1 || !koepfe[i].prevHash.contentEquals(koepfe[i - 1].hash)) return null
        }
        if (koepfe.size < Kopfkette.ankerLaenge(netz) || koepfe.last().height < anker.hoehe || arbeit.signum() < 0) return null
        KopfStand(koepfe, koepfe.last().hash, arbeit)
    }.getOrNull()
}
