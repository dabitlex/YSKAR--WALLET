package com.yskar.wallet.sprache

/**
 * Texte: Einstellung "Eigener Knoten".
 */
interface KnotenTexte {
    val titel: String
    /** In der Zeile der Einstellungen, solange kein eigener Knoten gilt. */
    val standard: String
    val erklaerung: String
    val platzhalter: String
    val speichern: String
    val prueft: String
    val standardVerwenden: String
    val gespeichert: String
    val zurueckgesetzt: String
    val fehlerFormat: String
    val fehlerHttpNurPrivat: String
    val fehlerNichtErreichbar: String
    val fehlerKeinSpv: String
    val fehlerAndereKette: String
    val fussnote: String
}

object KnotenDe : KnotenTexte {
    override val titel = "Eigener Knoten"
    override val standard = "Standard (pool.yskar.app)"
    override val erklaerung =
        "Mit deinem eigenen Full Node musst du niemandem vertrauen: Die Wallet prüft ihr Guthaben bei ihm und sendet über ihn."
    override val platzhalter = "https://… oder http://192.168.…"
    override val speichern = "Prüfen und speichern"
    override val prueft = "Prüft …"
    override val standardVerwenden = "Standard verwenden"
    override val gespeichert = "Eigener Knoten gespeichert."
    override val zurueckgesetzt = "Die Wallet nutzt wieder den Standard-Knoten."
    override val fehlerFormat = "Das ist keine Knoten-Adresse. Beispiel: https://knoten.example.org oder http://192.168.1.20:8645"
    override val fehlerHttpNurPrivat =
        "Ohne https nur im eigenen Netz: eine private IP wie 192.168.x.x, 10.x.x.x oder eine VPN-Adresse (Tailscale 100.x.x.x)."
    override val fehlerNichtErreichbar = "Der Knoten antwortet nicht. Stimmen Adresse und Port, und ist das Handy im selben Netz oder VPN?"
    override val fehlerKeinSpv = "Der Knoten antwortet, kennt aber die Prüfung (/api/v2/headers) nicht. Ist er auf dem neuesten Stand?"
    override val fehlerAndereKette = "Der Knoten folgt nicht dem YSKAR-Mainnet: Block 13.700 stimmt nicht mit dem Anker der Wallet überein."
    override val fussnote =
        "Ohne https erlaubt die Wallet nur private Adressen im Heimnetz oder VPN. Ob der Knoten die Wahrheit sagt, prüft sie in jedem Fall selbst. " +
            "Guthaben und Verlauf liest sie weiter vom Spiegel; antwortet der nicht, vom Knoten."
}

object KnotenEn : KnotenTexte {
    override val titel = "Own node"
    override val standard = "Default (pool.yskar.app)"
    override val erklaerung =
        "With your own full node you don't have to trust anyone: the wallet verifies its balance with it and sends through it."
    override val platzhalter = "https://… or http://192.168.…"
    override val speichern = "Check and save"
    override val prueft = "Checking …"
    override val standardVerwenden = "Use default"
    override val gespeichert = "Own node saved."
    override val zurueckgesetzt = "The wallet uses the default node again."
    override val fehlerFormat = "That isn't a node address. Example: https://node.example.org or http://192.168.1.20:8645"
    override val fehlerHttpNurPrivat =
        "Without https only inside your own network: a private IP like 192.168.x.x, 10.x.x.x or a VPN address (Tailscale 100.x.x.x)."
    override val fehlerNichtErreichbar = "The node doesn't answer. Are address and port right, and is the phone on the same network or VPN?"
    override val fehlerKeinSpv = "The node answers but doesn't offer verification (/api/v2/headers). Is it up to date?"
    override val fehlerAndereKette = "The node doesn't follow YSKAR mainnet: block 13,700 doesn't match the wallet's anchor."
    override val fussnote =
        "Without https the wallet only allows private addresses on your home network or VPN. Either way it verifies itself whether the node tells the truth. " +
            "Balance and history are still read from the mirror, or from the node if the mirror does not respond."
}
