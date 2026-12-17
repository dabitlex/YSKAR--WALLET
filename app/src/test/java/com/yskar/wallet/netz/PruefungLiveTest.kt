package com.yskar.wallet.netz

import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SPV gegen den ECHTEN Knoten - nur auf Wunsch:
 *   YSKAR_SPV_LIVE=ysr1...  ./gradlew testDebugUnitTest --tests '*PruefungLiveTest*'
 * Liest nur (Header und Kontobeweis einer oeffentlichen Adresse).
 */
class PruefungLiveTest {
    @Test
    fun liveGegenPool() {
        val adresse = System.getenv("YSKAR_SPV_LIVE")
        assumeTrue("YSKAR_SPV_LIVE nicht gesetzt", !adresse.isNullOrBlank())
        val spiegel = spiegelMainnet()
        val transport = HttpTransport()
        val datei = java.io.File.createTempFile("spv-koepfe", ".txt").also { it.delete() }
        val abgleich = Kopfabgleich(transport, { spiegel.knotenAdresse() }, DateiAblage(datei))
        val p = Pruefung(transport, { spiegel.knotenAdresse() }, abgleich)
        val k = spiegel.konto(adresse!!)

        val t0 = System.nanoTime()
        val b1 = p.pruefe(adresse, k.guthaben)
        val ms1 = (System.nanoTime() - t0) / 1_000_000
        println("knoten=${spiegel.knotenAdresse()} spiegelGuthaben=${k.guthaben}")
        println("erste Pruefung ($ms1 ms): $b1")
        println("ablage ${datei.length()} Bytes")

        // Zweiter Lauf: aus der Ablage, nur neue Header.
        val p2 = Pruefung(transport, { spiegel.knotenAdresse() }, Kopfabgleich(transport, { spiegel.knotenAdresse() }, DateiAblage(datei)))
        val t1 = System.nanoTime()
        val b2 = p2.pruefe(adresse, k.guthaben)
        println("zweite Pruefung (${(System.nanoTime() - t1) / 1_000_000} ms): $b2")
        datei.delete()
        assertTrue(b1.toString(), b1 is Pruefung.Befund.Geprueft || b1 is Pruefung.Befund.Abweichung)
        assertTrue(b2.toString(), b2 is Pruefung.Befund.Geprueft || b2 is Pruefung.Befund.Abweichung)
    }
}
