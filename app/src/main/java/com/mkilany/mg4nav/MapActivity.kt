package com.mkilany.mg4nav

import java.io.File
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
import org.maplibre.android.maps.MapLibreMapOptions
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
import org.maplibre.android.style.layers.SymbolLayer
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
    @Volatile private var alive = true

    /** Run on the worker thread. Never throws when the activity is already gone. */
    private fun bg(block: () -> Unit) {
        if (!alive) return
        try { io.execute(block) } catch (_: java.util.concurrent.RejectedExecutionException) { }
    }
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var client: SaicMapServiceClient
    private lateinit var feeder: ClusterFeeder

    private lateinit var glyphV: TextView
    private lateinit var distV: TextView
    private lateinit var instrV: TextView
    private lateinit var thenV: TextView
    private lateinit var searchBox: TextView
    private lateinit var speedV: TextView
    private lateinit var etaMin: TextView
    private lateinit var etaSub: TextView
    private lateinit var navBar: View
    private lateinit var confirmBar: View
    private lateinit var confName: TextView
    private lateinit var confSub: TextView
    private lateinit var compassBtn: Button
    private lateinit var ctlCol: LinearLayout
    private lateinit var bottomInfo: LinearLayout
    private lateinit var carArrow: ImageView
    private var chromeHidden = false
    private var styleLoading = false
    private var arrowPx = 96
    private var headingUp = true
    private var pendingName = ""
    private lateinit var etaBar: View
    private lateinit var statusV: TextView
    private lateinit var banner: View
    private lateinit var clusterBtn: Button
    private lateinit var langBtn: Button

    private var styleIdx = 0
    private var styleMode = 0   // 0 auto day/night, 1 day, 2 night, 3 satellite
    private var curStyle = "clean"
    private var nearChg: List<Charger> = emptyList()
    private var gpsTick = 0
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
    private var restoreDest: Pt? = null
    private var resumeAfterRoute = false
    private val logLines = ArrayDeque<String>()
    private var country = Countries.ALL[0]
    private var chargers: List<Charger> = emptyList()

    private var lastLoc: Location? = null
    private var lastLocTime = 0L
    private var fixCount = 0
    private var locStarted = false
    private lateinit var gpsV: TextView
    private val locListener = LocationListener { l: Location ->
        if (!alive || isFinishing) return@LocationListener
        lastLoc = l; lastLocTime = System.currentTimeMillis(); fixCount++
        if (l.hasSpeed()) { val kmh = (l.speed * 3.6f).roundToInt(); speedV.text = kmh.toString() + "\nkm/h"; speedV.visibility = if (kmh >= 3 || navigating) View.VISIBLE else View.GONE }
        if (fixCount == 1) { follow = true; map?.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(l.latitude, l.longitude), 15.0)) }
        if (sim == null) onFix(Pt(l.latitude, l.longitude), if (l.hasBearing()) l.bearing.toDouble() else lastBearing)
    }
    private val gpsTicker = object : Runnable {
        override fun run() {
            gpsV.text = gpsState()
            if (++gpsTick % 30 == 0 && map != null && !styleLoading && styleNameNow() != curStyle) loadStyle()
            ui.postDelayed(this, 1000)
        }
    }
    private fun gpsState(): String {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            return "GPS: NO LOCATION PERMISSION (tap here to ask again)"
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try {
            if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER) && !lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                return "GPS: location is switched OFF on this unit (Settings > Location)"
        } catch (_: Throwable) {}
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
        styleIdx = 2
        headingUp = prefs.getBoolean("headingup", true)
        styleMode = prefs.getInt("stylemode", 0).coerceIn(0, 2)
        country = Countries.byCode(prefs.getString("country", "eg") ?: "eg")
        chargers = try { Chargers.load(this, country) } catch (e: Exception) { emptyList() }
        MapLibre.getInstance(this)
        if (Build.VERSION.SDK_INT >= 23) {
            // One combined request: two separate requestPermissions() calls cancel each other on some units.
            val need = listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_FINE_LOCATION)
                .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 9)
        }
        // Location already granted (e.g. granted by hand in Settings): the permission callback only
        // fires when a request was actually made, so start the listener here.
        if (Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
            ui.post { try { requestLocation() } catch (_: Throwable) {} }
        try { OfflineMap.start(this) } catch (_: Throwable) {}
        try { OfflineRouting.start(this) } catch (_: Throwable) {}
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder().addInterceptor { ch ->
            ch.proceed(ch.request().newBuilder().header("User-Agent", Config.UA).build())
        }.build())
        client = SaicMapServiceClient(applicationContext) { status(it) }
        feeder = ClusterFeeder(client, prefs)
        if (clusterOn) client.bind()

        val root = FrameLayout(this)
        mapView = MapView(this, MapLibreMapOptions.createFromAttributes(this).textureMode(true))
        root.addView(mapView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        mapView.onCreate(b)
        mapView.getMapAsync { m ->
            map = m
            m.uiSettings.isCompassEnabled = true
            m.addOnMapLongClickListener { ll -> confirmDest(Pt(ll.latitude, ll.longitude)); true }
            m.addOnMapClickListener { if (navigating) { showChromeTemporarily(); true } else false }
            m.addOnCameraMoveListener { positionArrow() }
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) follow = false
            }
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(30.0444, 31.2357), 11.0))
            loadStyle()
        }

        // ---- UI sized from real screen pixels (the unit reports a dp density that makes dp tiny) ----
        val sh = resources.displayMetrics.heightPixels
        val sw = resources.displayMetrics.widthPixels
        val u = sh / 720f
        fun px(v: Int) = (v * u).toInt()
        fun rounded(color: Int, r: Int) = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = px(r).toFloat() }
        fun txt(sizePx: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(sizePx).toFloat()); setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        fun pillBtn(t: String, bg: Int, sizePx: Int = 26, f: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(sizePx).toFloat())
            background = rounded(bg, 36); minHeight = 0; minWidth = 0; setPadding(px(6), 0, px(6), 0)
            setOnClickListener { f() }
        }
        fun barParams() = FrameLayout.LayoutParams(minOf(px(1300), sw - px(120)), px(108), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { setMargins(0, 0, 0, px(16)) }
        fun inBar(w: Float = 1f) = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, w).apply { setMargins(px(7), px(10), px(7), px(10)) }

        // Car arrow: a plain Android view on top of the map, so it never flickers like a map symbol.
        arrowPx = px(96)
        carArrow = ImageView(this).apply { setImageBitmap(arrowBitmap()); visibility = View.GONE }
        root.addView(carArrow, FrameLayout.LayoutParams(arrowPx, arrowPx))

        // Search box (top left). Hidden while navigating.
        searchBox = txt(34, 0xFF6B6B6B.toInt()).apply {
            text = "   Where to?"; gravity = Gravity.CENTER_VERTICAL; background = rounded(Color.WHITE, 45)
            elevation = px(6).toFloat(); setOnClickListener { searchDialog() }
        }
        root.addView(searchBox, FrameLayout.LayoutParams(minOf(px(760), sw / 2), px(90), Gravity.TOP or Gravity.START).apply { setMargins(px(24), px(24), 0, 0) })

        // Route banner (top left): next turn, distance, street, then-card.
        glyphV = txt(80, Color.WHITE, true).apply { gravity = Gravity.CENTER }
        distV = txt(60, Color.WHITE, true)
        instrV = txt(28, 0xFFE1F5E8.toInt()).apply { maxLines = 2 }
        thenV = txt(26, 0xFFE1F5E8.toInt())
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(distV); addView(instrV); addView(thenV) }
        banner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; background = rounded(0xFF12804A.toInt(), 36); elevation = px(6).toFloat()
            gravity = Gravity.CENTER_VERTICAL; setPadding(px(18), px(12), px(24), px(12))
            addView(glyphV, px(120), ViewGroup.LayoutParams.WRAP_CONTENT); addView(col)
            visibility = View.GONE
        }
        root.addView(banner, FrameLayout.LayoutParams(minOf(px(800), sw * 6 / 10), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply { setMargins(px(24), px(24), 0, 0) })

        // Speed chip (top right)
        speedV = txt(40, 0xFF222222.toInt(), true).apply {
            gravity = Gravity.CENTER; background = rounded(Color.WHITE, 30); elevation = px(6).toFloat(); visibility = View.GONE
        }
        root.addView(speedV, FrameLayout.LayoutParams(px(150), px(100), Gravity.TOP or Gravity.END).apply { setMargins(0, px(24), px(24), 0) })

        // Status + GPS lines (small, bottom left above the bar)
        statusV = TextView(this).apply { setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(17).toFloat()); setTextColor(Color.BLACK); setBackgroundColor(0xB3FFFFFF.toInt()); setPadding(px(8), px(2), px(8), px(2)); maxLines = 2 }
        gpsV = TextView(this).apply { setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(17).toFloat()); setTextColor(Color.WHITE); setBackgroundColor(0xCC333333.toInt()); setPadding(px(8), px(2), px(8), px(2)); maxLines = 2
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 7)
                else { locStarted = false; requestLocation() }
            } }
        bottomInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(gpsV); addView(statusV) }
        root.addView(bottomInfo, FrameLayout.LayoutParams(px(620), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(px(12), 0, 0, px(136)) })

        fun btn(t: String, f: (Button) -> Unit) = Button(this).apply { text = t; textSize = 14f; setOnClickListener { f(this) } }
        clusterBtn = btn("") { toggleCluster() }
        langBtn = btn("") { ar = !ar; prefs.edit().putBoolean("ar", ar).apply(); refreshButtons() }

        // Right-side map controls: zoom in, zoom out, re-centre
        fun roundBtn(t: String, f: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false; setTextColor(0xFF333333.toInt()); typeface = Typeface.DEFAULT_BOLD
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(40).toFloat()); background = rounded(Color.WHITE, 40)
            elevation = px(5).toFloat(); minHeight = 0; minWidth = 0; setPadding(0, 0, 0, 0); setOnClickListener { f() }
        }
        ctlCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(roundBtn("+") { map?.animateCamera(CameraUpdateFactory.zoomIn()) }, LinearLayout.LayoutParams(px(80), px(80)).apply { setMargins(0, 0, 0, px(14)) })
            addView(roundBtn("\u2212") { map?.animateCamera(CameraUpdateFactory.zoomOut()) }, LinearLayout.LayoutParams(px(80), px(80)).apply { setMargins(0, 0, 0, px(14)) })
            addView(roundBtn("\u25CE") { follow = true; recenter(true) }, LinearLayout.LayoutParams(px(80), px(80)).apply { setMargins(0, 0, 0, px(14)) })
            compassBtn = roundBtn("") { toggleHeading() }
            compassBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(28).toFloat())
            addView(compassBtn, LinearLayout.LayoutParams(px(80), px(80)))
        }
        root.addView(ctlCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply { setMargins(0, 0, px(24), 0) })

        // Bottom bar (idle): five big buttons
        navBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; background = rounded(Color.WHITE, 54); elevation = px(8).toFloat(); gravity = Gravity.CENTER_VERTICAL
            addView(pillBtn("Search", 0xFF1A73E8.toInt()) { searchDialog() }, inBar())
            addView(pillBtn("Where am I", 0xFF34A853.toInt()) { whereAmI() }, inBar())
            addView(pillBtn("Nearest charger", 0xFFE8710A.toInt()) { nearestChargerDialog() }, inBar())
            addView(pillBtn("Saved", 0xFF673AB7.toInt()) { savedDialog() }, inBar())
            addView(pillBtn("More", 0xFF607D8B.toInt()) { moreDialog() }, inBar())
        }
        root.addView(navBar, barParams())

        // ETA strip (navigating): minutes left, km, arrival, plus Overview / Charger / Stop
        etaMin = txt(46, 0xFF12804A.toInt(), true)
        etaSub = txt(25, 0xFF555555.toInt())
        val etaCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(30), px(8), 0, 0); addView(etaMin); addView(etaSub) }
        etaBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; background = rounded(Color.WHITE, 54); elevation = px(8).toFloat(); gravity = Gravity.CENTER_VERTICAL
            addView(etaCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f))
            addView(pillBtn("Overview", 0xFF78909C.toInt()) { showOverview() }, inBar(0.8f))
            addView(pillBtn("Charger", 0xFFE8710A.toInt()) { nearestChargerDialog() }, inBar(0.8f))
            addView(pillBtn("Stop", 0xFFD93025.toInt(), 34) { stopNav(true) }, inBar(0.9f))
            visibility = View.GONE
        }
        root.addView(etaBar, barParams())

        // Confirm card (after picking a place): name, distance and time, big Start
        confName = txt(34, 0xFF222222.toInt(), true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        confSub = txt(26, 0xFF555555.toInt())
        val confCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(30), px(8), px(10), 0); addView(confName); addView(confSub) }
        confirmBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; background = rounded(Color.WHITE, 54); elevation = px(8).toFloat(); gravity = Gravity.CENTER_VERTICAL
            addView(confCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f))
            addView(pillBtn("Charger", 0xFFE8710A.toInt()) { nearestChargerDialog() }, inBar(0.7f))
            addView(pillBtn("Cancel", 0xFF78909C.toInt()) { cancelRoute() }, inBar(0.7f))
            addView(pillBtn("Start", 0xFF12804A.toInt(), 40) { startNav(null) }, inBar(1.1f))
            visibility = View.GONE
        }
        root.addView(confirmBar, barParams())
        refreshCompass()
        // Home button can destroy this activity on the unit: bring an active route back.
        if (prefs.getBoolean("nav.active", false) && System.currentTimeMillis() - prefs.getLong("nav.ts", 0L) < 12L * 3600 * 1000) {
            val la = prefs.getFloat("nav.lat", Float.NaN).toDouble()
            val lo = prefs.getFloat("nav.lon", Float.NaN).toDouble()
            if (!la.isNaN() && !lo.isNaN()) { restoreDest = Pt(la, lo); status("Restoring the active route...") }
        }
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
    /** True when the sun is below about -2 degrees at the car's position (rough civil dusk/dawn). */
    private fun isNightNow(): Boolean {
        val lat = lastFix?.lat ?: 30.04; val lon = lastFix?.lon ?: 31.24
        val c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        val n = c.get(java.util.Calendar.DAY_OF_YEAR)
        val hrs = c.get(java.util.Calendar.HOUR_OF_DAY) + c.get(java.util.Calendar.MINUTE) / 60.0
        val decl = Math.toRadians(23.44 * Math.sin(2 * Math.PI * (284 + n) / 365.0))
        val h = Math.toRadians((hrs + lon / 15.0 - 12.0) * 15.0)
        val la = Math.toRadians(lat)
        val sinAlt = Math.sin(la) * Math.sin(decl) + Math.cos(la) * Math.cos(decl) * Math.cos(h)
        return sinAlt < Math.sin(Math.toRadians(-2.0))
    }
    private fun styleNameNow(): String = when (styleMode) { 1 -> "clean"; 2 -> "clean-night"; else -> if (isNightNow()) "clean-night" else "clean" }

    private fun loadStyle() {
        if (styleLoading) return
        styleLoading = true
        ui.postDelayed({ styleLoading = false }, 9000)
        curStyle = styleNameNow()
        val m = map ?: return
        val offlineOk = OfflineMap.server != null
        status(if (offlineOk) "Loading offline map style: $curStyle" else "Loading online map style: $curStyle (${OfflineMap.info})")
        val sb = if (offlineOk) Style.Builder().fromJson(OfflineMap.styleJson(this, curStyle))
                 else Style.Builder().fromUri(Config.STYLES[styleIdx].second)
        m.setStyle(sb) { s ->
            style = s
            addIcons(s)
            s.addSource(GeoJsonSource("route-src"))
            s.addSource(GeoJsonSource("pos-src"))
            s.addSource(GeoJsonSource("dest-src"))
            s.addSource(GeoJsonSource("chg-src"))
            s.addSource(GeoJsonSource("chgnear-src"))
            s.addLayer(SymbolLayer("chg-circle", "chg-src").withProperties(
                iconImage(Expression.get("icon")), iconSize(0.46f), iconAllowOverlap(true), iconIgnorePlacement(true)).also { it.setMinZoom(12.5f) })
            s.addLayer(SymbolLayer("chgnear-circle", "chgnear-src").withProperties(
                iconImage(Expression.get("icon")), iconSize(0.72f), iconAllowOverlap(true), iconIgnorePlacement(true)))
            drawChargers(); drawNearChargers()
            s.addLayer(LineLayer("route-casing", "route-src").withProperties(
                lineColor(Color.parseColor("#0B3D91")), lineWidth(11f), lineCap("round"), lineJoin("round")))
            s.addLayer(LineLayer("route-line", "route-src").withProperties(
                lineColor(Color.parseColor("#4285F4")), lineWidth(7f), lineCap("round"), lineJoin("round")))
            s.addLayer(CircleLayer("dest-circle", "dest-src").withProperties(circleRadius(10f), circleColor(Color.parseColor("#EA4335")), circleStrokeColor(Color.WHITE), circleStrokeWidth(3f)))
            drawRoute(); drawDest(); lastFix?.let { drawPos(it) }
            styleLoading = false
            status(if (offlineOk) "Map ready (offline tiles)" else "Map ready (online tiles)")
        }
    }

    private fun src(id: String) = style?.getSourceAs<GeoJsonSource>(id)
    private fun drawPos(p: Pt) {
        val f = Feature.fromGeometry(Point.fromLngLat(p.lon, p.lat))
        f.addNumberProperty("bearing", lastBearing.toFloat())
        src("pos-src")?.setGeoJson(FeatureCollection.fromFeature(f))
        positionArrow()
    }

    /** Put the car arrow on the map at the fix, turned by heading minus map rotation. */
    private fun positionArrow() {
        val m = map ?: return
        if (!::carArrow.isInitialized) return
        val p = lastFix ?: run { carArrow.visibility = View.GONE; return }
        val sp = try { m.projection.toScreenLocation(LatLng(p.lat, p.lon)) } catch (_: Throwable) { null } ?: return
        carArrow.visibility = View.VISIBLE
        carArrow.x = sp.x - arrowPx / 2f
        carArrow.y = sp.y - arrowPx / 2f
        carArrow.rotation = (lastBearing - m.cameraPosition.bearing).toFloat()
    }

    /** Navigation hides every control after a few seconds; a tap brings them back. */
    private val hideChrome = Runnable {
        if (!navigating) return@Runnable
        chromeHidden = true
        etaBar.visibility = View.GONE; navBar.visibility = View.GONE
        ctlCol.visibility = View.GONE; bottomInfo.visibility = View.GONE; searchBox.visibility = View.GONE
    }

    private fun showChromeTemporarily() {
        if (!navigating) return
        chromeHidden = false
        etaBar.visibility = View.VISIBLE; ctlCol.visibility = View.VISIBLE; bottomInfo.visibility = View.VISIBLE
        ui.removeCallbacks(hideChrome)
        ui.postDelayed(hideChrome, 7000)
    }

    /** Bitmaps for the car arrow and the charger bolts. Re-added after every style change. */
    private fun addIcons(s: Style) {
        fun put(name: String, bmp: Bitmap) { try { s.addImage(name, bmp) } catch (_: Throwable) {} }
        put("car-arrow", arrowBitmap())
        put("bolt-dc", boltBitmap(0xFFE8710A.toInt()))
        put("bolt-ac", boltBitmap(0xFF188038.toInt()))
    }

    /** Purple arrow with a white outline, drawn pointing north so icon-rotate can turn it. */
    private fun arrowBitmap(): Bitmap {
        val n = 96; val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        val body = Path().apply { moveTo(48f, 6f); lineTo(86f, 88f); lineTo(48f, 70f); lineTo(10f, 88f); close() }
        c.drawPath(body, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#33000000"); style = Paint.Style.STROKE; strokeWidth = 22f; strokeJoin = Paint.Join.ROUND })
        c.drawPath(body, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 16f; strokeJoin = Paint.Join.ROUND })
        c.drawPath(body, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#6A1B9A"); style = Paint.Style.FILL })
        return b
    }

    /** White disc with a coloured ring and a lightning bolt inside. */
    private fun boltBitmap(ring: Int): Bitmap {
        val n = 64; val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        c.drawCircle(32f, 32f, 30f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL })
        c.drawCircle(32f, 32f, 26f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ring; style = Paint.Style.STROKE; strokeWidth = 6f })
        val bolt = Path().apply { moveTo(37f, 13f); lineTo(19f, 36f); lineTo(30f, 36f); lineTo(26f, 51f); lineTo(45f, 27f); lineTo(33f, 27f); close() }
        c.drawPath(bolt, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ring; style = Paint.Style.FILL })
        return b
    }
    private fun drawChargers() {
        val fs = chargers.filter { it.compatible }.map {
            val f = Feature.fromGeometry(Point.fromLngLat(it.pt.lon, it.pt.lat))
            f.addStringProperty("icon", if (it.hasDc) "bolt-dc" else "bolt-ac")
            f
        }
        src("chg-src")?.setGeoJson(FeatureCollection.fromFeatures(fs))
    }
    private fun drawNearChargers() {
        val fs = nearChg.map {
            val f = Feature.fromGeometry(Point.fromLngLat(it.pt.lon, it.pt.lat))
            f.addStringProperty("icon", if (it.hasDc) "bolt-dc" else "bolt-ac")
            f
        }
        src("chgnear-src")?.setGeoJson(FeatureCollection.fromFeatures(fs))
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
        val hu = headingUp && (navigating || lastLoc?.hasBearing() == true)
        val cb = CameraPosition.Builder().target(LatLng(p.lat, p.lon))
            .zoom(if (navigating) (if (hu) 17.3 else 16.5) else 15.0)
            .bearing(if (hu) lastBearing else 0.0).tilt(if (hu) 58.0 else 0.0)
        if (hu && navigating) cb.padding(0.0, resources.displayMetrics.heightPixels * 0.28, 0.0, 0.0) else cb.padding(0.0, 0.0, 0.0, 0.0)
        val cp = cb.build()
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
        // The old activity died with the route: rebuild it from the first fix, then resume guidance.
        restoreDest?.let { d -> restoreDest = null; resumeAfterRoute = true; routeTo(d, true) }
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
        banner.visibility = View.VISIBLE; searchBox.visibility = View.GONE; confirmBar.visibility = View.GONE
        navBar.visibility = View.GONE; if (!chromeHidden) etaBar.visibility = View.VISIBLE
        glyphV.text = Texts.glyph(nxt)
        distV.text = Texts.fmtDist(pr.distToNext, ar)
        instrV.text = Texts.instruction(nxt, ar)
        val ni = r.steps.indexOf(nxt)
        val after = if (ni >= 0) r.steps.getOrNull(ni + 1) else null
        thenV.text = if (after != null && nxt.type != "arrive") (if (ar) "\u062B\u0645 " else "Then ") + Texts.glyph(after) + "  " + Texts.fmtDist(nxt.distance, ar) else ""
        if (distV.text.isBlank() && instrV.text.isBlank()) banner.visibility = View.GONE
        val eta = SimpleDateFormat("HH:mm", Locale.US).format(Date(System.currentTimeMillis() + (pr.remainingSec * 1000).toLong()))
        etaMin.text = max(1, (pr.remainingSec / 60).roundToInt()).toString() + (if (ar) " \u062F" else " min")
        etaSub.text = Texts.fmtDist(pr.remaining, ar) + "  -  " + (if (ar) "\u0627\u0644\u0648\u0635\u0648\u0644 " else "arrive ") + eta
        if (clusterOn && feeder.active) {
            val road = r.steps.getOrNull(pr.stepIdx + 1)?.name?.takeIf { it.isNotBlank() } ?: r.steps[pr.stepIdx].name
            feeder.update(Texts.icon(nxt), pr.distToNext.toInt(), Texts.instruction(nxt, false).take(60), road,
                pr.remaining.toInt(), max(1, (pr.remainingSec / 60).roundToInt()))
        }
    }

    // ---------- routing ----------
    private fun confirmDest(p: Pt) { routeTo(p, false, "Selected point") }

    private fun cancelRoute() {
        route = null; guidance = null; dest = null; drawRoute(); drawDest()
        prefs.edit().putBoolean("nav.active", false).apply()
        confirmBar.visibility = View.GONE; navBar.visibility = View.VISIBLE
        status("Cancelled")
    }

    /** Show the confirm card with the picked place, distance, time and a big Start button. */
    private fun enterConfirm() {
        val r = route ?: return
        ui.removeCallbacks(simTick); sim = null
        if (navigating) { navigating = false; try { feeder.end() } catch (_: Throwable) {} }
        prefs.edit().putBoolean("nav.active", false).apply()
        chromeHidden = false; ui.removeCallbacks(hideChrome)
        ctlCol.visibility = View.VISIBLE; bottomInfo.visibility = View.VISIBLE
        banner.visibility = View.GONE; etaBar.visibility = View.GONE; navBar.visibility = View.GONE
        searchBox.visibility = View.VISIBLE; confirmBar.visibility = View.VISIBLE
        val mins = max(1, (r.duration / 60).roundToInt())
        confName.text = if (pendingName.isBlank()) "Selected point" else pendingName
        confSub.text = Texts.fmtDist(r.distance, ar) + "  -  " + mins + (if (ar) " \u062F" else " min") + "  -  " +
            (if (ar) "\u0627\u0644\u0648\u0635\u0648\u0644 " else "arrive ") +
            SimpleDateFormat("HH:mm", Locale.US).format(Date(System.currentTimeMillis() + (r.duration * 1000).toLong()))
    }

    private fun showNavChrome(r: Route) {
        val first = r.steps.firstOrNull() ?: return
        banner.visibility = View.VISIBLE; searchBox.visibility = View.GONE; confirmBar.visibility = View.GONE
        navBar.visibility = View.GONE; if (!chromeHidden) etaBar.visibility = View.VISIBLE
        glyphV.text = Texts.glyph(first); distV.text = Texts.fmtDist(first.distance, ar); instrV.text = Texts.instruction(first, ar); thenV.text = ""
        if (distV.text.isBlank() && instrV.text.isBlank()) banner.visibility = View.GONE
        etaMin.text = max(1, (r.duration / 60).roundToInt()).toString() + (if (ar) " \u062F" else " min")
        etaSub.text = Texts.fmtDist(r.distance, ar)
    }

    private fun toggleHeading() {
        headingUp = !headingUp
        prefs.edit().putBoolean("headingup", headingUp).apply()
        refreshCompass(); follow = true; recenter(true)
    }
    private fun refreshCompass() { compassBtn.text = if (headingUp) "3D" else "N" }

    private fun routeTo(d: Pt, keepNav: Boolean = false, name: String? = null) {
        if (!keepNav) pendingName = name ?: ""
        val from = lastFix ?: Pt(30.0444, 31.2357).also { status("No GPS fix yet: starting from central Cairo (Tahrir). Use Simulate to test.") }
        dest = d; drawDest()
        if (nearChg.isNotEmpty()) { nearChg = emptyList(); drawNearChargers() }
        status("Calculating route...")
        bg {
            try {
                Net.preferEnglish = !ar
                val r = Net.route(from, d) { status(it) }
                ui.post {
                    route = r; guidance = Guidance(r); drawRoute()
                    status("Route (${Net.lastRouteSource}): ${Texts.fmtDist(r.distance, false)}, ${(r.duration / 60).roundToInt()} min, ${r.steps.size} steps")
                    if (resumeAfterRoute) { resumeAfterRoute = false; startNav(null) }
                    if (!keepNav) {
                        follow = false
                        enterConfirm()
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
        val nd = dest ?: r.pts.last()
        prefs.edit().putBoolean("nav.active", true).putLong("nav.ts", System.currentTimeMillis())
            .putFloat("nav.lat", nd.lat.toFloat()).putFloat("nav.lon", nd.lon.toFloat()).apply()
        if (clusterOn) { if (!client.isConnected) client.bind(); feeder.begin() }
        showNavChrome(r)
        chromeHidden = false
        ui.removeCallbacks(hideChrome); ui.postDelayed(hideChrome, 7000)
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
        chromeHidden = false; ui.removeCallbacks(hideChrome)
        ctlCol.visibility = View.VISIBLE; bottomInfo.visibility = View.VISIBLE
        banner.visibility = View.GONE; etaBar.visibility = View.GONE; confirmBar.visibility = View.GONE; navBar.visibility = View.VISIBLE; searchBox.visibility = View.VISIBLE
        if (clearRoute) {
            route = null; guidance = null; dest = null; drawRoute(); drawDest()
            prefs.edit().putBoolean("nav.active", false).apply()
        }
        recenter(true)
        status("Stopped. Cluster guidance ended.")
    }

    // ---------- search ----------
    /** Where am I: recentre on the fix and say where it is, or ask for a fix. */
    private fun whereAmI() {
        val f = lastFix
        if (f == null) {
            status("No GPS fix yet: asking the unit for a location")
            locStarted = false; requestLocation(); return
        }
        follow = true; recenter(true)
        status(String.format(Locale.US, "You are at %.5f, %.5f (\u00b1%.0f m). Long-press the map to pick a destination.", f.lat, f.lon, lastLoc?.accuracy ?: 0f))
    }

    private fun showOverview() {
        val r = route ?: return
        follow = false
        val bb = LatLngBounds.Builder()
        r.pts.forEachIndexed { i, q -> if (i % 10 == 0) bb.include(LatLng(q.lat, q.lon)) }
        bb.include(LatLng(r.pts.last().lat, r.pts.last().lon))
        lastFix?.let { bb.include(LatLng(it.lat, it.lon)) }
        map?.animateCamera(CameraUpdateFactory.newLatLngBounds(bb.build(), dp(80), dp(160), dp(200), dp(160)), 800)
    }

    // ---------- saved places (Home, Work) ----------
    private fun savedGet(k: String): Pt? {
        val la = prefs.getFloat("$k.lat", Float.NaN); val lo = prefs.getFloat("$k.lon", Float.NaN)
        return if (la.isNaN() || lo.isNaN()) null else Pt(la.toDouble(), lo.toDouble())
    }
    private fun savedPut(k: String, p: Pt?) {
        val e = prefs.edit()
        if (p == null) { e.remove("$k.lat"); e.remove("$k.lon") } else { e.putFloat("$k.lat", p.lat.toFloat()); e.putFloat("$k.lon", p.lon.toFloat()) }
        e.apply()
    }
    private fun savedDialog() {
        val home = savedGet("home"); val work = savedGet("work")
        val items = arrayOf(
            if (home != null) "Go Home" else "Home (not set)",
            if (work != null) "Go to Work" else "Work (not set)",
            "Set Home...", "Set Work...", "Clear Home", "Clear Work")
        AlertDialog.Builder(this).setTitle("Saved places").setItems(items) { _, i ->
            when (i) {
                0 -> if (home != null) routeTo(home, false, "Home") else setSaved("home", "Home")
                1 -> if (work != null) routeTo(work, false, "Work") else setSaved("work", "Work")
                2 -> setSaved("home", "Home")
                3 -> setSaved("work", "Work")
                4 -> { savedPut("home", null); status("Home cleared") }
                5 -> { savedPut("work", null); status("Work cleared") }
            }
        }.setNegativeButton("Close", null).show()
    }
    private fun setSaved(key: String, label: String) {
        val opts = ArrayList<String>(); val acts = ArrayList<() -> Unit>()
        lastFix?.let { f -> opts.add("My position now"); acts.add { savedPut(key, f); status("$label saved: my position") } }
        dest?.let { d -> opts.add("Current destination"); acts.add { savedPut(key, d); status("$label saved: current destination") } }
        map?.cameraPosition?.target?.let { c -> opts.add("Map centre"); acts.add { savedPut(key, Pt(c.latitude, c.longitude)); status("$label saved: map centre") } }
        opts.add("Search a place..."); acts.add { searchDialog { pt, nm -> savedPut(key, pt); status("$label saved: $nm") } }
        AlertDialog.Builder(this).setTitle("Set $label").setItems(opts.toTypedArray()) { _, i -> acts[i]() }.setNegativeButton("Cancel", null).show()
    }

    private fun moreDialog() {
        val items = arrayOf("Recenter", "Simulate x1", "Simulate x5", "Map style: " + arrayOf("Auto day/night", "Day", "Night")[styleMode],
            "Country: ${country.name}", "Offline maps", "Cluster: " + (if (clusterOn) "ON" else "OFF"),
            "Language: " + (if (ar) "AR" else "EN"), "Help")
        AlertDialog.Builder(this).setTitle("More").setItems(items) { _, i ->
            when (i) {
                0 -> { follow = true; recenter(true) }
                1 -> startNav(1.0)
                2 -> startNav(5.0)
                3 -> { styleMode = (styleMode + 1) % 3; prefs.edit().putInt("stylemode", styleMode).apply(); loadStyle() }
                4 -> countryDialog()
                5 -> offlineDialog()
                6 -> toggleCluster()
                7 -> { ar = !ar; prefs.edit().putBoolean("ar", ar).apply(); refreshButtons() }
                8 -> helpDialog()
            }
        }.show()
    }

    /** Search that suggests places while he types, nearest first. */
    private fun searchDialog(onPick: ((Pt, String) -> Unit)? = null) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(10), dp(18), dp(6)) }
        val et = EditText(this).apply {
            hint = "Type a place: mall, street, district..."
            textSize = 24f; inputType = InputType.TYPE_CLASS_TEXT; setSingleLine()
        }
        val list = ListView(this)
        val adapter = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1)
        list.adapter = adapter
        box.addView(et); box.addView(list, LinearLayout.LayoutParams.MATCH_PARENT, dp(430))
        val dlg = AlertDialog.Builder(this).setTitle("Search").setView(box).setNegativeButton("Close", null).create()
        var token = 0
        var items: List<Net.Suggest> = emptyList()
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s?.toString()?.trim() ?: ""
                token++; val my = token
                if (q.length < 2) { items = emptyList(); adapter.clear(); return }
                ui.postDelayed({
                    if (my != token) return@postDelayed
                    bg {
                        if (my != token) return@bg
                        var err: String? = null
                        val near = lastFix ?: map?.cameraPosition?.target?.let { Pt(it.latitude, it.longitude) }
                        val res = try { Net.suggest(q, near, 8, country.code) } catch (e: Exception) { err = e.message ?: e.javaClass.simpleName; emptyList<Net.Suggest>() }
                        ui.post {
                            if (my != token) return@post
                            items = res
                            adapter.clear()
                            for (r in res) adapter.add(r.name + (if (r.detail.isEmpty()) "" else "  \u00b7  " + r.detail.take(60)) +
                                (if (r.distKm > 0) String.format(Locale.US, "   %.1f km", r.distKm) else ""))
                            if (res.isEmpty()) adapter.add(if (err != null) "Search needs internet (phone hotspot). " + err.take(80) else "No results for \"$q\"")
                        }
                    }
                }, 350)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        list.setOnItemClickListener { _, _, pos, _ ->
            val it = items.getOrNull(pos) ?: return@setOnItemClickListener
            dlg.dismiss(); if (onPick != null) onPick(it.pt, it.name) else routeTo(it.pt, false, it.name)
        }
        dlg.show()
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
        nearChg = list.map { it.first }; drawNearChargers()
        val labels = list.map { (c, d) ->
            val km = String.format(Locale.US, "%.1f km", d / 1000)
            "$km  ${c.title.take(40)}${if (c.town.isNotBlank()) ", ${c.town}" else ""}\n${c.describe()}${if (c.source == "osm") " (OSM)" else ""}"
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Nearest chargers (straight line, Type 2 / CCS2)")
            .setItems(labels) { _, i -> routeTo(list[i].first.pt, false, list[i].first.title.ifBlank { "Charger" }) }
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
            
            "Map data: OpenStreetMap contributors, OpenFreeMap. Chargers: Open Charge Map (CC BY 4.0, per-POI data providers) and OpenStreetMap. Orange bolt = DC fast (CCS2), green bolt = AC (Type 2). Availability is not live."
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
        alive = false
        ui.removeCallbacksAndMessages(null)
        try { (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(locListener) } catch (_: Exception) {}
        if (client.isConnected) feeder.end()
        client.unbind()
        mapView.onDestroy()
        io.shutdownNow()
        super.onDestroy()
    }
}
