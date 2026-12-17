package com.yskar.wallet.kern

/**
 * Der feste Anker der Header-Kette (SPV, docs/SPV_HEADERS.md im Knoten).
 *
 * Ab hier prueft die Wallet jeden Header selbst. Dem Anker selbst wird ueber
 * seinen Hash vertraut: Die 47 Header davor holt sie vom Knoten, und
 * [Kopfkette.ankerPruefen] verlangt, dass sie lueckenlos verkettet auf genau
 * diesen Hash enden - einen anderen Anker kann ein Knoten nicht unterschieben.
 *
 * Block 13.700 (17.12.2026), Hash gegengeprueft an drei Stellen: eigener
 * Full Node, pool.yskar.app (/api/v2/headers, sha256d selbst gerechnet) und
 * Spiegel/Explorer (yskar.vercel.app /api/v2/blocks). Mit einer neuen
 * App-Fassung darf er nachruecken - immer tief genug (>= 100 Bloecke) und
 * wieder an drei Stellen geprueft.
 */
data class Anker(val hoehe: Long, val hash: ByteArray) {
    companion object {
        val MAINNET = Anker(
            hoehe = 13_700,
            hash = Hex.fromHex("000000000003e6f824f1ec5e226b0b20c399c52e9ff4fa2d9c45b333c407650b"),
        )
    }
}
