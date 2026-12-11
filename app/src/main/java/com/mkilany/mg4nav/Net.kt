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
    private val http: okhttp3.OkHttpClient = Tls.plain()

    // ---------- 1.41: photon circuit breaker, honest failure reasons, real timeouts ----------
    /** Set when photon refused to connect; photon is then skipped for 10 minutes instead of being asked 4 times a keystroke. */
    @Volatile private var photonDeadAt = 0L
    /** Last Nominatim request, so the fallback stays inside the usage policy: one request, at least 1.1 s apart. */
    @Volatile private var lastNominatim = 0L

    /** A search failure the UI can explain. kind: 0 = unreachable, 1 = server refused, 2 = nothing found. */
    class SearchError(val kind: Int, val host: String, val detail: String) : RuntimeException(host + ": " + detail)

    /** Short-timeout clients, so one hung host cannot hold the search for 20 s. */
    private val httpFast: okhttp3.OkHttpClient = http.newBuilder()
        .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS).build()
    private val conscryptFast: okhttp3.OkHttpClient? by lazy {
        Tls.conscrypt?.newBuilder()
            ?.connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            ?.readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)?.build()
    }
    fun init(ctx: android.content.Context) {}

    fun get(url: String, timeoutMs: Int = 15000): String {
        // 1.41: timeoutMs used to be ignored (one client, fixed 15 s connect / 20 s read). Pick the client that fits.
        val fast = timeoutMs <= 10000
        val req = okhttp3.Request.Builder().url(url).header("User-Agent", Config.UA).header("Accept", "application/json").build()
        try {
            try {
                (if (fast) httpFast else http).newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code} from ${URL(url).host}")
                    return r.body!!.string()
                }
            } catch (e: javax.net.ssl.SSLException) {
                val c = (if (fast) (conscryptFast ?: Tls.conscrypt) else Tls.conscrypt) ?: throw e
                c.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code} from ${URL(url).host}")
                    return r.body!!.string()
                }
            }
        } catch (e: java.io.IOException) {
            throw RuntimeException("${e.javaClass.simpleName}: ${e.message} (${URL(url).host}; device date ${java.util.Date()})", e)
        }
    }

    /** Network test for Settings: each host, three ways (normal, TLS 1.2 only, system roots only), with the exact error. */
    fun selfTest(): String {
        val sb = StringBuilder()
        val cc = Tls.conscrypt
        sb.append("Device date: ").append(java.util.Date()).append("\n").append(Tls.conscryptNote).append("\n\n")
        val hosts = listOf("https://routing.openstreetmap.de/", "https://router.project-osrm.org/", "https://nominatim.openstreetmap.org/status", "https://photon.komoot.io/api/?q=cairo&limit=1", "https://tiles.openfreemap.org/styles/bright")
        val clients = listOf("system" to Tls.plain(), "TLS1.2" to Tls.tls12(), "Conscrypt" to (cc ?: Tls.plain()))
        for (h in hosts) {
            sb.append(URL(h).host).append("\n")
            for ((nm, c) in clients) {
                val res = try {
                    c.newCall(okhttp3.Request.Builder().url(h).header("User-Agent", Config.UA).build()).execute().use { r -> "OK " + r.code + " " + (r.handshake?.tlsVersion?.javaName ?: "") }
                } catch (e: Throwable) {
                    var m = e.javaClass.simpleName + ": " + (e.message ?: "").take(90); var c2 = e.cause; var n = 0
                    while (c2 != null && n < 2) { m += " <- " + c2.javaClass.simpleName + ": " + (c2.message ?: "").take(70); c2 = c2.cause; n++ }
                    "FAIL " + m
                }
                sb.append("  ").append(nm).append(": ").append(res).append("\n")
            }
        }
        return sb.toString()
    }

    @Volatile var preferEnglish = false
    @Volatile var lastRouteSource = ""
    /** 1.44: which online source answered the last search: "tomtom", or "" for the OSM paths. */
    @Volatile var lastSuggestSource = ""

    @Volatile var lastOfflineError: String? = null

    fun route(from: Pt, to: Pt, log: (String) -> Unit): Route = routeBoth(from, to, log).first

    /** Best route plus an alternative when one exists (offline graph or the OSRM server). */
    fun routeBoth(from: Pt, to: Pt, log: (String) -> Unit): Pair<Route, Route?> {
        if (OfflineRouting.alive() && OfflineRouting.router != null) {
            try {
                val p = OfflineRouting.routeWithAlt(from, to, preferEnglish)
                lastRouteSource = "offline"; lastOfflineError = null; return p
            } catch (e: Throwable) { lastOfflineError = e.javaClass.simpleName + ": " + e.message; log("offline routing failed (${e.message}), trying online") }
        } else {
            lastOfflineError = "no offline graph loaded: " + OfflineRouting.info
            log(lastOfflineError!!)
        }
        lastRouteSource = "online"
        return routeOnlineBoth(from, to, log)
    }

    fun routeOnline(from: Pt, to: Pt, log: (String) -> Unit): Route = routeOnlineBoth(from, to, log).first

    private fun routeOnlineBoth(from: Pt, to: Pt, log: (String) -> Unit): Pair<Route, Route?> {
        val path = "${from.lon},${from.lat};${to.lon},${to.lat}?overview=full&geometries=geojson&steps=true&alternatives=true"
        var last: Exception? = null
        for (base in Config.ROUTERS) {
            try {
                val rs = OsrmParser.parseAll(get(base + path, 20000))
                if (rs.isNotEmpty()) return rs[0] to rs.getOrNull(1)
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

    data class Suggest(val name: String, val detail: String, val pt: Pt, val distKm: Double, val src: String = "")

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
        // 1.42: people search "مول البستان" while OSM calls it "مركز البستان التجاري". A leading category word is
        // dropped as an extra variant, so the rest of the name can match on its own. It goes last so the online
        // fallback (which uses the last variant) asks the question most likely to hit.
        if (isArabic(q)) {
            val w = q.split(" ").filter { it.isNotEmpty() }
            if (w.size >= 2 && CATEGORY_WORDS.contains(w[0])) {
                val rest = w.drop(1).joinToString(" ").trim()
                if (rest.length >= 3) out.add(rest)
            }
        }
        return out.toList().take(5)
    }

    /** Leading words that name a kind of place rather than the place itself (normalised forms). */
    private val CATEGORY_WORDS = setOf(
        "مول", "مركز", "صيدليه", "صيدلية", "مستشفي", "مستشفى", "بنزين", "محطه", "مطعم", "كافيه", "قهوه",
        "فندق", "سوبر ماركت", "سوبرماركت", "مسجد", "مدرسه", "مدرسة", "جامعه", "جامعة", "بنك", "جيم", "حديقه", "حديقة"
    )

    private fun photon(q: String, near: Pt?, limit: Int, lang: String, cc: String): List<Suggest> {
        val sb = StringBuilder("https://photon.komoot.io/api/?limit=").append(limit).append("&lang=").append(lang)
            .append("&q=").append(URLEncoder.encode(q, "UTF-8"))
        BBOX[cc]?.let { sb.append("&bbox=").append(it) }
        if (near != null) sb.append("&lat=").append(near.lat).append("&lon=").append(near.lon).append("&location_bias_scale=0.3")
        val o = org.json.JSONObject(get(sb.toString(), 8000))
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

    /** Classify a failure so the UI can say something true. 0 = unreachable, 1 = server refused, 2 = nothing found. */
    fun failKind(t: Throwable): Int {
        var c: Throwable? = t; var n = 0
        while (c != null && n < 5) {
            val m = c.message ?: ""
            if (m.startsWith("HTTP 4") || m.startsWith("HTTP 5")) return 1
            if (c is java.net.ConnectException || c is java.net.UnknownHostException || c is java.net.SocketTimeoutException ||
                c is java.net.NoRouteToHostException) return 0
            c = c.cause; n++
        }
        return if ((t.message ?: "").startsWith("HTTP ")) 1 else 0
    }

    private fun hostOf(t: Throwable): String {
        val m = (t.message ?: "") + " " + (t.cause?.message ?: "")
        for (h in listOf("photon.komoot.io", "nominatim.openstreetmap.org", "routing.openstreetmap.de", "router.project-osrm.org", "tiles.openfreemap.org"))
            if (m.contains(h)) return h
        return "search server"
    }

    /** Type-ahead place suggestions. Photon (skipped for 10 minutes once it refuses to connect), then one throttled
     *  Nominatim call. Throws [SearchError] with a kind the UI can explain, instead of whichever thread lost the race. */
    fun suggest(q: String, near: Pt?, limit: Int = 8, cc: String = "eg"): List<Suggest> {
        val vs = variants(q)
        val ar = isArabic(vs[0])
        val resDef = java.util.Collections.synchronizedList(ArrayList<Suggest>())
        val resEn = java.util.Collections.synchronizedList(ArrayList<Suggest>())
        val fails = java.util.Collections.synchronizedList(ArrayList<Throwable>())
        // 1.44: TomTom Places first when a key is present: it has the business listings OSM lacks. A live lookup only,
        // and it steps aside quietly when the quota is gone or there is no hotspot, so the OSM paths below still run.
        if (Places.available()) {
            try {
                val tt = Places.search(q, near, cc, limit, ar)
                if (tt.isNotEmpty()) { lastSuggestSource = "tomtom"; return tt }
            } catch (e: Throwable) { fails.add(e) }
        }
        val photonAlive = System.currentTimeMillis() - photonDeadAt >= 10 * 60_000L
        if (photonAlive) {
            val jobs = ArrayList<Pair<String, String>>()
            for (v in vs) { jobs.add(v to "default"); if (!ar) jobs.add(v to "en") }
            val ths = jobs.take(4).map { (v, lang) -> Thread {
                try { (if (lang == "default") resDef else resEn).addAll(photon(v, near, limit, lang, cc)) }
                catch (e: Throwable) {
                    fails.add(e)
                    if (failKind(e) == 0) photonDeadAt = System.currentTimeMillis()   // refused: stop asking for 10 minutes
                }
            }.also { it.start() } }
            ths.forEach { try { it.join(9000) } catch (_: Throwable) {} }
        }
        val all = ArrayList<Suggest>(resDef); all.addAll(resEn)
        var nomOk = false
        var nomErr: Throwable? = null
        if (all.isEmpty()) {
            val wait = 1100L - (System.currentTimeMillis() - lastNominatim)
            if (wait in 1L..1100L) try { Thread.sleep(wait) } catch (_: Throwable) {}
            lastNominatim = System.currentTimeMillis()
            try { all.addAll(nominatimSuggest(vs.last(), near, cc)); nomOk = true }
            catch (e: Throwable) { nomErr = e; fails.add(e) }
        }
        if (all.isEmpty()) {
            if (nomOk) throw SearchError(2, "nominatim.openstreetmap.org", "no results")   // it answered, and had nothing
            val f = nomErr ?: fails.firstOrNull()
            if (f != null) throw SearchError(failKind(f), hostOf(f), (f.message ?: f.javaClass.simpleName).take(120))
            throw SearchError(2, "search server", "no results")
        }
        val seen = HashSet<String>()
        val dedup = all.filter { seen.add(String.format(java.util.Locale.US, "%.4f,%.4f", it.pt.lat, it.pt.lon)) }
        return dedup.sortedBy { it.distKm }.take(limit)
    }
}
