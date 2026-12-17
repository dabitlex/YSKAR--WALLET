package com.yskar.wallet.netz

import com.yskar.wallet.kern.Anker
import com.yskar.wallet.kern.Hex
import com.yskar.wallet.kern.Kopfkette

/**
 * Bevor ein eigener Knoten gespeichert wird: Ist die Adresse erlaubt
 * ([Knotenadresse]), antwortet er, kennt er /api/v2/headers - und liefert er
 * auf der Hoehe des Ankers GENAU den Anker? Dann folgt er dem YSKAR-Mainnet
 * und nicht einem Testnetz oder einer anderen Kette.
 *
 * Blockiert (Netz): nur auf einem Hintergrund-Dispatcher aufrufen.
 */
object Knotentest {

    enum class Fehler { FORMAT, HTTP_NUR_PRIVAT, NICHT_ERREICHBAR, KEIN_SPV, ANDERE_KETTE }

    sealed class Ergebnis {
        data class Ok(val adresse: String) : Ergebnis()
        data class Falsch(val fehler: Fehler) : Ergebnis()
    }

    fun pruefen(transport: Spiegel.Transport, eingabe: String, anker: Anker = Anker.MAINNET): Ergebnis {
        val adresse = when (val a = Knotenadresse.pruefe(eingabe)) {
            is Knotenadresse.Ergebnis.Falsch -> return Ergebnis.Falsch(
                if (a.grund == Knotenadresse.Grund.HTTP_NUR_PRIVAT) Fehler.HTTP_NUR_PRIVAT else Fehler.FORMAT,
            )
            is Knotenadresse.Ergebnis.Ok -> a.adresse
        }
        val antwort = try {
            transport.anfrage("GET", "$adresse/api/v2/headers?from=${anker.hoehe}&count=1")
        } catch (e: NetzFehler) {
            return Ergebnis.Falsch(Fehler.NICHT_ERREICHBAR)
        }
        if (antwort.status !in 200..299) return Ergebnis.Falsch(Fehler.KEIN_SPV)
        val j = runCatching { JsonBaum.lies(antwort.text) as? Map<*, *> }.getOrNull()
            ?: return Ergebnis.Falsch(Fehler.KEIN_SPV)
        if (j["format"] != "yskar-headers-1") return Ergebnis.Falsch(Fehler.KEIN_SPV)
        val roh = ((j["headers"] as? List<*>)?.firstOrNull() as? String)
            ?.let { runCatching { Hex.fromHex(it) }.getOrNull() }
            ?: return Ergebnis.Falsch(Fehler.ANDERE_KETTE)
        val kopf = runCatching { Kopfkette.lies(roh) }.getOrNull() ?: return Ergebnis.Falsch(Fehler.ANDERE_KETTE)
        if (kopf.height != anker.hoehe || !kopf.hash.contentEquals(anker.hash)) return Ergebnis.Falsch(Fehler.ANDERE_KETTE)
        return Ergebnis.Ok(adresse)
    }
}
