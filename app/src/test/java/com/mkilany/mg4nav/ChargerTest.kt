package com.mkilany.mg4nav
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
class ChargerTest {
    @Test fun assetParsesAndNearestWorks() {
        val txt = java.io.File("src/main/assets/chargers_eg.json").readText()
        val arr = JSONArray(txt)
        assertTrue(arr.length() > 400)
        val list = (0 until arr.length()).map { val o = arr.getJSONObject(it); val ca = o.getJSONArray("c")
            Charger(o.getString("s"), o.getLong("id"), Pt(o.getDouble("lat"), o.getDouble("lon")), o.optString("t"), o.optString("town"),
                (0 until ca.length()).map { i -> val x = ca.getJSONArray(i); intArrayOf(x.getInt(0), x.getInt(1), x.getInt(2)) }) }
        val near = Chargers.nearest(list, Pt(30.0444, 31.2357), 5)
        near.forEach { println("NEAR ${(it.second/1000).toInt()} km ${it.first.title} ${it.first.describe()}") }
        assertEquals(5, near.size); assertTrue(near[0].second < 15000)
        println("compatible=${list.count { it.compatible }} dc=${list.count { it.hasDc }}")
    }
}
