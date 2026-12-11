package com.mkilany.mg4nav

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Open Charge Map refresh for the charger layer (item 18). The bundled snapshot always stays as
 * the fallback; a good download is written to an override file that Chargers.load prefers.
 * Data: Open Charge Map, CC BY 4.0 (openchargemap.org). build.sh blanks DEFAULT_KEY in the
 * public build, which ships snapshot-only unless the user pastes his own key.
 */
object Ocm {
    /** 1.47: see Traffic.KEY. Personal build only: the public build runs with -PnoKeys=1 and starts empty. */
    val DEFAULT_KEY: String = BuildConfig.OCM_KEY
    private const val URL = "https://api.openchargemap.io/v3/poi/?output=json&countrycode=EG&maxresults=10000&verbose=false&key="

    fun overrideFile(ctx: Context) = File(ctx.filesDir, "chargers_override.json")

    /** Downloads Egypt's stations and writes the override file. Returns "" on success, else an error message. */
    fun refresh(ctx: Context, key: String): String {
        return try {
            val arr = JSONArray(Net.get(URL + key, 30000))
            val out = JSONArray()
            var ccs2 = 0
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ai = o.optJSONObject("AddressInfo") ?: continue
                val lat = ai.optDouble("Latitude", 0.0); val lon = ai.optDouble("Longitude", 0.0)
                if (lat < 22.0 || lat > 32.5 || lon < 24.0 || lon > 37.5) continue
                val conns = JSONArray()
                val ca = o.optJSONArray("Connections")
                if (ca != null) for (j in 0 until ca.length()) {
                    val c = ca.optJSONObject(j) ?: continue
                    val tid = c.optInt("ConnectionTypeID", 0); if (tid == 0) continue
                    val kw = Math.round(c.optDouble("PowerKW", 0.0)).toInt()
                    var qty = c.optInt("Quantity", 1); if (qty <= 0) qty = 1
                    conns.put(JSONArray().put(tid).put(kw).put(qty))
                    if (tid == 33) ccs2++
                }
                out.put(JSONObject()
                    .put("s", "ocm").put("id", o.optLong("ID")).put("lat", lat).put("lon", lon)
                    .put("t", ai.optString("Title", "")).put("town", ai.optString("Town", ""))
                    .put("c", conns))
            }
            if (out.length() < 200 || ccs2 < 50) return "download looked wrong (" + out.length() + " stations, " + ccs2 + " CCS2); kept the old data"
            overrideFile(ctx).writeText(out.toString())
            ctx.getSharedPreferences("mg4nav", 0).edit()
                .putLong("ocm.last", System.currentTimeMillis()).putInt("ocm.count", out.length()).apply()
            ""
        } catch (e: Exception) { e.message ?: "failed" }
    }
}
