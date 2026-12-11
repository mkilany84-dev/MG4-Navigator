package com.mkilany.mg4nav

import android.content.Context
import org.json.JSONArray

data class Country(val code: String, val name: String, val lat: Double, val lon: Double, val zoom: Double, val chargerAsset: String?)

object Countries {
    val ALL = listOf(
        Country("eg", "Egypt", 27.0, 30.0, 5.5, "chargers_eg.json"),
        Country("sa", "Saudi Arabia", 24.0, 45.0, 4.5, null),
        Country("ae", "United Arab Emirates", 24.4, 54.4, 7.0, null),
        Country("jo", "Jordan", 31.2, 36.6, 7.0, null),
        Country("ly", "Libya", 27.0, 17.0, 4.5, null)
    )
    fun byCode(c: String) = ALL.firstOrNull { it.code == c } ?: ALL[0]
}

data class Charger(
    val source: String, val id: Long, val pt: Pt, val title: String, val town: String,
    val conns: List<IntArray> // [typeId, kW, quantity]
) {
    /** OCM connection type ids: 25 Type 2 socket, 1036 Type 2 tethered, 33 CCS2 (the MG4 EU plugs). */
    val compatible: Boolean get() = conns.isEmpty() || conns.any { it[0] == 33 || it[0] == 25 || it[0] == 1036 }
    val maxKw: Int get() = conns.filter { it[0] == 33 || it[0] == 25 || it[0] == 1036 }.maxOfOrNull { it[1] } ?: 0
    val hasDc: Boolean get() = conns.any { it[0] == 33 }
    fun describe(): String {
        val names = conns.groupBy { it.first() }.map { (t, l) ->
            val n = when (t) { 33 -> "CCS2"; 25 -> "Type2"; 1036 -> "Type2 cable"; 2 -> "CHAdeMO"; 32 -> "CCS1"; 1 -> "Type1"; 1040 -> "GB/T?"; else -> "?" }
            val kw = l.maxOf { it[1] }
            if (kw > 0) "$n ${kw}kW" else n
        }
        return if (names.isEmpty()) "connectors unknown" else names.joinToString(", ")
    }
}

object Chargers {
    fun load(ctx: Context, c: Country): List<Charger> {
        val asset = c.chargerAsset ?: return emptyList()
        val txt = overrideText(ctx) ?: ctx.assets.open(asset).bufferedReader().use { it.readText() }
        val arr = JSONArray(txt)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            val ca = o.getJSONArray("c")
            Charger(o.getString("s"), o.getLong("id"), Pt(o.getDouble("lat"), o.getDouble("lon")), o.optString("t"), o.optString("town"),
                (0 until ca.length()).map { i -> val x = ca.getJSONArray(i); intArrayOf(x.getInt(0), x.getInt(1), x.getInt(2)) })
        }
    }

    /** Item 18: a downloaded Open Charge Map override wins over the bundled snapshot when it parses and is sane. */
    private fun overrideText(ctx: Context): String? {
        val f = Ocm.overrideFile(ctx)
        if (!f.exists()) return null
        return try {
            val txt = f.readText()
            if (JSONArray(txt).length() >= 50) txt else null
        } catch (e: Exception) { null }
    }

    /** Nearest first by straight-line distance. Compatible plugs only unless [all]. */
    fun nearest(list: List<Charger>, from: Pt, n: Int, all: Boolean = false): List<Pair<Charger, Double>> =
        list.filter { all || it.compatible }.map { it to Geo.dist(from, it.pt) }.sortedBy { it.second }.take(n)
}
