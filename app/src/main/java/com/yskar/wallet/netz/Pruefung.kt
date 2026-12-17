package com.yskar.wallet.netz

import com.yskar.wallet.kern.KopfStand
import com.yskar.wallet.kern.Kontobeweis
import com.yskar.wallet.kern.Kopfkette
import java.math.BigInteger

/**
 * Guthaben selbst pruefen (SPV, Phase 3).
 *
 *  1. Header-Kette abgleichen ([Kopfabgleich]) - jeder Header mit Proof of
 *     Work und den Regeln des Knotens geprueft.
 *  2. Frische: Die Spitze darf nicht aelter als [MAX_ALTER] Sekunden sein.
 *     Sonst koennte ein Knoten neue Bloecke einfach verschweigen.
 *  3. Kontobeweis holen (GET /api/v2/beweis/konto/<adresse>) und gegen den
 *     Header DERSELBEN Hoehe aus der eigenen Kette pruefen ([Kontobeweis]).
 *  4. Mit dem Guthaben des Spiegels vergleichen.
 *
 * Die Pruefung blockiert nie etwas in der App. Sie sagt nur, was sie weiss.
 * Ausstehende Zahlungen gehoeren nicht dazu: Bewiesen wird der Stand im Block.
 *
 * Blockiert (Netz): nur auf einem Hintergrund-Dispatcher aufrufen.
 */
class Pruefung(
    private val transport: Spiegel.Transport,
    private val knoten: () -> String,
    private val abgleich: Kopfabgleich,
    private val uhr: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    companion object {
        /** 2 Stunden: zwoelf Zielzeiten. Langsamer war die Kette bisher nur in Ausnahmen. */
        const val MAX_ALTER = 7_200L
    }

    enum class Grund {
        /** Knoten nicht erreichbar. */
        OFFLINE,
        /** Der Knoten kennt die SPV-Endpunkte (noch) nicht. */
        KNOTEN_OHNE_SPV,
        /** Die geprueften Header sind zu alt - vielleicht verschweigt der Knoten Bloecke. */
        NICHT_AKTUELL,
        /** Der Knoten lieferte etwas, das die Pruefung nicht besteht. */
        UNGUELTIG,
        /** Sonstige Antwort (Last, HTTP-Fehler). */
        ANTWORT,
    }

    sealed class Befund {
        data class Geprueft(val hoehe: Long, val guthaben: BigInteger, val nonce: BigInteger, val blockZeit: Long) : Befund()
        /** Der Beweis ist gueltig, der Spiegel nennt aber ein anderes Guthaben. */
        data class Abweichung(val hoehe: Long, val geprueft: BigInteger, val spiegel: Long) : Befund()
        data class NichtGeprueft(val grund: Grund, val detail: String = "") : Befund()
    }

    fun pruefe(adresse: String, spiegelGuthaben: Long?): Befund {
        var stand = when (val a = abgleich.abgleichen(uhr())) {
            is Kopfabgleich.Ergebnis.Ok -> a.stand
            is Kopfabgleich.Ergebnis.Fehler -> return NichtGeprueft(grundAus(a.grund), a.grund)
        }
        val alter = uhr() - (stand.tip.timestamp ?: 0L)
        if (alter > MAX_ALTER) return NichtGeprueft(Grund.NICHT_AKTUELL, "spitze ${stand.tip.height}, ${alter}s alt")

        val beweis = try {
            beweisHolen(adresse)
        } catch (e: Kopfabgleich.AbrufFehler) {
            return NichtGeprueft(grundAus(e.grund), e.grund)
        } catch (e: NetzFehler) {
            return NichtGeprueft(if (e.offline) Grund.OFFLINE else Grund.ANTWORT, e.message ?: "")
        }
        val hoehe = (beweis["height"] as? Number)?.toLong() ?: return NichtGeprueft(Grund.UNGUELTIG, "hoehe")

        // Der Beweis ist juenger als die eigene Kette: noch einmal abgleichen.
        if (hoehe > stand.tip.height) {
            stand = when (val a = abgleich.abgleichen(uhr())) {
                is Kopfabgleich.Ergebnis.Ok -> a.stand
                is Kopfabgleich.Ergebnis.Fehler -> return NichtGeprueft(grundAus(a.grund), a.grund)
            }
        }
        val kopf = Kopfkette.kopfAuf(stand, hoehe)
            ?: return NichtGeprueft(Grund.UNGUELTIG, "hoehe $hoehe nicht in der eigenen Kette (${fenster(stand)})")

        return when (val r = Kontobeweis.pruefen(beweis, adresse, kopf.hash, hoehe)) {
            is Kontobeweis.Ergebnis.Falsch -> NichtGeprueft(Grund.UNGUELTIG, r.grund)
            is Kontobeweis.Ergebnis.Ok -> {
                val zeit = kopf.timestamp ?: 0L
                if (spiegelGuthaben == null || BigInteger.valueOf(spiegelGuthaben) == r.balance) {
                    Befund.Geprueft(hoehe, r.balance, r.nonce, zeit)
                } else {
                    Befund.Abweichung(hoehe, r.balance, spiegelGuthaben)
                }
            }
        }
    }

    private fun NichtGeprueft(g: Grund, d: String) = Befund.NichtGeprueft(g, d)

    private fun fenster(s: KopfStand) = "${s.koepfe.first().height}..${s.tip.height}"

    private fun beweisHolen(adresse: String): Map<*, *> {
        val url = knoten().trimEnd('/') + "/api/v2/beweis/konto/" + adresse
        val a = transport.anfrage("GET", url)
        if (a.status == 404 && !a.text.contains("yskar-account-proof")) throw Kopfabgleich.AbrufFehler("knoten_ohne_headers")
        if (a.status !in 200..299) throw Kopfabgleich.AbrufFehler("http_${a.status}")
        return (runCatching { JsonBaum.lies(a.text) }.getOrNull() as? Map<*, *>) ?: throw Kopfabgleich.AbrufFehler("json")
    }

    private fun grundAus(g: String): Grund = when {
        g == "offline" -> Grund.OFFLINE
        g == "knoten_ohne_headers" -> Grund.KNOTEN_OHNE_SPV
        g.startsWith("http_") || g == "antwort" -> Grund.ANTWORT
        else -> Grund.UNGUELTIG
    }
}
