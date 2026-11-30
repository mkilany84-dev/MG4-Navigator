package com.mkilany.mg4nav

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object Config {
    const val UA = "MG4-Navigator/0.2 (+https://github.com/mkilany84-dev/MG4-Navigator)"
    /** Public OSRM-compatible servers, tried in order. Fair-use only, no SLA. Host your own for daily use. */
    val ROUTERS = listOf(
        "https://routing.openstreetmap.de/routed-car/route/v1/driving/",
        "https://router.project-osrm.org/route/v1/driving/"
    )
    val STYLES = listOf(
        "bright" to "https://tiles.openfreemap.org/styles/bright",
        "liberty" to "https://tiles.openfreemap.org/styles/liberty",
        "positron" to "https://tiles.openfreemap.org/styles/positron"
    )
}

object Net {
    private val http = okhttp3.OkHttpClient.Builder()
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS).readTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build()

    fun get(url: String, timeoutMs: Int = 15000): String {
        val req = okhttp3.Request.Builder().url(url).header("User-Agent", Config.UA).header("Accept", "application/json").build()
        try {
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code} from ${URL(url).host}")
                return r.body!!.string()
            }
        } catch (e: java.io.IOException) {
            throw RuntimeException("${e.javaClass.simpleName}: ${e.message} (${URL(url).host}; device date ${java.util.Date()})", e)
        }
    }

    @Volatile var preferEnglish = false
    @Volatile var lastRouteSource = ""

    fun route(from: Pt, to: Pt, log: (String) -> Unit): Route {
        if (OfflineRouting.router != null) {
            try { val r = OfflineRouting.route(from, to, preferEnglish); lastRouteSource = "offline"; return r }
            catch (e: Throwable) { log("offline routing failed (${e.message}), trying online") }
        }
        lastRouteSource = "online"
        return routeOnline(from, to, log)
    }

    fun routeOnline(from: Pt, to: Pt, log: (String) -> Unit): Route {
        val path = "${from.lon},${from.lat};${to.lon},${to.lat}?overview=full&geometries=geojson&steps=true"
        var last: Exception? = null
        for (base in Config.ROUTERS) {
            try {
                val r = OsrmParser.parse(get(base + path, 20000))
                if (r != null) return r
                log("no route from ${URL(base).host}")
            } catch (e: Exception) { last = e; log("router ${URL(base).host} failed: ${e.message}") }
        }
        throw RuntimeException(last?.message ?: "No route found")
    }

    data class Place(val name: String, val pt: Pt)

    /** Nominatim search limited to Egypt. Policy: max 1 request/s, user initiated only. */
    fun search(q: String, cc: String = "eg"): List<Place> {
        val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=8&countrycodes=$cc&accept-language=en,ar&q=" +
            URLEncoder.encode(q, "UTF-8")
        val arr = JSONArray(get(url))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Place(o.optString("display_name"), Pt(o.getDouble("lat"), o.getDouble("lon")))
        }
    }
}
