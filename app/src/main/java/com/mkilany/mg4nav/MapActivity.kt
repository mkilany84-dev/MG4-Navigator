package com.mkilany.mg4nav

import java.io.File
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.*

class MapActivity : Activity() {
    private lateinit var mapView: MapView
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var client: SaicMapServiceClient
    private lateinit var feeder: ClusterFeeder

    private lateinit var glyphV: TextView
    private lateinit var distV: TextView
    private lateinit var instrV: TextView
    private lateinit var statsV: TextView
    private lateinit var statusV: TextView
    private lateinit var banner: View
    private lateinit var clusterBtn: Button
    private lateinit var langBtn: Button

    private var styleIdx = 0
    private var ar = false
    private var clusterOn = true
    private var follow = true
    private var navigating = false
    private var route: Route? = null
    private var guidance: Guidance? = null
    private var dest: Pt? = null
    private var lastFix: Pt? = null
    private var lastBearing = 0.0
    private var sim: Simulator? = null
    private var simSpeedUp = 1.0
    private var lastReroute = 0L
    private val logLines = ArrayDeque<String>()
    private var country = Countries.ALL[0]
    private var chargers: List<Charger> = emptyList()

    private var lastLoc: Location? = null
    private var lastLocTime = 0L
    private var fixCount = 0
    private var locStarted = false
    private lateinit var gpsV: TextView
    private val locListener = LocationListener { l: Location ->
        lastLoc = l; lastLocTime = System.currentTimeMillis(); fixCount++
        if (fixCount == 1) { follow = true; map?.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(l.latitude, l.longitude), 15.0)) }
        if (sim == null) onFix(Pt(l.latitude, l.longitude), if (l.hasBearing()) l.bearing.toDouble() else lastBearing)
    }
    private val gpsTicker = object : Runnable {
        override fun run() {
            gpsV.text = gpsState()
            ui.postDelayed(this, 1000)
        }
    }
    private fun gpsState(): String {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            return "GPS: NO LOCATION PERMISSION (tap here to ask again)"
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val l = lastLoc
        if (l == null) {
            val provs = lm.allProviders.joinToString(",") { it + (if (try { lm.isProviderEnabled(it) } catch (_: Throwable) { false }) "" else "(off)") }
            return "GPS: waiting for a fix... providers: " + (if (provs.isEmpty()) "NONE" else provs) + " (tap to restart)"
        }
        val age = (System.currentTimeMillis() - lastLocTime) / 1000
        return String.format(Locale.US, "GPS: %.5f, %.5f  \u00b1%.0f m  %s  %ds ago%s", l.latitude, l.longitude, l.accuracy, l.provider ?: "?", age, if (age > 10) "  (STALE)" else "")
    }

    private fun status(s: String) { ui.post { statusV.text = s } }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = getSharedPreferences("mg4nav", MODE_PRIVATE)
        ar = prefs.getBoolean("ar", false)
        clusterOn = prefs.getBoolean("cluster", true)
        styleIdx = prefs.getInt("style", 0).coerceIn(0, Config.STYLES.size - 1)
        country = Countries.byCode(prefs.getString("country", "eg") ?: "eg")
        chargers = try { Chargers.load(this, country) } catch (e: Exception) { emptyList() }
        MapLibre.getInstance(this)
        if (Build.VERSION.SDK_INT >= 23) {
            // One combined request: two separate requestPermissions() calls cancel each other on some units.
            val need = listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_FINE_LOCATION)
                .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 9)
        }
        try { OfflineMap.start(this) } catch (_: Throwable) {}
        try { OfflineRouting.start(this) } catch (_: Throwable) {}
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder().addInterceptor { ch ->
            ch.proceed(ch.request().newBuilder().header("User-Agent", Config.UA).build())
        }.build())
        client = SaicMapServiceClient(applicationContext) { status(it) }
        feeder = ClusterFeeder(client, prefs)
        if (clusterOn) client.bind()

        val root = FrameLayout(this)
        mapView = MapView(this)
        root.addView(mapView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        mapView.onCreate(b)
        mapView.getMapAsync { m ->
            map = m
            m.uiSettings.isCompassEnabled = true
            m.addOnMapLongClickListener { ll -> confirmDest(Pt(ll.latitude, ll.longitude)); true }
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) follow = false
            }
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(30.0444, 31.2357), 11.0))
            loadStyle()
        }

        // Instruction banner (top left)
        glyphV = TextView(this).apply { textSize = 56f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD }
        distV = TextView(this).apply { textSize = 38f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD }
        instrV = TextView(this).apply { textSize = 22f; setTextColor(Color.WHITE) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(distV); addView(instrV) }
        banner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(0xE6103060.toInt()); setPadding(dp(14), dp(8), dp(18), dp(8))
            addView(glyphV, dp(90), ViewGroup.LayoutParams.WRAP_CONTENT); addView(col)
            visibility = View.GONE
        }
        root.addView(banner, FrameLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { setMargins(dp(12), dp(12), 0, 0) })

        // Bottom stats + status
        statsV = TextView(this).apply { textSize = 22f; setTextColor(Color.WHITE); setBackgroundColor(0xE6103060.toInt()); setPadding(dp(16), dp(8), dp(16), dp(8)); visibility = View.GONE }
        statusV = TextView(this).apply { textSize = 13f; setTextColor(Color.BLACK); setBackgroundColor(0xB3FFFFFF.toInt()); setPadding(dp(8), dp(2), dp(8), dp(2)); maxLines = 2 }
        gpsV = TextView(this).apply { textSize = 13f; setTextColor(Color.WHITE); setBackgroundColor(0xCC333333.toInt()); setPadding(dp(8), dp(2), dp(8), dp(2)); maxLines = 2
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 7)
                else { locStarted = false; requestLocation() }
            } }
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(statsV); addView(gpsV); addView(statusV) }
        root.addView(bottom, FrameLayout.LayoutParams(dp(640), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(12), 0, 0, dp(8)) })

        // Buttons (right)
        fun btn(t: String, f: (Button) -> Unit) = Button(this).apply { text = t; textSize = 14f; setOnClickListener { f(this) } }
        clusterBtn = btn("") { toggleCluster() }
        langBtn = btn("") { ar = !ar; prefs.edit().putBoolean("ar", ar).apply(); refreshButtons() }
        val col2 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(btn("Search") { searchDialog() })
            addView(btn("Start (GPS)") { startNav(null) })
            addView(btn("Simulate x1") { startNav(1.0) })
            addView(btn("Simulate x5") { startNav(5.0) })
            addView(btn("Stop") { stopNav(true) })
            addView(btn("Recenter") { follow = true; recenter(true) })
            addView(btn("Map style") { styleIdx = (styleIdx + 1) % Config.STYLES.size; prefs.edit().putInt("style", styleIdx).apply(); loadStyle() })
            addView(btn("Nearest charger") { nearestChargerDialog() })
            addView(btn("Country") { countryDialog() })
            addView(btn("Offline maps") { offlineDialog() })
            addView(clusterBtn)
            addView(langBtn)
            addView(btn("Help") { helpDialog() })
        }
        root.addView(ScrollView(this).apply { addView(col2) }, FrameLayout.LayoutParams(dp(170), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END).apply { setMargins(0, dp(8), dp(8), dp(8)) })
        refreshButtons()
        setContentView(root)
        requestLocation()
        ui.post(gpsTicker)
    }

    private fun refreshButtons() {
        clusterBtn.text = if (clusterOn) "Cluster: ON" else "Cluster: OFF"
        langBtn.text = if (ar) "Language: AR" else "Language: EN"
    }

    private fun toggleCluster() {
        clusterOn = !clusterOn
        prefs.edit().putBoolean("cluster", clusterOn).apply()
        if (clusterOn) { client.bind(); if (navigating) { feeder.begin() } } else { feeder.end() }
        refreshButtons()
    }

    // ---------- map ----------
    private fun loadStyle() {
        val m = map ?: return
        val offlineOk = OfflineMap.server != null
        status(if (offlineOk) "Loading offline map style: ${Config.STYLES[styleIdx].first}" else "Loading online map style: ${Config.STYLES[styleIdx].first} (${OfflineMap.info})")
        val sb = if (offlineOk) Style.Builder().fromJson(OfflineMap.styleJson(this, Config.STYLES[styleIdx].first))
                 else Style.Builder().fromUri(Config.STYLES[styleIdx].second)
        m.setStyle(sb) { s ->
            style = s
            s.addSource(GeoJsonSource("route-src"))
            s.addSource(GeoJsonSource("pos-src"))
            s.addSource(GeoJsonSource("dest-src"))
            s.addSource(GeoJsonSource("chg-src"))
            s.addLayer(CircleLayer("chg-circle", "chg-src").withProperties(
                circleRadius(9f), circleColor(Expression.get("color")), circleStrokeColor(Color.WHITE), circleStrokeWidth(2f)))
            drawChargers()
            s.addLayer(LineLayer("route-casing", "route-src").withProperties(lineColor(Color.parseColor("#0B3D91")), lineWidth(11f), lineCap("round"), lineJoin("round")))
            s.addLayer(LineLayer("route-line", "route-src").withProperties(lineColor(Color.parseColor("#4285F4")), lineWidth(7f), lineCap("round"), lineJoin("round")))
            s.addLayer(CircleLayer("dest-circle", "dest-src").withProperties(circleRadius(10f), circleColor(Color.parseColor("#EA4335")), circleStrokeColor(Color.WHITE), circleStrokeWidth(3f)))
            s.addLayer(CircleLayer("pos-halo", "pos-src").withProperties(circleRadius(18f), circleColor(Color.parseColor("#334285F4"))))
            s.addLayer(CircleLayer("pos-dot", "pos-src").withProperties(circleRadius(9f), circleColor(Color.parseColor("#4285F4")), circleStrokeColor(Color.WHITE), circleStrokeWidth(3f)))
            drawRoute(); drawDest(); lastFix?.let { drawPos(it) }
            status(if (offlineOk) "Map ready (offline tiles)" else "Map ready (online tiles)")
        }
    }

    private fun src(id: String) = style?.getSourceAs<GeoJsonSource>(id)
    private fun drawPos(p: Pt) { src("pos-src")?.setGeoJson(Point.fromLngLat(p.lon, p.lat)) }
    private fun drawChargers() {
        val fs = chargers.filter { it.compatible }.map {
            val f = Feature.fromGeometry(Point.fromLngLat(it.pt.lon, it.pt.lat))
            f.addStringProperty("color", if (it.hasDc) "#E8710A" else "#188038")
            f
        }
        src("chg-src")?.setGeoJson(FeatureCollection.fromFeatures(fs))
    }
    private fun drawDest() {
        val d = dest
        src("dest-src")?.setGeoJson(if (d == null) FeatureCollection.fromFeatures(emptyList<Feature>()) else FeatureCollection.fromFeature(Feature.fromGeometry(Point.fromLngLat(d.lon, d.lat))))
    }
    private fun drawRoute() {
        val r = route
        src("route-src")?.setGeoJson(if (r == null) FeatureCollection.fromFeatures(emptyList<Feature>())
        else FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(r.pts.map { Point.fromLngLat(it.lon, it.lat) }))))
    }

    private fun recenter(animate: Boolean) {
        val m = map ?: return
        val p = lastFix ?: return
        val cp = CameraPosition.Builder().target(LatLng(p.lat, p.lon)).zoom(if (navigating) 17.0 else 15.0)
            .bearing(if (navigating) lastBearing else 0.0).tilt(if (navigating) 50.0 else 0.0).build()
        if (animate) m.animateCamera(CameraUpdateFactory.newCameraPosition(cp), 900) else m.moveCamera(CameraUpdateFactory.newCameraPosition(cp))
    }

    // ---------- location ----------
    private fun requestLocation() {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try {
            try { lm.removeUpdates(locListener) } catch (_: Throwable) {}
            for (prov in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                if (lm.allProviders.contains(prov)) {
                    try { lm.requestLocationUpdates(prov, 1000L, 0f, locListener, Looper.getMainLooper()) } catch (e: Throwable) { status("Location provider $prov failed: ${e.message}") }
                    try { lm.getLastKnownLocation(prov)?.let { if (lastLoc == null) locListener.onLocationChanged(it) } } catch (_: Throwable) {}
                }
            }
            locStarted = true
            status("Location listener started (providers: ${lm.allProviders})")
        } catch (e: SecurityException) { status("Location denied: ${e.message}") }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        if (code == 9) { OfflineRouting.start(this); if (OfflineMap.start(this)) loadStyle() }
        requestLocation()
    }

    private fun onFix(p: Pt, bearing: Double) {
        lastFix = p; lastBearing = bearing
        drawPos(p)
        if (navigating) {
            val g = guidance
            if (g != null) {
                val pr = g.update(p.lat, p.lon)
                showProgress(pr)
                if (pr.arrived) { status("Arrived"); stopNav(true); return }
                if (pr.offRoute) reroute()
            }
        }
        if (follow) recenter(true)
    }

    private fun showProgress(pr: Progress) {
        val r = route ?: return
        val nxt = pr.next ?: r.steps.last()
        banner.visibility = View.VISIBLE
        glyphV.text = Texts.glyph(nxt)
        distV.text = Texts.fmtDist(pr.distToNext, ar)
        instrV.text = Texts.instruction(nxt, ar)
        val eta = SimpleDateFormat("HH:mm", Locale.US).format(Date(System.currentTimeMillis() + (pr.remainingSec * 1000).toLong()))
        statsV.visibility = View.VISIBLE
        statsV.text = Texts.fmtDist(pr.remaining, ar) + "   " + max(1, (pr.remainingSec / 60).roundToInt()) + (if (ar) " د" else " min") + "   ETA " + eta
        if (clusterOn && feeder.active) {
            val road = r.steps.getOrNull(pr.stepIdx + 1)?.name?.takeIf { it.isNotBlank() } ?: r.steps[pr.stepIdx].name
            feeder.update(Texts.icon(nxt), pr.distToNext.toInt(), Texts.instruction(nxt, false).take(60), road,
                pr.remaining.toInt(), max(1, (pr.remainingSec / 60).roundToInt()))
        }
    }

    // ---------- routing ----------
    private fun confirmDest(p: Pt) {
        AlertDialog.Builder(this).setTitle("Navigate to this point?")
            .setMessage(String.format(Locale.US, "%.5f, %.5f", p.lat, p.lon))
            .setPositiveButton("Route") { _, _ -> routeTo(p) }.setNegativeButton("Cancel", null).show()
    }

    private fun routeTo(d: Pt, keepNav: Boolean = false) {
        val from = lastFix ?: Pt(30.0444, 31.2357).also { status("No GPS fix yet: starting from central Cairo (Tahrir). Use Simulate to test.") }
        dest = d; drawDest()
        status("Calculating route...")
        io.execute {
            try {
                Net.preferEnglish = !ar
                val r = Net.route(from, d) { status(it) }
                ui.post {
                    route = r; guidance = Guidance(r); drawRoute()
                    status("Route (${Net.lastRouteSource}): ${Texts.fmtDist(r.distance, false)}, ${(r.duration / 60).roundToInt()} min, ${r.steps.size} steps")
                    if (!keepNav) {
                        val bb = LatLngBounds.Builder()
                        r.pts.forEachIndexed { i, q -> if (i % 10 == 0) bb.include(LatLng(q.lat, q.lon)) }
                        bb.include(LatLng(r.pts.last().lat, r.pts.last().lon))
                        map?.animateCamera(CameraUpdateFactory.newLatLngBounds(bb.build(), dp(80), dp(160), dp(200), dp(120)), 800)
                    }
                }
            } catch (e: Exception) { status("Route failed: ${e.message}") }
        }
    }

    private fun reroute() {
        val now = System.currentTimeMillis()
        val d = dest ?: return
        if (now - lastReroute < 15000) return
        lastReroute = now
        status("Off route, rerouting...")
        routeTo(d, true)
    }

    private fun startNav(simX: Double?) {
        val r = route ?: run { status("Pick a destination first (Search, or long-press the map)"); return }
        navigating = true; follow = true
        guidance = Guidance(r)
        if (clusterOn) { if (!client.isConnected) client.bind(); feeder.begin() }
        ui.removeCallbacks(simTick)
        if (simX != null) {
            sim = Simulator(r, 14.0); simSpeedUp = simX
            onFix(r.pts.first(), Geo.bearing(r.pts[0], r.pts[1]))
            ui.postDelayed(simTick, 1000)
            status("Simulating drive x${simX.toInt()} (parked test, no GPS used)")
        } else {
            sim = null
            lastFix?.let { onFix(it, lastBearing) }
            status("Navigation started with GPS")
        }
    }

    private val simTick = object : Runnable {
        override fun run() {
            val s = sim ?: return
            if (!navigating) return
            val (p, brg, done) = s.step(simSpeedUp)
            onFix(p, brg)
            if (!done && navigating) ui.postDelayed(this, 1000)
        }
    }

    private fun stopNav(clearRoute: Boolean) {
        ui.removeCallbacks(simTick); sim = null
        navigating = false
        feeder.end()
        banner.visibility = View.GONE; statsV.visibility = View.GONE
        if (clearRoute) { route = null; guidance = null; dest = null; drawRoute(); drawDest() }
        recenter(true)
        status("Stopped. Cluster guidance ended.")
    }

    // ---------- search ----------
    private fun searchDialog() {
        val et = EditText(this).apply { hint = "Place, street or address in ${country.name}"; inputType = InputType.TYPE_CLASS_TEXT }
        AlertDialog.Builder(this).setTitle("Search (OpenStreetMap)").setView(et)
            .setPositiveButton("Search") { _, _ ->
                val q = et.text.toString().trim()
                if (q.isEmpty()) return@setPositiveButton
                status("Searching...")
                io.execute {
                    try {
                        val res = Net.search(q, country.code)
                        ui.post {
                            if (res.isEmpty()) status("No results")
                            else AlertDialog.Builder(this).setTitle("Results")
                                .setItems(res.map { it.name.take(90) }.toTypedArray()) { _, i -> routeTo(res[i].pt) }.show()
                        }
                    } catch (e: Exception) { status("Search failed: ${e.message}") }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    // ---------- offline ----------
    private class Area(val name: String, val n: Double, val s: Double, val w: Double, val e: Double)
    private val areas = listOf(
        Area("Cairo centre", 30.10, 29.98, 31.18, 31.32),
        Area("Greater Cairo (low zoom)", 30.25, 29.80, 30.95, 31.65),
        Area("Giza + 6th October", 30.06, 29.90, 30.85, 31.22),
        Area("New Cairo + Nasr City", 30.12, 29.95, 31.28, 31.55),
        Area("Alexandria", 31.30, 31.10, 29.80, 30.05)
    )

    private fun tileX(lon: Double, z: Int) = floor((lon + 180) / 360 * (1 shl z)).toInt()
    private fun tileY(lat: Double, z: Int): Int {
        val r = Math.toRadians(lat)
        return floor((1 - ln(tan(r) + 1 / cos(r)) / Math.PI) / 2 * (1 shl z)).toInt()
    }
    private fun tiles(a: Area, maxZ: Int): Int {
        var t = 0
        for (z in 0..maxZ) t += (tileX(a.e, z) - tileX(a.w, z) + 1) * (tileY(a.s, z) - tileY(a.n, z) + 1)
        return t
    }

    private fun pickMapFile() {
        val i = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("*/*")
        try { startActivityForResult(i, 21) } catch (e: Throwable) { status("No file picker on this unit: ${e.message}. Copy egypt.mbtiles into the MG4Nav folder instead.") }
    }

    override fun onActivityResult(req: Int, res: Int, data: android.content.Intent?) {
        super.onActivityResult(req, res, data)
        val uri = data?.data ?: return
        if (req != 21 || res != Activity.RESULT_OK) return
        Thread {
            try {
                val dir = getExternalFilesDir(null) ?: filesDir
                val dst = File(dir, "egypt.mbtiles")
                var n = 0L
                contentResolver.openInputStream(uri)!!.use { ins -> dst.outputStream().use { o ->
                    val buf = ByteArray(1 shl 20)
                    while (true) { val r = ins.read(buf); if (r < 0) break; o.write(buf, 0, r); n += r; if (n % (16L shl 20) < (1 shl 20)) status("Copying map file: ${n / 1_000_000} MB") }
                } }
                ui.post { OfflineMap.server?.stop(); OfflineMap.server = null; if (OfflineMap.start(this)) loadStyle(); status(OfflineMap.info) }
            } catch (e: Throwable) { status("Copy failed: ${e.message}") }
        }.start()
    }

    private fun offlineDialog() {
        val items = arrayOf("Offline map file: re-scan", "Offline map file: choose file (copies into the app)") + areas.map { "Online download: " + it.name }.toTypedArray() + arrayOf("Delete downloaded online maps")
        AlertDialog.Builder(this).setTitle(OfflineMap.info + "\n" + OfflineRouting.info)
            .setItems(items) { _, i ->
                when (i) {
                    0 -> { OfflineRouting.start(this); if (OfflineMap.start(this)) { loadStyle() }; status(OfflineMap.info + " | " + OfflineRouting.info) }
                    1 -> pickMapFile()
                    items.size - 1 -> deleteOffline()
                    else -> downloadArea(areas[i - 2])
                }
            }.show()
    }

    private fun downloadArea(a: Area) {
        // OpenFreeMap allows offline downloads of at most 3000 tiles / 50 MB each, 4 parallel requests.
        var z = 14
        while (z > 8 && tiles(a, z) > 2900) z--
        val count = tiles(a, z)
        val bounds = LatLngBounds.Builder().include(LatLng(a.n, a.e)).include(LatLng(a.s, a.w)).build()
        val def = OfflineTilePyramidRegionDefinition(Config.STYLES[styleIdx].second, bounds, 0.0, z.toDouble(), resources.displayMetrics.density)
        val meta = "${a.name} (${Config.STYLES[styleIdx].first}) z0-$z".toByteArray()
        status("Downloading ${a.name} up to zoom $z (~$count tiles)")
        OfflineManager.getInstance(this).createOfflineRegion(def, meta, object : OfflineManager.CreateOfflineRegionCallback {
            override fun onCreate(region: OfflineRegion) {
                region.setObserver(object : OfflineRegion.OfflineRegionObserver {
                    override fun onStatusChanged(st: OfflineRegionStatus) {
                        val pct = if (st.requiredResourceCount > 0) 100 * st.completedResourceCount / st.requiredResourceCount else 0
                        status("Offline ${a.name}: $pct% (${st.completedResourceCount}/${st.requiredResourceCount})" + if (st.isComplete) " DONE" else "")
                        if (st.isComplete) region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                    }
                    override fun onError(e: OfflineRegionError) { status("Offline error: ${e.reason} ${e.message}") }
                    override fun mapboxTileCountLimitExceeded(limit: Long) { status("Tile limit exceeded: $limit") }
                })
                region.setDownloadState(OfflineRegion.STATE_ACTIVE)
            }
            override fun onError(error: String) { status("Offline create failed: $error") }
        })
    }

    private fun deleteOffline() {
        OfflineManager.getInstance(this).listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(regions: Array<OfflineRegion>?) {
                val rs = regions ?: emptyArray()
                rs.forEach { it.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                    override fun onDelete() {}
                    override fun onError(error: String) { status("Delete failed: $error") }
                }) }
                status("Deleted ${rs.size} offline region(s)")
            }
            override fun onError(error: String) { status("List failed: $error") }
        })
    }

    private fun nearestChargerDialog() {
        if (chargers.isEmpty()) { status("No charger data for ${country.name} yet"); return }
        val from = lastFix ?: run {
            val c = map?.cameraPosition?.target
            if (c != null) { status("No GPS fix: using the map centre"); Pt(c.latitude, c.longitude) } else return
        }
        val list = Chargers.nearest(chargers, from, 6)
        val labels = list.map { (c, d) ->
            val km = String.format(Locale.US, "%.1f km", d / 1000)
            "$km  ${c.title.take(40)}${if (c.town.isNotBlank()) ", ${c.town}" else ""}\n${c.describe()}${if (c.source == "osm") " (OSM)" else ""}"
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Nearest chargers (straight line, Type 2 / CCS2)")
            .setItems(labels) { _, i -> routeTo(list[i].first.pt) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun countryDialog() {
        val names = Countries.ALL.map { it.name + if (it.chargerAsset == null) " (no chargers yet)" else "" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Country (search area + charger data)").setItems(names) { _, i ->
            country = Countries.ALL[i]
            prefs.edit().putString("country", country.code).apply()
            chargers = try { Chargers.load(this, country) } catch (e: Exception) { emptyList() }
            drawChargers()
            map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(country.lat, country.lon), country.zoom), 800)
            status("Country: ${country.name}, ${chargers.size} chargers")
        }.show()
    }

    private fun helpDialog() {
        AlertDialog.Builder(this).setTitle("How to test").setMessage(
            "1. Run 'MG4 Cluster Test (M1)' first and note the guide start/finish values that make the cluster react.\n" +
            "2. Here: Search or long-press the map to pick a destination.\n" +
            "3. Parked: press Simulate x1 or x5. Watch the banner and the cluster.\n" +
            "4. On the road: Start (GPS). Passenger sets the route, driver does not touch the screen.\n" +
            "5. Stop ends guidance on the cluster. If the cluster stays stuck: force-stop the app and cycle ignition.\n" +
            "Routing and search still need internet. Map tiles work offline from egypt.mbtiles (see Offline maps).\n" +
            "Map data: OpenStreetMap contributors, OpenFreeMap. Chargers: Open Charge Map (CC BY 4.0, per-POI data providers) and OpenStreetMap. Orange dots = DC fast (CCS2), green = AC (Type 2). Availability is not live."
        ).setPositiveButton("OK", null).show()
    }

    // ---------- lifecycle ----------
    override fun onStart() { super.onStart(); mapView.onStart() }
    override fun onResume() { super.onResume(); mapView.onResume() }
    override fun onPause() { mapView.onPause(); super.onPause() }
    override fun onStop() { mapView.onStop(); super.onStop() }
    override fun onLowMemory() { super.onLowMemory(); mapView.onLowMemory() }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); mapView.onSaveInstanceState(o) }
    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        try { (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(locListener) } catch (_: Exception) {}
        if (client.isConnected) feeder.end()
        client.unbind()
        mapView.onDestroy()
        io.shutdownNow()
        super.onDestroy()
    }
}
