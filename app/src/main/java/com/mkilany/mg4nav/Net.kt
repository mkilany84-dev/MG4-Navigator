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

    data class Suggest(val name: String, val detail: String, val pt: Pt, val distKm: Double)

    private fun distKm(a: Pt, b: Pt): Double {
        val r = 6371.0
        val dLat = Math.toRadians(b.lat - a.lat); val dLon = Math.toRadians(b.lon - a.lon)
        val h = Math.sin(dLat/2)*Math.sin(dLat/2) + Math.cos(Math.toRadians(a.lat))*Math.cos(Math.toRadians(b.lat))*Math.sin(dLon/2)*Math.sin(dLon/2)
        return 2*r*Math.asin(Math.min(1.0, Math.sqrt(h)))
    }

    private val BBOX = mapOf("eg" to "24.6,21.9,37.1,31.7", "sa" to "34.4,16.3,55.7,32.2", "ae" to "51.5,22.5,56.5,26.2",
        "jo" to "34.9,29.1,39.4,33.4", "ly" to "9.3,19.5,25.2,33.3")

    /** Arabic keyboard input: drop diacritics and tatweel, unify alef forms. */
    fun normAr(q: String): String {
        val sb = StringBuilder()
        for (c in q) {
            when {
                c in '\u064B'..'\u065F' || c == '\u0670' || c == '\u0640' -> {}
                c == '\u0623' || c == '\u0625' || c == '\u0622' -> sb.append('\u0627')
                else -> sb.append(c)
            }
        }
        return sb.toString().trim()
    }
    private fun isArabic(q: String) = q.any { it in '\u0600'..'\u06FF' }

    /** Query variants: Arabic names are indexed with the article ("المقطم"), people often type "مقطم". */
    fun variants(q0: String): List<String> {
        val q = normAr(q0)
        val out = LinkedHashSet<String>()
        out.add(q)
        if (isArabic(q)) {
            val words = q.split(" ").filter { it.isNotEmpty() }
            if (words.isNotEmpty() && !words[0].startsWith("\u0627\u0644") && words[0].length >= 2)
                out.add(("\u0627\u0644" + words[0] + " " + words.drop(1).joinToString(" ")).trim())
            if (q.contains('\u0629')) out.add(q.replace('\u0629', '\u0647'))
            if (q.contains('\u0649')) out.add(q.replace('\u0649', '\u064A'))
        }
        return out.toList().take(3)
    }

    private fun photon(q: String, near: Pt?, limit: Int, lang: String, cc: String): List<Suggest> {
        val sb = StringBuilder("https://photon.komoot.io/api/?limit=").append(limit).append("&lang=").append(lang)
            .append("&q=").append(URLEncoder.encode(q, "UTF-8"))
        BBOX[cc]?.let { sb.append("&bbox=").append(it) }
        if (near != null) sb.append("&lat=").append(near.lat).append("&lon=").append(near.lon).append("&location_bias_scale=0.3")
        val o = org.json.JSONObject(get(sb.toString(), 15000))
        val feats = o.optJSONArray("features") ?: return emptyList()
        val out = ArrayList<Suggest>()
        for (i in 0 until feats.length()) {
            val f = feats.getJSONObject(i)
            val p = f.optJSONObject("properties") ?: continue
            var name = p.optString("name")
            if (name.isEmpty()) name = p.optString("street")
            if (name.isEmpty()) continue
            val bits = ArrayList<String>()
            for (k in listOf("street", "district", "city", "state")) {
                val v = p.optString(k)
                if (v.isNotEmpty() && v != name && !bits.contains(v)) bits.add(v)
            }
            val g = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
            val pt = Pt(g.getDouble(1), g.getDouble(0))
            out.add(Suggest(name, bits.joinToString(", "), pt, if (near != null) distKm(near, pt) else 0.0))
        }
        return out
    }

    private fun nominatimSuggest(q: String, near: Pt?, cc: String): List<Suggest> {
        val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=8&countrycodes=$cc&accept-language=ar,en&q=" + URLEncoder.encode(q, "UTF-8")
        val arr = org.json.JSONArray(get(url, 15000))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            val parts = o.optString("display_name").split(",").map { x -> x.trim() }
            val pt = Pt(o.getDouble("lat"), o.getDouble("lon"))
            Suggest(parts.firstOrNull() ?: "?", parts.drop(1).take(3).joinToString(", "), pt, if (near != null) distKm(near, pt) else 0.0)
        }
    }

    /** Type-ahead place suggestions. Photon with query variants (Arabic article, diacritics) limited to the country box,
     *  then Nominatim if nothing came back. Throws when every request failed (no internet) so the UI can say so. */
    fun suggest(q: String, near: Pt?, limit: Int = 8, cc: String = "eg"): List<Suggest> {
        val vs = variants(q)
        val ar = isArabic(vs[0])
        val resDef = java.util.Collections.synchronizedList(ArrayList<Suggest>())
        val resEn = java.util.Collections.synchronizedList(ArrayList<Suggest>())
        val errs = java.util.Collections.synchronizedList(ArrayList<String>())
        // "default" returns the local (Arabic) names; "en" helps Latin-letter queries find places that only have English tags.
        val jobs = ArrayList<Pair<String, String>>()
        for (v in vs) { jobs.add(v to "default"); if (!ar) jobs.add(v to "en") }
        val ths = jobs.take(4).map { (v, lang) -> Thread {
            try { (if (lang == "default") resDef else resEn).addAll(photon(v, near, limit, lang, cc)) } catch (e: Throwable) { errs.add(e.message ?: e.javaClass.simpleName) }
        }.also { it.start() } }
        ths.forEach { try { it.join(18000) } catch (_: Throwable) {} }
        val all = ArrayList<Suggest>(resDef); all.addAll(resEn)
        if (all.isEmpty()) {
            try { all.addAll(nominatimSuggest(vs.last(), near, cc)) } catch (e: Throwable) { errs.add(e.message ?: e.javaClass.simpleName) }
        }
        if (all.isEmpty() && errs.isNotEmpty()) throw RuntimeException(errs.first())
        val seen = HashSet<String>()
        val dedup = all.filter { seen.add(String.format(java.util.Locale.US, "%.4f,%.4f", it.pt.lat, it.pt.lon)) }
        return dedup.sortedBy { it.distKm }.take(limit)
    }
}
