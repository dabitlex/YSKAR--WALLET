package com.yskar.wallet.netz

import java.io.File

/**
 * [Kopfabgleich.Ablage] als Datei. Geschrieben wird erst in eine
 * Nebendatei, die dann umbenannt wird - ein Absturz mitten im Schreiben
 * hinterlaesst die alte Fassung, keine halbe. Eine kaputte Datei waere
 * ohnehin harmlos: Der Abgleich beginnt dann neu am Anker.
 */
class DateiAblage(private val datei: File) : Kopfabgleich.Ablage {
    override fun lesen(): String? = if (datei.isFile) datei.readText(Charsets.US_ASCII) else null

    override fun schreiben(text: String) {
        val neu = File(datei.parentFile, datei.name + ".neu")
        neu.writeText(text, Charsets.US_ASCII)
        if (!neu.renameTo(datei)) {
            datei.delete()
            neu.renameTo(datei)
        }
    }
}
