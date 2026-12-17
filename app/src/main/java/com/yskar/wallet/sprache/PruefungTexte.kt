package com.yskar.wallet.sprache

/**
 * Texte: die Plakette an der Guthabenkarte (SPV - Guthaben selbst geprueft).
 *
 * Bewiesen wird das bestaetigte Guthaben im Block, nicht was gerade wartet.
 */
interface PruefungTexte {
    /** Kurz, auf der Plakette: "Geprueft · Block 13.782". */
    fun geprueft(block: String): String
    val abweichung: String
    val nichtGeprueft: String
    val prueft: String

    // Die Erklaerung beim Antippen.
    val titel: String
    fun geprueftLang(block: String, zeit: String): String
    fun abweichungLang(block: String, geprueft: String, spiegel: String): String
    val grundOffline: String
    val grundKnotenOhneSpv: String
    val grundNichtAktuell: String
    val grundUngueltig: String
    val grundAntwort: String
    /** Steht unter jeder Erklaerung. */
    val wasHeisstDas: String
    val schliessen: String
}

object PruefungDe : PruefungTexte {
    override fun geprueft(block: String) = "✓ Geprüft · Block $block"
    override val abweichung = "⚠ Abweichung"
    override val nichtGeprueft = "nicht geprüft"
    override val prueft = "prüft …"

    override val titel = "Guthaben selbst geprüft"
    override fun geprueftLang(block: String, zeit: String) =
        "Diese Wallet hat das bestätigte Guthaben selbst nachgerechnet: Jeder Block-Kopf bis Block $block " +
            "ist mit Proof of Work und den Regeln der Kette geprüft, und der Kontobeweis passt zu genau diesem Block ($zeit)."
    override fun abweichungLang(block: String, geprueft: String, spiegel: String) =
        "Der Kontobeweis in Block $block ergibt $geprueft YSR. Der Spiegel nennt $spiegel YSR. " +
            "Das kann kurz nach einem neuen Block vorkommen. Bleibt es, vertraue dem geprüften Wert."
    override val grundOffline = "Der Knoten ist gerade nicht erreichbar."
    override val grundKnotenOhneSpv = "Der Knoten bietet die Prüfung (noch) nicht an."
    override val grundNichtAktuell = "Die neuesten geprüften Blöcke sind über zwei Stunden alt. Vielleicht hält der Knoten neue Blöcke zurück."
    override val grundUngueltig = "Der Knoten lieferte Daten, die die Prüfung nicht bestehen. Sie wurden verworfen."
    override val grundAntwort = "Der Knoten antwortete nicht wie erwartet."
    override val wasHeisstDas =
        "Geprüft wird das bestätigte Guthaben im Block, ohne wartende Zahlungen. Senden bleibt immer möglich."
    override val schliessen = "Schließen"
}

object PruefungEn : PruefungTexte {
    override fun geprueft(block: String) = "✓ Verified · block $block"
    override val abweichung = "⚠ Mismatch"
    override val nichtGeprueft = "not verified"
    override val prueft = "verifying …"

    override val titel = "Balance verified on this device"
    override fun geprueftLang(block: String, zeit: String) =
        "This wallet checked the confirmed balance itself: every block header up to block $block " +
            "passed proof of work and the chain rules, and the account proof matches exactly that block ($zeit)."
    override fun abweichungLang(block: String, geprueft: String, spiegel: String) =
        "The account proof in block $block shows $geprueft YSR. The mirror reports $spiegel YSR. " +
            "This can happen right after a new block. If it persists, trust the verified value."
    override val grundOffline = "The node can't be reached right now."
    override val grundKnotenOhneSpv = "The node doesn't offer verification (yet)."
    override val grundNichtAktuell = "The newest verified blocks are more than two hours old. The node may be holding back new blocks."
    override val grundUngueltig = "The node sent data that failed verification. It was discarded."
    override val grundAntwort = "The node didn't answer as expected."
    override val wasHeisstDas =
        "What's verified is the confirmed balance in the block, without pending payments. Sending always stays possible."
    override val schliessen = "Close"
}
