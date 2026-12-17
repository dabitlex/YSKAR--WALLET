package com.yskar.wallet.netz

import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Konto einer oeffentlichen Adresse ueber das ECHTE Netz - nur auf Wunsch:
 *   YSKAR_KONTO_LIVE=ysr1...  ./gradlew testDebugUnitTest --tests '*KontoAusweichLiveTest*'
 * Liest nur. Fuer eine Adresse, bei der der Spiegel laenger braucht, als die
 * App wartet, muss das Konto trotzdem kommen - dann vom Knoten.
 */
class KontoAusweichLiveTest {
    @Test
    fun kontoKommtAuchWennDerSpiegelZuLangsamIst() {
        val adresse = System.getenv("YSKAR_KONTO_LIVE")
        assumeTrue("YSKAR_KONTO_LIVE nicht gesetzt", !adresse.isNullOrBlank())
        val spiegel = spiegelMainnet()
        val t0 = System.nanoTime()
        val k = spiegel.konto(adresse!!)
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("konto in $ms ms: guthaben=${k.guthaben} nonce=${k.nonce} wartendQuelle=${k.wartendQuelle} " +
            "verlaufBekannt=${k.verlaufBekannt} eintraege=${k.verlauf.size} weiter=${k.verlaufWeiter}")
        assertTrue(k.guthaben > 0)
    }
}
