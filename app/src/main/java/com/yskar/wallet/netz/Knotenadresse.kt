package com.yskar.wallet.netz

import java.net.URI

/**
 * Welche Adresse als EIGENER Knoten gilt.
 *
 *  - `https://name[:port]` - ueberall.
 *  - `http://ip[:port]` - NUR mit einer privaten IPv4-Adresse: Heimnetz
 *    (10.x, 172.16-31.x, 192.168.x) und VPN wie Tailscale (100.64-127.x).
 *    Dort verlaesst nichts das eigene Netz bzw. den verschluesselten Tunnel.
 *    Ein NAME mit http ist nie erlaubt: Welche IP dahinter steht, sagt das
 *    DNS - und das kann luegen.
 *
 * Ob der Knoten die Wahrheit sagt, haengt davon nicht ab: Die Wallet prueft
 * jeden Header und jeden Kontobeweis selbst. Die Regel schuetzt, was eine
 * Pruefung nicht schuetzen kann - wer mitliest, welche Adresse man abfragt.
 */
object Knotenadresse {

    sealed class Ergebnis {
        /** [adresse]: aufgeraeumt, ohne Schraegstrich am Ende. */
        data class Ok(val adresse: String) : Ergebnis()
        data class Falsch(val grund: Grund) : Ergebnis()
    }

    enum class Grund {
        /** Kein http(s), Pfad/Abfrage/Benutzer dabei, Port unmoeglich ... */
        FORMAT,
        /** http mit einem Namen oder einer oeffentlichen IP. */
        HTTP_NUR_PRIVAT,
    }

    private val NAME = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$")
    private val IPV4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

    fun pruefe(eingabe: String): Ergebnis {
        val text = eingabe.trim().trimEnd('/')
        if (text.isEmpty() || text.any { it.isWhitespace() }) return Ergebnis.Falsch(Grund.FORMAT)
        val uri = try { URI(text) } catch (e: Exception) { return Ergebnis.Falsch(Grund.FORMAT) }
        val schema = uri.scheme?.lowercase() ?: return Ergebnis.Falsch(Grund.FORMAT)
        val host = uri.host?.lowercase() ?: return Ergebnis.Falsch(Grund.FORMAT)
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return Ergebnis.Falsch(Grund.FORMAT)
        if (!uri.rawPath.isNullOrEmpty()) return Ergebnis.Falsch(Grund.FORMAT)
        if (uri.port != -1 && uri.port !in 1..65535) return Ergebnis.Falsch(Grund.FORMAT)
        val ip = ipv4(host)
        // Sieht aus wie eine IP, ist aber keine gueltige (192.168.001.20, .256): kein Name.
        if (ip == null && (IPV4.matches(host) || !NAME.matches(host))) return Ergebnis.Falsch(Grund.FORMAT)
        when (schema) {
            "https" -> Unit
            "http" -> if (ip == null || !privat(ip)) return Ergebnis.Falsch(Grund.HTTP_NUR_PRIVAT)
            else -> return Ergebnis.Falsch(Grund.FORMAT)
        }
        val port = if (uri.port == -1) "" else ":${uri.port}"
        return Ergebnis.Ok("$schema://$host$port")
    }

    /** Darf der Transport diese URL ohne TLS aufrufen? Nur eine private IPv4. */
    fun klartextErlaubt(schema: String, host: String?): Boolean {
        if (!schema.equals("http", ignoreCase = true) || host == null) return false
        val ip = ipv4(host) ?: return false
        return privat(ip)
    }

    private fun ipv4(host: String): IntArray? {
        val m = IPV4.matchEntire(host) ?: return null
        val teile = m.groupValues.drop(1).map { s ->
            // Fuehrende Nullen sind mehrdeutig (oktal?) - nicht annehmen.
            if (s.length > 1 && s.startsWith("0")) return null
            s.toInt().also { if (it > 255) return null }
        }
        return teile.toIntArray()
    }

    private fun privat(ip: IntArray): Boolean {
        val (a, b) = ip[0] to ip[1]
        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 100 && b in 64..127)   // CGNAT-Bereich: Tailscale, viele WireGuard-Netze
    }
}
