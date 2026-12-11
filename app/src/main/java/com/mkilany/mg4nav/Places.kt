package com.mkilany.mg4nav

import android.content.Context
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 1.44: TomTom Places as the ONLINE search source, beside the offline index.
 *
 * Why: the offline index is OpenStreetMap and its business listings in Egypt are thin, so a shop that was never mapped
 * cannot be found by any ranking. TomTom has commercial listings. The owner approved this on 2026-12-08.
 *
 * Terms kept: this is a live lookup. Nothing is cached, stored or written anywhere, no result is folded into the offline
 * index, and the whole thing is skipped when there is no hotspot or no key. TomTom allows caching only as its own cache
 * headers permit and never to build a local database (their terms 11.4), so the app keeps no copy at all.
 *
 * Free tier: 5,000 place searches a month on this endpoint. When TomTom answers 403 or 429 the quota is gone: the app
 * stops asking for six hours, says so once, and search carries on with the offline index and the OSM fallbacks.
 */
object Places {
    private const val HOST = "api.tomtom.com"
    private const val DEAD_MS = 6 * 60 * 60 * 1000L
    @Volatile private var app: Context? = null
    @Volatile private var deadUntil = 0L
    /** One line for the UI when the quota runs out. Cleared by a successful search. */
    @Volatile var lastNote: String = ""

    fun init(ctx: Context) { app = ctx.applicationContext }

    /** The one place the TomTom key is read: a key typed into Settings wins over the built-in personal one. */
    fun key(): String {
        val own = try {
            app?.getSharedPreferences("mg4nav", Context.MODE_PRIVATE)?.getString("tt.key", "").orEmpty()
        } catch (_: Throwable) { "" }
        if (own.isNotBlank()) return own.trim()
        return if (BuildVariant.PUBLIC) "" else Traffic.KEY
    }

    fun available(): Boolean = key().isNotEmpty() && System.currentTimeMillis() >= deadUntil

    fun statusLine(): String = when {
        key().isEmpty() -> "off, no key"
        System.currentTimeMillis() < deadUntil ->
            "limit reached, paused until " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(deadUntil))
        else -> "on"
    }

    fun search(q: String, near: Pt?, cc: String, limit: Int, ar: Boolean): List<Net.Suggest> {
        val k = key()
        if (k.isEmpty() || System.currentTimeMillis() < deadUntil) return emptyList()
        val enc = URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        val sb = StringBuilder("https://").append(HOST).append("/search/2/search/").append(enc)
            .append(".json?key=").append(k)
            .append("&limit=").append(limit.coerceIn(1, 10))
            .append("&idxSet=POI&countrySet=").append(cc.uppercase())
            .append("&language=").append(if (ar) "ar" else "en-GB")
        if (near != null) sb.append("&lat=").append(near.lat).append("&lon=").append(near.lon)
        val body = try {
            Net.get(sb.toString(), 9000)
        } catch (e: Throwable) {
            val m = e.message ?: ""
            if (m.contains("HTTP 403") || m.contains("HTTP 429")) {
                deadUntil = System.currentTimeMillis() + DEAD_MS
                lastNote = "TomTom limit reached: search uses the offline map and OSM until it resets"
            }
            throw e
        }
        val out = ArrayList<Net.Suggest>()
        val arr = try { JSONObject(body).optJSONArray("results") } catch (_: Throwable) { null } ?: return emptyList()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val pos = r.optJSONObject("position") ?: continue
            val lat = pos.optDouble("lat", Double.NaN)
            val lon = pos.optDouble("lon", Double.NaN)
            if (lat.isNaN() || lon.isNaN()) continue
            val addr = r.optJSONObject("address")?.optString("freeformAddress").orEmpty()
            val name = r.optJSONObject("poi")?.optString("name").orEmpty().ifBlank { addr }
            if (name.isBlank()) continue
            val p = Pt(lat, lon)
            out.add(Net.Suggest(name, addr, p, if (near != null) distKm(near, p) else 0.0, "TomTom"))
        }
        lastNote = ""
        return out.sortedBy { it.distKm }.take(limit)
    }

    private fun distKm(a: Pt, b: Pt): Double {
        val r = 6371.0
        val dLat = Math.toRadians(b.lat - a.lat); val dLon = Math.toRadians(b.lon - a.lon)
        val h = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(a.lat)) * Math.cos(Math.toRadians(b.lat)) * Math.sin(dLon / 2) * Math.sin(dLon / 2)
        return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(h)))
    }
}
