package com.yskar.wallet.netz

import org.json.JSONArray
import org.json.JSONObject

/**
 * org.json -> schlichte Kotlin-Werte (Map, List, String, Int/Long/Double,
 * Boolean, null). Die Pruefungen in `kern` (Kontobeweis) kennen kein
 * org.json; so laufen sie auf der JVM und auf dem Geraet gleich.
 */
object JsonBaum {
    fun schlicht(x: Any?): Any? = when (x) {
        null, JSONObject.NULL -> null
        is JSONObject -> {
            val m = LinkedHashMap<String, Any?>()
            for (k in x.keys()) m[k] = schlicht(x.get(k))
            m
        }
        is JSONArray -> (0 until x.length()).map { schlicht(x.get(it)) }
        else -> x
    }

    fun lies(text: String): Any? = schlicht(JSONObject(text))
}
