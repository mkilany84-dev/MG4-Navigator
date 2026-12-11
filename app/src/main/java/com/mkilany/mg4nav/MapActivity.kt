package com.mkilany.mg4nav

import java.io.File
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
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
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.graphics.PointF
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
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.android.style.layers.RasterLayer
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
    private var trafficOn = false
    private var trafficEtaSec: Int? = null
    private var trafficReqId = 0
    private var lastTrafficFetch = 0L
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
    private lateinit var camV: TextView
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
    private lateinit var streetChip: TextView
    private lateinit var limitChip: TextView
    private lateinit var netBanner: TextView
    private var lastStreetQ = 0L
    private var lastStreetName = ""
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
    // 1.42: cluster auto day/night (DayNight.kt). The car is read on a worker thread and cached 3 s, so the map loop
    // never waits on the vehicle bus; the UI only ever uses the cached decision.
    private var dnText = ""
    private var dnRow: android.widget.TextView? = null
    /** 1.45: the settings page he is on, and the tab bar that switches it. */
    private var settingsTab = 0
    private var tabBar: LinearLayout? = null
    private var dnLast: DayNight.Decision? = null
    private var dnLastAt = 0L
    private var dnCand: Boolean? = null
    private var dnCandAt = 0L
    private val dnExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var dnBusy = false
    private var searchMode = 0   // 1.40: 0 auto (offline then online), 1 offline only, 2 online only

    private fun searchModeLabel() = when (searchMode) {
        1 -> t("Offline only", "أوفلاين فقط")
        2 -> t("Online only", "أونلاين فقط")
        else -> t("Auto (offline, then online)", "تلقائي (أوفلاين ثم أونلاين)")
    }

    /** True when the unit has a working network right now (phone hotspot or Wi-Fi). */
    private fun netUp(): Boolean = try {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        @Suppress("DEPRECATION") val ni = cm.activeNetworkInfo
        ni != null && ni.isConnected
    } catch (_: Throwable) { false }
    private var curStyle = "clean"
    private var nearChg: List<Charger> = emptyList()
    private var dcOnly = false
    private var showChg = true
    private var camOn = true
    private var lastKmh = 0
    private var camBeeped = -1
    private var toneG: android.media.ToneGenerator? = null
    private var gpsTick = 0
    private var ar = false
    private var clusterOn = true
    private var follow = true
    private var navigating = false
    private var route: Route? = null
    private var altRoute: Route? = null
    private var guidance: Guidance? = null
    private lateinit var altBtn: Button
    /** Time-of-day multiplier for every ETA we show (fixed Cairo model, see TimeModel). */
    private fun tod(): Double = TimeModel.factor()
    private var dest: Pt? = null
    private var lastFix: Pt? = null
    private var lastBearing = 0.0
    private var sim: Simulator? = null
    private var simSpeedUp = 1.0
    private var lastReroute = 0L
    private var restoreDest: Pt? = null
    private var resumeAfterRoute = false
    private var quickStrip: HorizontalScrollView? = null
    private var uPx = 1f
    private fun pxm(v: Int) = (v * uPx).toInt()
    private fun roundedM(color: Int, rPx: Int) = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = rPx.toFloat() }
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
        if (l.hasSpeed()) { val kmh = (l.speed * 3.6f).roundToInt(); lastKmh = kmh; speedV.text = kmh.toString() + "\nkm/h"; speedV.visibility = if (kmh >= 3 || navigating) View.VISIBLE else View.GONE }
        if (fixCount == 1) { follow = true; map?.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(l.latitude, l.longitude), 15.0)) }
        if (sim == null) onFix(Pt(l.latitude, l.longitude), if (l.hasBearing()) l.bearing.toDouble() else lastBearing)
    }
    private val gpsTicker = object : Runnable {
        override fun run() {
            gpsV.text = gpsState()
            if (++gpsTick % 30 == 0 && map != null && !styleLoading && styleNameNow() != curStyle) loadStyle()
            if (gpsTick % 10 == 0) applyClusterStyle()
            if (gpsTick % 5 == 0) refreshNetBanner()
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
    /** Two-language string: English for EN mode, Arabic for AR mode. */
    private fun t(en: String, arv: String) = if (ar) arv else en
    private fun arCountry(code: String) = when (code) { "eg" -> "مصر"; "sa" -> "السعودية"; "ae" -> "الإمارات"; "jo" -> "الأردن"; "ly" -> "ليبيا"; else -> country.name }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = getSharedPreferences("mg4nav", MODE_PRIVATE)
        ar = prefs.getBoolean("ar", false)
        dcOnly = prefs.getBoolean("dconly", false)
        showChg = prefs.getBoolean("chg.show", true)
        camOn = prefs.getBoolean("cam.on", true)
        // Item 18: the personal build carries his OCM key; the public build starts empty (he can paste his own in Advanced).
        if (!BuildVariant.PUBLIC && prefs.getString("ocm.key", "").isNullOrEmpty()) prefs.edit().putString("ocm.key", Ocm.DEFAULT_KEY).apply()
        clusterOn = prefs.getBoolean("cluster", true)
        searchMode = prefs.getInt("srch.mode", 0).coerceIn(0, 2)
        // 1.41: the cluster map style starts on Auto once, whatever the old cl.mode said (owner asked for automatic).
        if (!prefs.contains("cl.mode2")) prefs.edit().putInt("cl.mode2", 0).apply()
        styleIdx = 2
        headingUp = prefs.getBoolean("headingup", true)
        styleMode = prefs.getInt("stylemode", 0).coerceIn(0, 3)
        OfflineRouter.mode = prefs.getInt("rt.mode", 0).coerceIn(0, 1); OfflineRouter.avoidHighways = prefs.getBoolean("rt.hw", false); OfflineRouter.avoidTolls = prefs.getBoolean("rt.toll", false)
        trafficOn = prefs.getBoolean("traffic.on", false) && Traffic.available(this)
        country = Countries.byCode(prefs.getString("country", "eg") ?: "eg")
        chargers = try { Chargers.load(this, country) } catch (e: Exception) { emptyList() }
        ui.postDelayed(battTick, 15_000)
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
        ui.postDelayed(dataWatch, 8000)
        registerMediaWatch()
        // Open the offline road graph now: a route must never wait for the file, and must never need the internet.
        bg {
            try { OfflineRouting.start(this) } catch (_: Throwable) {}
            try { OfflineSearch.start(this) } catch (_: Throwable) {}
            try { Cameras.load(this) } catch (_: Throwable) {}
            // Item 18: weekly background charger-data refresh when a key is set; the bundled snapshot stays the fallback.
            try {
                val k = prefs.getString("ocm.key", "") ?: ""
                if (k.isNotEmpty() && System.currentTimeMillis() - prefs.getLong("ocm.last", 0L) > 7L * 24 * 3600 * 1000 && hasInternet()) {
                    if (Ocm.refresh(this@MapActivity, k).isEmpty()) {
                        val fresh = try { Chargers.load(this@MapActivity, country) } catch (e: Exception) { null }
                        if (fresh != null && fresh.isNotEmpty()) ui.post { chargers = fresh; drawChargers(); status(t("Charger data updated in the background", "بيانات الشواحن اتحدّثت في الخلفية")) }
                    }
                }
            } catch (_: Throwable) {}
            val line = try { OfflineRouting.stateLine(this) + " | " + OfflineSearch.info } catch (_: Throwable) { OfflineRouting.info }
            ui.post { if (lastFix == null) status(line) }
        }
        Net.init(applicationContext)
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder().addInterceptor { ch ->
            ch.proceed(ch.request().newBuilder().header("User-Agent", Config.UA).build())
        }.build())
        client = SaicMapServiceClient(applicationContext) { status(it) }
        feeder = ClusterFeeder(client, prefs)
        if (clusterOn) client.bind()

        val root = FrameLayout(this)
        rootRef = root
        mapView = MapView(this, MapLibreMapOptions.createFromAttributes(this).textureMode(true))
        root.addView(mapView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        mapView.onCreate(b)
        mapView.getMapAsync { m ->
            map = m
            m.uiSettings.isCompassEnabled = true
            m.addOnMapLongClickListener { ll -> confirmDest(Pt(ll.latitude, ll.longitude)); true }
            m.addOnMapClickListener { ll ->
                val ch = chargerAtTap(ll)
                if (ch != null) { showChargerSheet(ch); true }
                else if (navigating) { showChromeTemporarily(); true } else false
            }
            m.addOnCameraMoveListener { positionArrow() }
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) follow = false
            }
            val slat = prefs.getFloat("maplat", Float.NaN).toDouble()
            val slon = prefs.getFloat("maplon", Float.NaN).toDouble()
            val szoom = prefs.getFloat("mapzoom", 11f).toDouble()
            m.moveCamera(if (!slat.isNaN() && !slon.isNaN()) CameraUpdateFactory.newLatLngZoom(LatLng(slat, slon), szoom)
                         else CameraUpdateFactory.newLatLngZoom(LatLng(30.0444, 31.2357), 11.0))
            m.addOnCameraIdleListener {
                val c = m.cameraPosition
                val t = c?.target
                if (t != null) prefs.edit().putFloat("maplat", t.latitude.toFloat())
                    .putFloat("maplon", t.longitude.toFloat()).putFloat("mapzoom", c.zoom.toFloat()).apply()
            }
            loadStyle()
        }

        // ---- UI sized from real screen pixels (the unit reports a dp density that makes dp tiny) ----
        val sh = resources.displayMetrics.heightPixels
        val sw = resources.displayMetrics.widthPixels
        val u = sh / 720f
        uPx = u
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
        arrowPx = px(58)   // ~60% of the old 96dp arrow: he said it was too big on the unit
        carArrow = ImageView(this).apply { setImageBitmap(arrowBitmap()); visibility = View.GONE }
        root.addView(carArrow, FrameLayout.LayoutParams(arrowPx, arrowPx))

        // Search box (top left). Hidden while navigating.
        searchBox = txt(34, 0xFF6B6B6B.toInt()).apply {
            text = t("   Where to?", "   رايح فين؟"); gravity = Gravity.CENTER_VERTICAL; background = rounded(Color.WHITE, 45)
            elevation = px(6).toFloat(); setOnClickListener { searchDialog() }
        }
        root.addView(searchBox, FrameLayout.LayoutParams(minOf(px(760), sw / 2), px(90), Gravity.TOP or Gravity.START).apply { setMargins(px(24), px(24), 0, 0) })

        // Route banner (top left): next turn, distance, street, then-card.
        glyphV = txt(80, Color.WHITE, true).apply { gravity = Gravity.CENTER }
        distV = txt(60, Color.WHITE, true)
        instrV = txt(32, 0xFFE1F5E8.toInt()).apply { maxLines = 2 }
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

        // Current street chip (top right, under the speed): the road the car is on.
        streetChip = txt(24, 0xFF222222.toInt(), true).apply {
            gravity = Gravity.CENTER; background = rounded(0xE6FFFFFF.toInt(), 24); setPadding(px(18), px(6), px(18), px(6))
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; visibility = View.GONE
        }
        root.addView(streetChip, FrameLayout.LayoutParams(minOf(px(460), sw / 3), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, px(140), px(24), 0) })

        // Battery chip: charge % and range while driving, under the street chip.
        battChip = txt(26, 0xFF222222.toInt(), true).apply {
            gravity = Gravity.CENTER; background = rounded(0xE6FFFFFF.toInt(), 24); setPadding(px(18), px(4), px(18), px(4))
            visibility = View.GONE
        }
        // Right margin px(128) keeps it left of the zoom column, which is END/CENTER_VERTICAL and can reach this high on short screens.
        root.addView(battChip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, px(198), px(128), 0) })

        // Speed limit chip: a road-sign disc left of the speed readout. "~" means a road-class estimate, not a posted sign.
        limitChip = txt(38, 0xFF222222.toInt(), true).apply {
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(px(7), 0xFFD93025.toInt())
            }
            visibility = View.GONE
        }
        root.addView(limitChip, FrameLayout.LayoutParams(px(104), px(104), Gravity.TOP or Gravity.END).apply { setMargins(0, px(22), px(192), 0) })

        // Shown when there is no offline map file and no internet: the map would stay blank.
        netBanner = txt(24, Color.WHITE, true).apply {
            text = "No map file and no internet. Add egypt.mbtiles to the MG4Nav folder, or connect a hotspot."
            gravity = Gravity.CENTER; background = rounded(0xCCB3261E.toInt(), 24); setPadding(px(18), px(8), px(18), px(8))
            maxLines = 2; visibility = View.GONE
        }
        root.addView(netBanner, FrameLayout.LayoutParams(minOf(px(700), sw - px(48)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(0, px(24), 0, 0) })

        // Item 19: speed camera banner (top center); amber while approaching, red when over the camera's limit.
        camV = txt(30, Color.WHITE, true).apply {
            gravity = Gravity.CENTER; setPadding(px(20), px(8), px(20), px(8)); maxLines = 1; visibility = View.GONE
        }
        root.addView(camV, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { setMargins(0, px(24), 0, 0) })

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
        // Map controls sit bottom-right above the bottom bar (Google Maps style): smaller buttons,
        // clear of the speed chip and street/battery chips at the top.
        ctlCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            muteBtn = roundBtn("\u266A") { voice.muted = !voice.muted; refreshMuteBtn(); status(if (voice.muted) t("Sound muted (voice and camera beeps)", "الصوت مكتوم (صوت وتنبيهات)") else t("Sound on", "الصوت شغّال")) }
            addView(muteBtn, LinearLayout.LayoutParams(px(68), px(68)).apply { setMargins(0, 0, 0, px(12)) })
            refreshMuteBtn()
            addView(roundBtn("+") { map?.animateCamera(CameraUpdateFactory.zoomIn()) }, LinearLayout.LayoutParams(px(68), px(68)).apply { setMargins(0, 0, 0, px(12)) })
            addView(roundBtn("\u2212") { map?.animateCamera(CameraUpdateFactory.zoomOut()) }, LinearLayout.LayoutParams(px(68), px(68)).apply { setMargins(0, 0, 0, px(12)) })
            addView(roundBtn("\u25CE") { follow = true; recenter(true) }, LinearLayout.LayoutParams(px(68), px(68)).apply { setMargins(0, 0, 0, px(12)) })
            // Item 17: one tap jumps to the charger overview (zoom 10.5, where the bolt pins appear).
            addView(roundBtn("\u26A1") { zoomToChargers() }, LinearLayout.LayoutParams(px(68), px(68)).apply { setMargins(0, 0, 0, px(12)) })
            compassBtn = roundBtn("") { toggleHeading() }
            compassBtn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(24).toFloat())
            addView(compassBtn, LinearLayout.LayoutParams(px(68), px(68)))
        }
        root.addView(ctlCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, px(24), px(140)) })

        // Bottom bar (idle): five big buttons
        navBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; background = rounded(Color.WHITE, 54); elevation = px(8).toFloat(); gravity = Gravity.CENTER_VERTICAL
            addView(pillBtn(t("Search", "بحث"), 0xFF1A73E8.toInt()) { searchDialog() }, inBar())
            addView(pillBtn(t("Where am I", "أنا فين"), 0xFF34A853.toInt()) { whereAmI() }, inBar())
            addView(pillBtn(t("Nearest charger", "أقرب شاحن"), 0xFFE8710A.toInt()) { nearestChargerDialog() }, inBar())
            addView(pillBtn(t("Saved", "المحفوظات"), 0xFF673AB7.toInt()) { savedDialog() }, inBar())
            addView(pillBtn(t("More", "المزيد"), 0xFF607D8B.toInt()) { moreDialog() }, inBar())
        }
        root.addView(navBar, barParams())

        // Quick destinations strip (under the search box): Home, Work and the latest places.
        quickStrip = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        root.addView(quickStrip, FrameLayout.LayoutParams(minOf(px(1000), sw * 6 / 10), px(84), Gravity.TOP or Gravity.START).apply { setMargins(px(24), px(126), 0, 0) })

        // ETA strip (navigating): minutes left, km, arrival, plus Overview / Charger / Stop
        etaMin = txt(46, 0xFF12804A.toInt(), true)
        etaSub = txt(25, 0xFF555555.toInt())
        val etaCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(30), px(8), 0, 0); addView(etaMin); addView(etaSub) }
        etaBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; background = rounded(Color.WHITE, 54); elevation = px(8).toFloat(); gravity = Gravity.CENTER_VERTICAL
            addView(etaCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f))
            addView(pillBtn(t("Overview", "نظرة عامة"), 0xFF78909C.toInt()) { showOverview() }, inBar(0.8f))
            addView(pillBtn(t("Charger", "شاحن"), 0xFFE8710A.toInt()) { nearestChargerDialog() }, inBar(0.8f))
            addView(pillBtn(t("Stop", "إيقاف"), 0xFFD93025.toInt(), 34) { stopNav(true) }, inBar(0.9f))
            visibility = View.GONE
        }
        root.addView(etaBar, barParams())

        // Confirm card (after picking a place): name, distance and time, big Start
        confName = txt(34, 0xFF222222.toInt(), true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        confSub = txt(26, 0xFF555555.toInt())
        val confCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(30), px(8), px(10), 0); addView(confName); addView(confSub) }
        confirmBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; background = rounded(Color.WHITE, 54); elevation = px(8).toFloat(); gravity = Gravity.CENTER_VERTICAL
            addView(confCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
            altBtn = pillBtn(t("Alt", "بديل"), 0xFF1A3A6B.toInt()) { swapRoutes() }
            altBtn.visibility = View.GONE
            addView(altBtn, inBar(0.65f))
            addView(pillBtn(t("Steps", "الخطوات"), 0xFF1A73E8.toInt()) { stepsDialog() }, inBar(0.7f))
            addView(pillBtn(t("Charger", "شاحن"), 0xFFE8710A.toInt()) { nearestChargerDialog() }, inBar(0.7f))
            addView(pillBtn(t("Cancel", "إلغاء"), 0xFF78909C.toInt()) { cancelRoute() }, inBar(0.7f))
            addView(pillBtn(t("Start", "ابدأ"), 0xFF12804A.toInt(), 40) { startNav(null) }, inBar(1.1f))
            visibility = View.GONE
        }
        root.addView(confirmBar, barParams())
        refreshCompass()
        // Home button can destroy this activity on the unit: bring an active route back.
        if (prefs.getBoolean("nav.active", false) && System.currentTimeMillis() - prefs.getLong("nav.ts", 0L) < 12L * 3600 * 1000) {
            val la = prefs.getFloat("nav.lat", Float.NaN).toDouble()
            val lo = prefs.getFloat("nav.lon", Float.NaN).toDouble()
            if (!la.isNaN() && !lo.isNaN()) { restoreDest = Pt(la, lo); status(t("Restoring the active route...", "بنرجّع المسار الشغال...")) }
        }
        refreshButtons()
        setContentView(root)
        applyFullscreen()
        requestLocation()
        ui.post(gpsTicker)
        ui.postDelayed({ maybeFirstRun() }, 1500)
    }

    private fun refreshButtons() {
        clusterBtn.text = if (clusterOn) t("Cluster: ON", "العداد: شغال") else t("Cluster: OFF", "العداد: مقفول")
        langBtn.text = if (ar) "AR" else "EN"
        refreshQuickStrip()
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
    private fun styleNameNow(): String = when (styleMode) { 1 -> "clean"; 2 -> "clean-night"; 3 -> "sat"; else -> if (isNightNow()) "clean-night" else "clean" }

    /** 1.42: ask for a fresh car decision on a worker thread (at most once every 3 s); the UI never blocks on it. */
    private fun dnKick() {
        val now = System.currentTimeMillis()
        if (dnBusy || now - dnLastAt < 3000) return
        dnBusy = true
        val app = applicationContext
        val lat = lastFix?.lat
        val lon = lastFix?.lon
        val extra = dnRow != null
        dnExec.execute {
            val d = try { DayNight.decide(app, lat, lon, extra) } catch (_: Throwable) { null }
            ui.post {
                dnBusy = false
                dnLastAt = System.currentTimeMillis()
                if (d != null) dnApply(d)
            }
        }
    }

    /** 1.42: 5 s hold, so a tunnel or a shadow cannot flicker the cluster, while a real lights change still shows at once. */
    private fun dnApply(d: DayNight.Decision) {
        val committed = dnLast?.night ?: d.night
        if (d.night == committed) { dnCand = null; dnLast = d }
        else {
            if (dnCand != d.night) { dnCand = d.night; dnCandAt = System.currentTimeMillis() }
            if (System.currentTimeMillis() - dnCandAt >= 5000) { dnCand = null; dnLast = d }
        }
        val eff = dnLast ?: d
        setClusterStyle(if (eff.night) "clean-night" else "clean")
        dnText = (if (eff.night) t("night", "ليل") else t("day", "نهار")) + " (" + eff.source + ")  " + eff.raw
        try { dnRow?.text = t("Cluster day/night: ", "نهار/ليل العداد: ") + dnText + "   " + versionText() } catch (_: Throwable) {}
    }

    private fun setClusterStyle(name: String) {
        if (ClusterSquareService.styleName != name) ClusterSquareService.styleName = name
    }

    /** 1.42: push the cluster mini-map style. Auto follows the car; the other three are fixed by the owner's choice. */
    private fun applyClusterStyle() {
        when (prefs.getInt("cl.mode2", 0)) {
            1 -> { setClusterStyle("clean-night"); dnText = t("fixed by you", "ثابت باختيارك") }
            3 -> { setClusterStyle("clean"); dnText = t("fixed by you", "ثابت باختيارك") }
            2 -> { setClusterStyle(if (styleNameNow() == "clean-night") "clean-night" else "clean"); dnText = t("fixed by you", "ثابت باختيارك") }
            else -> dnKick()
        }
        try { dnRow?.text = t("Cluster day/night: ", "نهار/ليل العداد: ") + dnText + "   " + versionText() } catch (_: Throwable) {}
    }

    private var styleRetried = false
    private fun loadStyle() {
        if (styleLoading) return
        styleLoading = true
        ui.postDelayed({ styleLoading = false }, 9000)
        if (!styleRetried) ui.postDelayed({ if (styleLoading) { styleRetried = true; styleLoading = false; status("Map style slow, retrying once"); try { loadStyle() } catch (_: Throwable) {} } }, 6000)
        curStyle = styleNameNow()
        val m = map ?: return
        val offlineOk = OfflineMap.server != null
        val satMode = curStyle == "sat"
        if (satMode) {
            Toast.makeText(this, "Satellite needs internet", Toast.LENGTH_LONG).show()
            status("Satellite: imagery comes from the internet, labels from " + (if (offlineOk) "the offline tiles" else "the internet"))
        } else status(if (offlineOk) "Loading offline map style: $curStyle" else "Loading online map style: $curStyle (${OfflineMap.info})")
        val sb = when {
            satMode && offlineOk -> Style.Builder().fromJson(OfflineMap.styleJson(this, "sat"))
            satMode -> Style.Builder().fromJson(assets.open("styles/sat.json").bufferedReader().use { it.readText() })
            offlineOk -> Style.Builder().fromJson(OfflineMap.styleJson(this, curStyle))
            else -> Style.Builder().fromUri(Config.STYLES[styleIdx].second)
        }
        m.setStyle(sb) { s ->
            style = s
            addIcons(s)
            if (trafficOn) addTrafficLayer(s)
            s.addSource(GeoJsonSource("alt-src"))
            s.addSource(GeoJsonSource("route-src"))
            s.addSource(GeoJsonSource("pos-src"))
            s.addSource(GeoJsonSource("dest-src"))
            s.addSource(GeoJsonSource("chg-src"))
            s.addSource(GeoJsonSource("chgnear-src"))
            s.addLayer(LineLayer("alt-line", "alt-src").withProperties(
                lineColor(Color.parseColor("#1A3A6B")), lineWidth(6f), lineOpacity(0.85f), lineCap("round"), lineJoin("round")))
            s.addLayer(LineLayer("route-casing", "route-src").withProperties(
                lineColor(Color.parseColor(if (satMode) "#FFFFFF" else "#0B3D91")), lineWidth(if (satMode) 14f else 11f), lineCap("round"), lineJoin("round")))
            s.addLayer(LineLayer("route-line", "route-src").withProperties(
                lineColor(Color.parseColor(if (satMode) "#0B57D0" else "#4285F4")), lineWidth(if (satMode) 9f else 7f), lineCap("round"), lineJoin("round")))
            s.addLayer(CircleLayer("dest-circle", "dest-src").withProperties(circleRadius(10f), circleColor(Color.parseColor("#EA4335")), circleStrokeColor(Color.WHITE), circleStrokeWidth(3f)))
            // 1.22 fix: charger pins go on TOP of every route layer, locked to the viewport so the
            // 3D tilted view renders them upright instead of depth-culling them under the route lines.
            s.addLayer(SymbolLayer("chg-circle", "chg-src").withProperties(
                iconImage(Expression.get("icon")), iconSize(0.62f), iconAllowOverlap(true), iconIgnorePlacement(true),
                iconPitchAlignment("viewport"), iconRotationAlignment("viewport")).also { it.setMinZoom(10.0f) })
            s.addLayer(SymbolLayer("chgnear-circle", "chgnear-src").withProperties(
                iconImage(Expression.get("icon")), iconSize(0.72f), iconAllowOverlap(true), iconIgnorePlacement(true),
                iconPitchAlignment("viewport"), iconRotationAlignment("viewport")))
            drawChargers(); drawNearChargers()
            drawRoute(); drawDest(); lastFix?.let { drawPos(it) }
            styleLoading = false; styleRetried = false
            ui.postDelayed({ try { drawRoute(); drawDest(); lastFix?.let { drawPos(it) } } catch (_: Throwable) {} }, 2000)
            refreshNetBanner()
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

    private fun hasInternet(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val n = cm.activeNetwork
            val caps = if (n != null) cm.getNetworkCapabilities(n) else null
            caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Throwable) { false }
    }

    private fun refreshNetBanner() {
        if (!::netBanner.isInitialized) return
        netBanner.visibility = if (OfflineMap.server == null && !hasInternet()) View.VISIBLE else View.GONE
    }

    /** Name of the road under the car, read from the rendered street labels. */
    private fun updateStreetChip() {
        if (!::streetChip.isInitialized) return
        val m = map ?: return
        val p = lastFix ?: run { streetChip.visibility = View.GONE; return }
        val now = System.currentTimeMillis()
        if (now - lastStreetQ < 2500) return
        lastStreetQ = now
        var name = ""
        try {
            val sp = m.projection.toScreenLocation(LatLng(p.lat, p.lon))
            val feats = m.queryRenderedFeatures(PointF(sp.x, sp.y), "highway-name-major", "highway-name-minor", "highway-name-path")
            for (f in feats) {
                val nm = f.getStringProperty("name:ar") ?: f.getStringProperty("name")
                if (!nm.isNullOrBlank()) { name = nm; break }
            }
        } catch (_: Throwable) {}
        if (name.isNotBlank()) lastStreetName = name else name = lastStreetName
        if (name.isBlank()) { streetChip.visibility = View.GONE } else { streetChip.text = name; streetChip.visibility = View.VISIBLE }
        updateLimitChip(p)
    }

    /** Speed limit for the road under the car, from the offline graph (posted tag, or the road-class default marked with ~). */
    private var limOver = false

    private fun updateLimitChip(p: Pt) {
        if (!::limitChip.isInitialized) return
        val lim = try { OfflineRouting.limitAt(p) } catch (_: Throwable) { null }
        if (lim == null || lim[0] <= 0) { limOver = false; limitChip.visibility = View.GONE; return }
        // 1.42: the chip goes RED when he is over the road's own limit (OSM maxspeed, from the offline map data),
        // not only near a camera. 2 km/h of slack so GPS jitter does not flicker it; once red it stays red until he
        // is back under the limit.
        val over = if (limOver) lastKmh > lim[0] - 1 else lastKmh > lim[0] + 2
        limOver = over
        val pre = if (lim[1] == 1) "" else "~"
        limitChip.text = if (over) pre + lim[0] + "  \u25B2 " + lastKmh.toInt() else pre + lim[0]
        try {
            limitChip.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor((if (over) 0xF2B3261E else 0xE6202124).toInt())
            }
            limitChip.setTextColor(if (over) Color.WHITE else Color.parseColor("#FFD54F"))
        } catch (_: Throwable) {}
        limitChip.visibility = View.VISIBLE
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
        val fs = mutableListOf<Feature>()
        chargers.forEachIndexed { i, c ->
            if (!showChg || !c.compatible || (dcOnly && !c.hasDc)) return@forEachIndexed
            val f = Feature.fromGeometry(Point.fromLngLat(c.pt.lon, c.pt.lat))
            f.addStringProperty("icon", if (c.hasDc) "bolt-dc" else "bolt-ac")
            f.addNumberProperty("idx", i)
            fs.add(f)
        }
        src("chg-src")?.setGeoJson(FeatureCollection.fromFeatures(fs))
    }
    private fun drawNearChargers() {
        val fs = mutableListOf<Feature>()
        nearChg.forEachIndexed { i, c ->
            val f = Feature.fromGeometry(Point.fromLngLat(c.pt.lon, c.pt.lat))
            f.addStringProperty("icon", if (c.hasDc) "bolt-dc" else "bolt-ac")
            f.addNumberProperty("nidx", i)
            fs.add(f)
        }
        src("chgnear-src")?.setGeoJson(FeatureCollection.fromFeatures(fs))
    }

    /** Charger under a tap: the highlighted "nearest" pins win over the background ones. */
    private fun chargerAtTap(ll: LatLng): Charger? {
        val m = map ?: return null
        return try {
            val sp = m.projection.toScreenLocation(ll)
            val pt = PointF(sp.x, sp.y)
            val nf = m.queryRenderedFeatures(pt, "chgnear-circle").firstOrNull()
            if (nf != null) return nearChg.getOrNull(nf.getNumberProperty("nidx")?.toInt() ?: -1)
            val f = m.queryRenderedFeatures(pt, "chg-circle").firstOrNull() ?: return null
            chargers.getOrNull(f.getNumberProperty("idx")?.toInt() ?: -1)
        } catch (e: Throwable) { null }
    }

    private fun showChargerSheet(c: Charger) {
        val from = lastFix
        val dist = if (from != null) String.format(Locale.US, "%.1f km", Geo.dist(from, c.pt) / 1000) else "?"
        val body = StringBuilder()
        if (c.town.isNotBlank()) body.append(c.town).append("\n")
        body.append(t("Connectors: ", "الوصلات: ")).append(c.describe()).append("\n")
        body.append(t("Max power: ", "أقصى قدرة: ")).append(if (c.maxKw > 0) "${c.maxKw} kW" else t("unknown", "مش معروفة")).append("\n")
        body.append(t("Distance (straight line): ", "المسافة (خط مستقيم): ")).append(dist).append("\n")
        body.append(t("Source: ", "المصدر: ")).append(if (c.source == "osm") "OpenStreetMap" else "Open Charge Map")
        body.append("\n").append(t("Plug type matches the MG4 (Type 2 / CCS2). Live availability is not known: check the app of the network.",
                                    "نوع الفيش يناسب MG4 (Type 2 / CCS2). التوفر اللحظي مش معروف: اتأكد من تطبيق الشبكة."))
        AlertDialog.Builder(this)
            .setTitle(c.title.ifBlank { t("Charger", "شاحن") })
            .setMessage(body.toString())
            .setPositiveButton(t("Route here", "روح له")) { _, _ -> routeTo(c.pt, false, c.title.ifBlank { t("Charger", "شاحن") }) }
            .setNegativeButton(t("Cancel", "إلغاء"), null).show()
    }

    /** Chargers within 5 km of the planned line, in driving order. Returns (charger, metres off route, metres along route). */
    private fun alongRoute(pool: List<Charger>, pts: List<Pt>, n: Int): List<Triple<Charger, Double, Double>> {
        val out = mutableListOf<Triple<Charger, Double, Double>>()
        for (c in pool) {
            var best = Double.MAX_VALUE
            var bestPos = 0.0
            var run = 0.0
            for (i in 1 until pts.size) {
                val a = pts[i - 1]; val b = pts[i]
                val segLen = Geo.dist(a, b)
                val d = Geo.distToSegment(c.pt, a, b, segLen)
                if (d.first < best) { best = d.first; bestPos = run + d.second * segLen }
                run += segLen
            }
            if (best <= 5000.0) out.add(Triple(c, best, bestPos))
        }
        return out.sortedBy { it.third }.take(n)
    }
    private fun drawDest() {
        val d = dest
        src("dest-src")?.setGeoJson(if (d == null) FeatureCollection.fromFeatures(emptyList<Feature>()) else FeatureCollection.fromFeature(Feature.fromGeometry(Point.fromLngLat(d.lon, d.lat))))
    }
    private var miniAutoTried = false
    private fun drawRoute() {
        val r = route
        ClusterSquareService.routePts = r?.pts
        src("route-src")?.setGeoJson(if (r == null) FeatureCollection.fromFeatures(emptyList<Feature>())
        else FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(r.pts.map { Point.fromLngLat(it.lon, it.lat) }))))
        val a = altRoute
        src("alt-src")?.setGeoJson(if (a == null) FeatureCollection.fromFeatures(emptyList<Feature>())
        else FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(a.pts.map { Point.fromLngLat(it.lon, it.lat) }))))
    }

    /** The alternative becomes the chosen route and vice versa (confirm card "بديل" button). */
    private fun swapRoutes() {
        val main = route ?: return; val alt = altRoute ?: return
        route = alt; altRoute = main; guidance = Guidance(alt)
        drawRoute(); enterConfirm()
        status(t("Switched to the alternative route", "بدّلنا للمسار البديل"))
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
        ClusterSquareService.lat = p.lat; ClusterSquareService.lon = p.lon; ClusterSquareService.bearing = bearing
        ClusterSquareService.actFix = System.currentTimeMillis()
        applyClusterStyle()
        if (!miniAutoTried) { miniAutoTried = true; if (prefs.getBoolean("mm.on", false) && !ClusterSquareService.running) { try { ClusterSquareService.startMini(this) } catch (_: Throwable) {} } }
        lastFix = p; lastBearing = bearing
        drawPos(p)
        updateStreetChip()
        // The old activity died with the route: rebuild it from the first fix, then resume guidance.
        restoreDest?.let { d -> restoreDest = null; resumeAfterRoute = true; routeTo(d, true) }
        if (navigating) {
            val g = guidance
            if (g != null) {
                val pr = g.update(p.lat, p.lon)
                maybeTrafficRefresh(p)
                showProgress(pr)
                if (pr.arrived) { status(t("Arrived", "وصلت")); if (voiceMode() != 0) voice.playClips(listOf("arrive"), voiceMode() == 1); stopNav(true); return }
                if (pr.offRoute) reroute()
            }
        }
        if (follow) recenter(true)
        checkCamera(p, bearing)
    }

    // ---------- item 19: speed camera alerts (from the same Egypt OSM data the map is built from) ----------

    private fun checkCamera(p: Pt, bearing: Double) {
        if (!camOn || Cameras.list.isEmpty()) { if (::camV.isInitialized && camV.visibility == View.VISIBLE) ui.post { camV.visibility = View.GONE }; return }
        val hit = if (lastKmh >= 5 || sim != null) Cameras.nearest(p, 900.0) else null
        if (hit == null) { camBeeped = -1; if (camV.visibility == View.VISIBLE) ui.post { camV.visibility = View.GONE }; return }
        val (idx, d) = hit
        val cam = Cameras.list[idx]
        // Only warn for cameras roughly ahead of the car; always show when very close (junction angles).
        if (angDiff(Geo.bearing(p, cam.pt), bearing) > 75.0 && d > 150) { if (camV.visibility == View.VISIBLE) ui.post { camV.visibility = View.GONE }; return }
        val dm = max(50, (d / 50).roundToInt() * 50)
        val over = cam.maxKmh > 0 && lastKmh > cam.maxKmh
        val label = (if (ar) "⚠ كاميرا سرعة بعد " else "⚠ Speed camera in ") + dm + (if (ar) " م" else " m") + (if (cam.maxKmh > 0) " • " + cam.maxKmh else "")
        ui.post {
            camV.text = label
            camV.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor((if (over) 0xE6B3261E else 0xE6E8710B).toInt()) }
            if (camV.visibility != View.VISIBLE) camV.visibility = View.VISIBLE
        }
        if (d <= 650 && camBeeped != idx) {
            camBeeped = idx; beep()
            val vm = voiceMode()
            if (vm != 0) {
                voice.playClips(listOf(ClipPlan.camKey(cam.maxKmh)), vm == 1)
            }
        }
    }

    private fun angDiff(a: Double, b: Double): Double { var d = Math.abs(a - b) % 360.0; if (d > 180) d = 360 - d; return d }

    private lateinit var muteBtn: Button
    private fun refreshMuteBtn() {
        if (!::muteBtn.isInitialized) return
        val mu = voice.muted
        muteBtn.setTextColor(if (mu) 0xFFB3261E.toInt() else 0xFF2E7D32.toInt())
        muteBtn.paintFlags = if (mu) muteBtn.paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG else muteBtn.paintFlags and android.graphics.Paint.STRIKE_THRU_TEXT_FLAG.inv()
    }

    private fun beep() {
        if (voice.muted) return
        ui.post {
            try {
                if (toneG == null) toneG = android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 100)
                toneG?.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 350)
            } catch (_: Throwable) {}
        }
    }

    private fun showProgress(pr: Progress) {
        val r = route ?: return
        val nxt = pr.next ?: r.steps.last()
        banner.visibility = View.VISIBLE; searchBox.visibility = View.GONE; confirmBar.visibility = View.GONE; refreshQuickStrip()
        navBar.visibility = View.GONE; if (!chromeHidden) etaBar.visibility = View.VISIBLE
        glyphV.text = Texts.glyph(nxt)
        distV.text = Texts.fmtDist(pr.distToNext, ar)
        instrV.text = Texts.instruction(nxt, ar)
        val ni = r.steps.indexOf(nxt)
        speakGuidance(nxt, ni, pr.distToNext)
        val after = if (ni >= 0) r.steps.getOrNull(ni + 1) else null
        thenV.text = if (after != null && nxt.type != "arrive") (if (ar) "\u062B\u0645 " else "Then ") + Texts.glyph(after) + "  " + Texts.fmtDist(nxt.distance, ar) else ""
        if (distV.text.isBlank() && instrV.text.isBlank()) banner.visibility = View.GONE
        val remSec = pr.remainingSec * tod()
        val eta = SimpleDateFormat("HH:mm", Locale.US).format(Date(System.currentTimeMillis() + (remSec * 1000).toLong()))
        etaMin.text = max(1, (remSec / 60).roundToInt()).toString() + (if (ar) " \u062F" else " min")
        etaSub.text = Texts.fmtDist(pr.remaining, ar) + "  -  " + (if (ar) "\u0627\u0644\u0648\u0635\u0648\u0644 " else "arrive ") + eta + trafficSuffix()
        val road = r.steps.getOrNull(pr.stepIdx + 1)?.name?.takeIf { it.isNotBlank() } ?: r.steps[pr.stepIdx].name
        if (clusterOn && feeder.active) {
            feeder.update(Texts.icon(nxt), pr.distToNext.toInt(), Texts.instruction(nxt, false).take(60), road,
                pr.remaining.toInt(), max(1, (pr.remainingSec / 60).roundToInt()))
        }
        // 1.45: the turn card inside our own cluster square, drawn from our route. Nothing in it comes from the car.
        if (ClusterSquareService.running && ClusterSquareService.mini) {
            try {
                val thenTxt = if (after != null && nxt.type != "arrive")
                    (if (ar) "ثم " else "Then ") + Texts.glyph(after) + "  " + Texts.fmtDist(nxt.distance, ar) else ""
                ClusterSquareService.card = ClusterSquareService.Card(
                    Texts.icon(nxt), Texts.glyph(nxt), pr.distToNext.toInt(), road, thenTxt,
                    pr.remaining.toInt(), max(1, (pr.remainingSec / 60).roundToInt()),
                    (if (ar) "الوصول " else "arrive ") + eta, ar)
            } catch (_: Throwable) {}
        }
    }

    // ---------- routing ----------
    private fun confirmDest(p: Pt) { routeTo(p, false, t("Selected point", "نقطة مختارة")) }

    private fun cancelRoute() {
        route = null; altRoute = null; guidance = null; dest = null; trafficEtaSec = null; drawRoute(); drawDest()
        ClusterSquareService.clearGuidance()
        if (::altBtn.isInitialized) altBtn.visibility = View.GONE
        prefs.edit().putBoolean("nav.active", false).apply()
        confirmBar.visibility = View.GONE; navBar.visibility = View.VISIBLE
        status(t("Cancelled", "تم الإلغاء"))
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
        searchBox.visibility = View.VISIBLE; confirmBar.visibility = View.VISIBLE; refreshQuickStrip()
        val mins = max(1, (r.duration * tod() / 60).roundToInt())
        confName.text = if (pendingName.isBlank()) "Selected point" else pendingName
        confSub.text = Texts.fmtDist(r.distance, ar) + "  -  " + mins + (if (ar) " \u062F" else " min") + "  -  " +
            (if (ar) "\u0627\u0644\u0648\u0635\u0648\u0644 " else "arrive ") +
            SimpleDateFormat("HH:mm", Locale.US).format(Date(System.currentTimeMillis() + (r.duration * tod() * 1000).toLong())) + trafficSuffix()
        val a = altRoute
        if (a != null && ::altBtn.isInitialized) {
            val dm = max(0, ((a.duration - r.duration) * tod() / 60).roundToInt())
            altBtn.text = t("Alt ", "بديل ") + "+" + dm + (if (ar) " \u062F" else " min")
            altBtn.visibility = View.VISIBLE
        } else if (::altBtn.isInitialized) altBtn.visibility = View.GONE
    }

    /** Route preview: every turn as a scrollable list before pressing Start (also tappable during the drive). */
    private fun stepsDialog() {
        val r = route ?: run { status(t("No route yet", "مفيش مسار بعد")); return }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        r.steps.forEachIndexed { i, s ->
            val row = TextView(this).apply {
                textSize = 21f; setPadding(0, dp(6), 0, dp(6))
                text = (i + 1).toString() + ".  " + Texts.glyph(s) + "  " + Texts.instruction(s, ar) +
                    (if (s.distance > 1) "   (" + Texts.fmtDist(s.distance, ar) + ")" else "")
            }
            col.addView(row)
        }
        AlertDialog.Builder(this)
            .setTitle(t("Route steps: ", "خطوات الطريق: ") + Texts.fmtDist(r.distance, ar) + ", " + max(1, (r.duration * tod() / 60).roundToInt()) + (if (ar) " د" else " min"))
            .setView(ScrollView(this).apply { addView(col) })
            .setPositiveButton(t("Close", "إغلاق"), null)
            .show()
    }

    private fun showNavChrome(r: Route) {
        val first = r.steps.firstOrNull() ?: return
        banner.visibility = View.VISIBLE; searchBox.visibility = View.GONE; confirmBar.visibility = View.GONE; refreshQuickStrip()
        navBar.visibility = View.GONE; if (!chromeHidden) etaBar.visibility = View.VISIBLE
        glyphV.text = Texts.glyph(first); distV.text = Texts.fmtDist(first.distance, ar); instrV.text = Texts.instruction(first, ar); thenV.text = ""
        if (distV.text.isBlank() && instrV.text.isBlank()) banner.visibility = View.GONE
        etaMin.text = max(1, (r.duration * tod() / 60).roundToInt()).toString() + (if (ar) " \u062F" else " min")
        etaSub.text = Texts.fmtDist(r.distance, ar)
    }

    /** Item 17: jump to the charger overview, centered on the car when there is a fix. */
    private fun zoomToChargers() {
        val m = map ?: return
        follow = false
        val target = lastFix ?: m.cameraPosition.target?.let { Pt(it.latitude, it.longitude) } ?: return
        m.animateCamera(CameraUpdateFactory.newCameraPosition(
            CameraPosition.Builder().target(LatLng(target.lat, target.lon)).zoom(10.5).tilt(0.0).build()), 900)
        status(t("Charger view: zoom 10. Tap \u25CE to return to the car view.", "عرض الشواحن: زوم 10. اضغط \u25CE للرجوع لعرض العربية."))
    }

    private fun toggleHeading() {
        headingUp = !headingUp
        prefs.edit().putBoolean("headingup", headingUp).apply()
        refreshCompass(); follow = true; recenter(true)
    }
    private fun refreshCompass() { compassBtn.text = if (headingUp) "3D" else "N" }

    private fun routeTo(d: Pt, keepNav: Boolean = false, name: String? = null) {
        if (!keepNav) pendingName = name ?: ""
        val from = lastFix ?: Pt(30.0444, 31.2357).also { status(t("No GPS fix yet: starting from central Cairo (Tahrir). Use Simulate to test.", "مفيش GPS لحد الآن: بنبدأ من وسط القاهرة (التحرير). استخدم المحاكاة للتجربة.")) }
        dest = d; drawDest()
        if (nearChg.isNotEmpty()) { nearChg = emptyList(); drawNearChargers() }
        status(t("Calculating route...", "بنحسب الطريق..."))
        bg {
            try {
                if (OfflineRouting.router == null) OfflineRouting.start(this)
                Net.preferEnglish = !ar
                val both = Net.routeBoth(from, d) { status(it) }
                val r = both.first
                ui.post {
                    route = r; altRoute = both.second; guidance = Guidance(r); drawRoute()
                    val altMsg = if (both.second != null) t("Alternative route available: +", "في مسار بديل متاح: +") + max(0, ((both.second!!.duration - r.duration) * tod() / 60).roundToInt()) + (if (ar) " د" else " min") else t("No suitable alternative route for this trip", "مفيش مسار بديل مناسب للرحلة دي")
                    status("Route (${Net.lastRouteSource}): ${Texts.fmtDist(r.distance, false)}, ${(r.duration / 60).roundToInt()} min, ${r.steps.size} steps\n" + altMsg)
                    if (resumeAfterRoute) { resumeAfterRoute = false; startNav(null) }
                    if (trafficOn) maybeTrafficEta(from, d)
                    if (!keepNav) {
                        follow = false
                        enterConfirm()
                        addRecent(if (pendingName.isBlank()) t("Map point", "نقطة على الخريطة") else pendingName, d)
                        val bb = LatLngBounds.Builder()
                        r.pts.forEachIndexed { i, q -> if (i % 10 == 0) bb.include(LatLng(q.lat, q.lon)) }
                        bb.include(LatLng(r.pts.last().lat, r.pts.last().lon))
                        map?.animateCamera(CameraUpdateFactory.newLatLngBounds(bb.build(), dp(80), dp(160), dp(200), dp(120)), 800)
                    }
                }
            } catch (e: Throwable) {
                if (keepNav) ui.post { try { drawRoute() } catch (_: Throwable) {} }
                val why = (if (keepNav) " Keeping the current route." else "") + if (OfflineRouting.router == null) " Offline routing is not loaded: " + OfflineRouting.info else ""
                status(t("Route failed: ", "فشل حساب الطريق: ") + e.message + why)
            }
        }
    }

    private fun reroute() {
        val now = System.currentTimeMillis()
        val d = dest ?: return
        if (now - lastReroute < 7000) return
        lastReroute = now
        status(t("Off route, rerouting...", "خرجت عن الطريق، بنعيد الحساب..."))
        if (voiceMode() != 0) voice.playClips(listOf("recalc"), voiceMode() == 1)
        routeTo(d, true)
    }

    private fun startNav(simX: Double?) {
        val r = route ?: run { status(t("Pick a destination first (Search, or long-press the map)", "اختار وجهة الأول (بحث، أو اضغط طويل على الخريطة)")); return }
        navigating = true; follow = true
        spokenStep = -1; spokenNear = false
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
            status(t("Navigation started with GPS", "بدأنا الإرشاد بالـ GPS"))
        }
        // 1.40: once the binder has had time to connect, say plainly whether the cluster feed really started.
        ui.postDelayed({ if (navigating) status(t("Cluster feed: ", "تغذية العداد: ") + feeder.status()) }, 2500)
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
        // 1.50: the car's page is not the only place guidance shows. Our own square draws the card and the route, and
        // they have to go at the same moment, for Stop and for arrival (both come through here).
        ClusterSquareService.clearGuidance()
        chromeHidden = false; ui.removeCallbacks(hideChrome)
        ctlCol.visibility = View.VISIBLE; bottomInfo.visibility = View.VISIBLE
        banner.visibility = View.GONE; etaBar.visibility = View.GONE; confirmBar.visibility = View.GONE; navBar.visibility = View.VISIBLE; searchBox.visibility = View.VISIBLE; refreshQuickStrip()
        if (clearRoute) {
            route = null; guidance = null; dest = null; drawRoute(); drawDest()
            prefs.edit().putBoolean("nav.active", false).apply()
        }
        recenter(true)
        status(t("Stopped. Cluster guidance ended.", "تم الإيقاف. الإرشاد على العداد خلص."))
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
            if (home != null) t("Go Home", "روح البيت") else t("Home (not set)", "البيت (مش متسجل)"),
            if (work != null) t("Go to Work", "روح الشغل") else t("Work (not set)", "الشغل (مش متسجل)"),
            t("Set Home...", "سجّل البيت..."), t("Set Work...", "سجّل الشغل..."),
            t("Clear Home", "امسح البيت"), t("Clear Work", "امسح الشغل"))
        AlertDialog.Builder(this).setTitle(t("Saved places", "الأماكن المحفوظة")).setItems(items) { _, i ->
            when (i) {
                0 -> if (home != null) routeTo(home, false, "Home") else setSaved("home", "Home")
                1 -> if (work != null) routeTo(work, false, "Work") else setSaved("work", "Work")
                2 -> setSaved("home", "Home")
                3 -> setSaved("work", "Work")
                4 -> { savedPut("home", null); status(t("Home cleared", "تم مسح البيت")) }
                5 -> { savedPut("work", null); status(t("Work cleared", "تم مسح الشغل")) }
            }
        }.setNegativeButton("Close", null).show()
    }
    private fun setSaved(key: String, label: String) {
        val opts = ArrayList<String>(); val acts = ArrayList<() -> Unit>()
        lastFix?.let { f -> opts.add(t("My position now", "مكاني دلوقتي")); acts.add { savedPut(key, f); status(t("$label saved: my position", "تم تسجيل $label: مكاني")) } }
        dest?.let { d -> opts.add(t("Current destination", "الوجهة الحالية")); acts.add { savedPut(key, d); status(t("$label saved: current destination", "تم تسجيل $label: الوجهة")) } }
        map?.cameraPosition?.target?.let { c -> opts.add(t("Map centre", "وسط الخريطة")); acts.add { savedPut(key, Pt(c.latitude, c.longitude)); status(t("$label saved: map centre", "تم تسجيل $label: وسط الخريطة")) } }
        opts.add(t("Search a place...", "دوّر على مكان...")); acts.add { searchDialog { pt, nm -> savedPut(key, pt); status(t("$label saved: ", "تم تسجيل $label: ") + nm) } }
        AlertDialog.Builder(this).setTitle("Set $label").setItems(opts.toTypedArray()) { _, i -> acts[i]() }.setNegativeButton("Cancel", null).show()
    }

    private fun moreDialog() { showSettings() }

    // ---------- item 20: settings screen — big rows, green/grey toggles, tap-to-cycle buttons ----------

    private var settingsPanel: LinearLayout? = null
    private var settingsCol: LinearLayout? = null
    private var rootRef: FrameLayout? = null

    private fun toggleBg(on: Boolean) = android.graphics.drawable.GradientDrawable().apply {
        cornerRadius = dp(28).toFloat(); setColor((if (on) 0xFF2E7D32 else 0xFF757575).toInt())
    }
    private fun cycleBg() = android.graphics.drawable.GradientDrawable().apply {
        cornerRadius = dp(28).toFloat(); setColor(0xFF6A4C93.toInt())
    }

    private fun settingsBtn() = Button(this).apply {
        isAllCaps = false; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(22).toFloat())
        minHeight = 0; minWidth = 0; setPadding(dp(18), 0, dp(18), 0)
    }

    /** 1.42: the build he is running, read from the package itself, so a photo of Settings proves the version. */
    private fun versionText(): String = try {
        val pi = packageManager.getPackageInfo(packageName, 0)
        val vc = if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
        "v" + (pi.versionName ?: "?") + " (" + vc + ")"
    } catch (_: Throwable) { "" }

    private fun settingsHeader(col: LinearLayout, s: String) {
        col.addView(TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(19).toFloat()); setTextColor(0xFF9AA0A6.toInt()); text = s
            setPadding(dp(10), dp(20), dp(10), dp(2))
        })
    }

    /** Small grey line under a row: the live state of something a photo has to settle. */
    private fun noteRow(col: LinearLayout, s: String): TextView {
        val tv = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(17).toFloat()); setTextColor(0xFFCFD8DC.toInt()); text = s
            setPadding(dp(10), 0, dp(10), dp(8))
        }
        col.addView(tv)
        return tv
    }

    /** Row: setting name on the left, big control button on the right. */
    private fun settingsRow(col: LinearLayout, title: String, btn: Button) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            addView(TextView(this@MapActivity).apply {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(22).toFloat()); setTextColor(Color.WHITE); text = title
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(58)))
        }
        col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** On/off: the button lights green when on, grey when off. */
    private fun toggleRow(col: LinearLayout, title: String, on: Boolean, flip: () -> Unit) {
        val b = settingsBtn().apply { text = if (on) t("ON", "شغال") else t("OFF", "مقفول"); background = toggleBg(on) }
        b.setOnClickListener { flip(); buildSettingsRows() }
        settingsRow(col, title, b)
    }

    /** Short option sets: the button shows the current option and each tap moves to the next; no list ever opens. */
    private fun cycleRow(col: LinearLayout, title: String, current: String, next: () -> Unit) {
        val b = settingsBtn().apply { text = current; background = cycleBg() }
        b.setOnClickListener { next(); buildSettingsRows() }
        settingsRow(col, title, b)
    }

    /** Actions are full-width buttons. */
    private fun actionRow(col: LinearLayout, title: String, run: () -> Unit) {
        col.addView(settingsBtn().apply {
            text = title; gravity = Gravity.CENTER_VERTICAL or Gravity.START; background = cycleBg()
            setOnClickListener { run() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)).apply { setMargins(dp(10), dp(6), dp(10), dp(6)) })
    }

    private fun hideSettings() { settingsPanel?.visibility = View.GONE }

    private fun showSettings() {
        if (settingsPanel == null) {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            settingsCol = col
            val back = Button(this).apply {
                text = t("\u2190 Back", "رجوع \u2192"); isAllCaps = false; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(24).toFloat()); background = toggleBg(false)
                minHeight = 0; minWidth = 0; setPadding(dp(20), 0, dp(20), 0)
                setOnClickListener { hideSettings() }
            }
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(14), dp(12), dp(4))
                addView(back, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(62)))
                addView(TextView(this@MapActivity).apply {
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(26).toFloat()); setTextColor(Color.WHITE)
                    typeface = Typeface.DEFAULT_BOLD; text = t("Settings", "الإعدادات"); setPadding(dp(20), 0, 0, 0)
                })
            }
            val panel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF14161B.toInt())
                elevation = dp(60).toFloat(); isClickable = true   // above every elevated chip/bar on the map, and swallows touches
                addView(bar)
                addView(LinearLayout(this@MapActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setBackgroundColor(0xFF14161B.toInt())
                    tabBar = this
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
                addView(ScrollView(this@MapActivity).apply { addView(col) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                visibility = View.GONE
            }
            rootRef?.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            settingsPanel = panel
        }
        buildSettingsRows()
        settingsPanel?.visibility = View.VISIBLE
        settingsPanel?.bringToFront()
    }

    // ---------- 1.45 settings: one page per tab, every control that existed before ----------

    private fun buildSettingsRows() {
        settingsTab = prefs.getInt("set.tab", 0).coerceIn(0, 4)
        buildTabBar()
        val col = settingsCol ?: return
        col.removeAllViews()
        when (settingsTab) {
            0 -> pageMap(col)
            1 -> pageCluster(col)
            2 -> pageVoice(col)
            3 -> pageAlerts(col)
            else -> pageSystem(col)
        }
    }

    private fun tabTitles() = arrayOf(
        t("Map", "الخريطة"), t("Cluster", "العداد"), t("Voice", "الصوت"),
        t("Alerts", "التنبيهات"), t("System", "النظام"))

    private fun buildTabBar() {
        val bar = tabBar ?: return
        bar.removeAllViews()
        val names = tabTitles()
        for (i in names.indices) {
            val on = i == settingsTab
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(dp(4), dp(9), dp(4), 0)
                setOnClickListener { settingsTab = i; prefs.edit().putInt("set.tab", i).apply(); buildSettingsRows() }
            }
            cell.addView(TextView(this).apply {
                text = names[i]; gravity = Gravity.CENTER
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(20).toFloat())
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (on) Color.WHITE else 0xFF9AA0A6.toInt())
            })
            cell.addView(View(this).apply { setBackgroundColor(if (on) 0xFF7B1FA2.toInt() else 0x00000000) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)).apply { topMargin = dp(7) })
            bar.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
    }

    /** One card: the setting name on top, its control under it. */
    private fun cell(title: String, btn: Button): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xFF1E2229.toInt()) }
            setPadding(dp(12), dp(10), dp(12), dp(12))
        }
        card.addView(TextView(this).apply {
            text = title; setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(19).toFloat()); setTextColor(Color.WHITE)
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        card.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply { topMargin = dp(8) })
        return card
    }

    private fun toggleCell(title: String, on: Boolean, flip: () -> Unit): View {
        val b = settingsBtn().apply { text = if (on) t("ON", "شغال") else t("OFF", "مقفول"); background = toggleBg(on) }
        b.setOnClickListener { flip(); buildSettingsRows() }
        return cell(title, b)
    }

    private fun cycleCell(title: String, current: String, next: () -> Unit): View {
        val b = settingsBtn().apply { text = current; background = cycleBg() }
        b.setOnClickListener { next(); buildSettingsRows() }
        return cell(title, b)
    }

    /** Full-width button, for the actions whose names are too long for half a row. */
    private fun actionRowView(title: String, run: () -> Unit): View = settingsBtn().apply {
        text = title; gravity = Gravity.CENTER_VERTICAL or Gravity.START; background = cycleBg()
        minHeight = dp(60); setPadding(dp(14), 0, dp(14), 0)
        setOnClickListener { run() }
    }

    private fun noteView(s: String): TextView = TextView(this).apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(17).toFloat()); setTextColor(0xFFCFD8DC.toInt()); text = s
        setPadding(dp(10), dp(2), dp(10), dp(6))
    }

    /** Two cards per row; a wide item takes the whole row. */
    private fun grid(col: LinearLayout, cells: List<Pair<View, Boolean>>) {
        var i = 0
        while (i < cells.size) {
            val first = cells[i]
            if (first.second) {
                col.addView(first.first, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
                i++
                continue
            }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(first.first, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val nxt = cells.getOrNull(i + 1)
            if (nxt != null && !nxt.second) {
                row.addView(nxt.first, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(10) })
                i += 2
            } else i++
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        }
    }

    private fun pageMap(col: LinearLayout) {
        val styleNames = if (ar) arrayOf("تلقائي (نهار/ليل)", "نهار", "ليل", "قمر صناعي") else arrayOf("Auto (day/night)", "Day", "Night", "Satellite")
        val cells = ArrayList<Pair<View, Boolean>>()
        cells.add(cycleCell(t("Map style", "شكل الخريطة"), styleNames[styleMode.coerceIn(0, styleNames.size - 1)]) {
            styleMode = (styleMode.coerceIn(0, 4 - 1) + 1) % 4; prefs.edit().putInt("stylemode", styleMode).apply(); loadStyle()
        } to false)
        cells.add(toggleCell(t("Traffic (needs internet and a TomTom key)", "الزحمة (محتاجة نت ومفتاح TomTom)"), trafficOn) { toggleTraffic() } to false)
        cells.add(cycleCell(t("Country (search area + charger data)", "البلد (منطقة البحث + بيانات الشواحن)"), if (ar) arCountry(country.code) else country.name) { countryCycle() } to false)
        cells.add(cycleCell(t("Route type", "نوع الطريق"), if (OfflineRouter.mode == 1) t("Shortest", "الأقصر") else t("Fastest", "الأسرع")) {
            OfflineRouter.mode = 1 - OfflineRouter.mode; prefs.edit().putInt("rt.mode", OfflineRouter.mode).apply(); routeOptsChanged()
        } to false)
        cells.add(toggleCell(t("Avoid highways", "تجنب الطرق السريعة"), OfflineRouter.avoidHighways) {
            OfflineRouter.avoidHighways = !OfflineRouter.avoidHighways; prefs.edit().putBoolean("rt.hw", OfflineRouter.avoidHighways).apply(); routeOptsChanged()
        } to false)
        cells.add(toggleCell(t("Avoid tolls", "تجنب الرسوم"), OfflineRouter.avoidTolls) {
            OfflineRouter.avoidTolls = !OfflineRouter.avoidTolls; prefs.edit().putBoolean("rt.toll", OfflineRouter.avoidTolls).apply(); routeOptsChanged()
            val r = OfflineRouting.router
            if (OfflineRouter.avoidTolls && r != null && r.tollEdges == 0) status(t("Avoid tolls needs the updated egypt.mroute file (this one has no toll data yet)", "تجنب الرسوم محتاج ملف egypt.mroute الجديد (الملف الحالي مفيهوش بيانات الرسوم)"))
        } to false)
        cells.add(toggleCell(t("Chargers on map", "الشواحن على الخريطة"), showChg) { showChg = !showChg; prefs.edit().putBoolean("chg.show", showChg).apply(); drawChargers() } to false)
        cells.add(toggleCell(t("DC fast chargers only", "شواحن DC سريعة فقط"), dcOnly) { dcOnly = !dcOnly; prefs.edit().putBoolean("dconly", dcOnly).apply(); drawChargers() } to false)
        cells.add(actionRowView(t("Offline maps", "خرايط أوفلاين")) { offlineDialog() } to true)
        cells.add(actionRowView(t("Charger data update", "تحديث بيانات الشواحن") + ocmLabel()) { chargerUpdateDialog() } to true)
        cells.add(actionRowView(t("TomTom key (search and traffic): ", "مفتاح TomTom (البحث والزحمة): ") + tomtomKeyLabel()) { tomtomKeyDialog() } to false)
        cells.add(actionRowView(t("Clear recent places", "مسح الأماكن الأخيرة")) { confirmClearRecents {} } to true)
        cells.add(noteView(t("TomTom Places (online search): ", "TomTom للأماكن (بحث أونلاين): ") + Places.statusLine()) to true)
        grid(col, cells)
    }

    /** 1.45: the pitch the frame really used, read back from the rendered projection. 100% would mean no tilt at all. */
    private fun pitchLine(): String {
        // 1.52: the square is a live map now, so there is no snapshot to measure; report the camera instead.
        if (ClusterSquareService.renderer == "mapview") {
            return t("Map pitch: live map at ", "ميل الخريطة: خريطة حية بميل ") +
                String.format(java.util.Locale.US, "%.0f", ClusterSquareService.liveTilt) + t(" deg", "°") +
                t(" \u00b7 square live map", " \u00b7 المربع خريطة حية")
        }
        if (ClusterSquareService.renderer == "painted") {
            return t("Map pitch: square drawn by the app (no map frame)", "ميل الخريطة: المربع مرسوم بالتطبيق (مفيش صورة)")
        }
        val r = ClusterSquareService.frameRatio
        if (r < 0) return t("Map pitch: no frame yet", "ميل الخريطة: مفيش صورة لسه")
        return t("Map pitch: asked ", "ميل الخريطة: طلب ") +
            String.format(java.util.Locale.US, "%.0f", ClusterSquareService.pitchAsked) + t(" deg, frame is ", "°، الصورة ") +
            Math.round(r * 100) + t("% of a flat frame, reads ", "% من الصورة المسطحة، يعني ") +
            String.format(java.util.Locale.US, "%.1f", ClusterSquareService.pitchRead) + t(" deg", "°") +
            (if (ClusterSquareService.frameMs > 0) t(", ", "، ") + ClusterSquareService.frameMs + t(" ms", " مللي ثانية") else "") +
            (if (ClusterSquareService.squareStyle.isNotEmpty()) t(" \u00b7 square ", " \u00b7 المربع ") + ClusterSquareService.squareStyle else "") +
            (if (ClusterSquareService.renderer == "snapshot" && ClusterSquareService.squareStyle.isEmpty()) t(" \u00b7 square snapshot", " \u00b7 المربع لقطة") else "")
    }

    private fun pageCluster(col: LinearLayout) {
        val cells = ArrayList<Pair<View, Boolean>>()
        cells.add(toggleCell(t("Cluster screen behind the wheel", "شاشة العداد ورا الدركسيون"), clusterOn) { toggleCluster() } to false)
        run {
            val clNames = if (ar) arrayOf("تلقائي (من العربية)", "ليل (غامق)", "زي الخريطة", "نهار (فاتح)")
                          else arrayOf("Auto (from the car)", "Night (dark)", "Same as map", "Day (light)")
            cells.add(cycleCell(t("Cluster map style", "شكل خريطة العداد"), clNames[prefs.getInt("cl.mode2", 0).coerceIn(0, 3)]) {
                prefs.edit().putInt("cl.mode2", (prefs.getInt("cl.mode2", 0) + 1) % 4).apply(); applyClusterStyle(); buildSettingsRows()
            } to false)
            cells.add(toggleCell(t("Cluster 3D (tilted mini-map)", "العداد ثلاثي الأبعاد (خريطة مايلة)"), prefs.getBoolean("cl.tilt", true)) {
                prefs.edit().putBoolean("cl.tilt", !prefs.getBoolean("cl.tilt", true)).apply(); buildSettingsRows()
            } to false)
            cells.add(toggleCell(t("Cluster mini-map", "خريطة صغيرة في العداد"), ClusterSquareService.running && ClusterSquareService.mini) {
                if (ClusterSquareService.running && ClusterSquareService.mini) { prefs.edit().putBoolean("mm.on", false).apply(); ClusterSquareService.stop(this) }
                else {
                    prefs.edit().putBoolean("mm.on", true).apply()
                    if (ClusterSquareService.running) { ClusterSquareService.stop(this); ui.postDelayed({ ClusterSquareService.startMini(this) }, 700) } else ClusterSquareService.startMini(this)
                }
                ui.postDelayed({ if (settingsPanel?.visibility == View.VISIBLE) buildSettingsRows() }, 1500)
            } to false)
            cells.add(toggleCell(t("Cluster square test", "تجربة مربع العداد"), ClusterSquareService.running && !ClusterSquareService.mini) {
                if (ClusterSquareService.running && !ClusterSquareService.mini) ClusterSquareService.stop(this)
                else {
                    prefs.edit().putBoolean("mm.on", false).apply()
                    if (ClusterSquareService.running) { ClusterSquareService.stop(this); ui.postDelayed({ ClusterSquareService.start(this) }, 700) } else ClusterSquareService.start(this)
                }
                ui.postDelayed({ if (settingsPanel?.visibility == View.VISIBLE) buildSettingsRows() }, 900)
            } to false)
            // 1.49: the corner pitch label is gone from the square (he does not want numbers over the map while
            // driving); the same numbers stay on this tab in the pitch line below.
            cells.add(actionRowView(t("Cluster test status", "حالة تجربة العداد")) {
                val tvS = TextView(this); tvS.text = ClusterSquareService.state; tvS.textSize = 24f; tvS.setTextColor(0xFF000000.toInt()); tvS.setBackgroundColor(0xFFFFFFFF.toInt()); tvS.setPadding(32, 24, 32, 24)
                val sv = android.widget.ScrollView(this); sv.addView(tvS)
                AlertDialog.Builder(this).setTitle(t("Cluster test", "تجربة العداد")).setView(sv).setPositiveButton("OK", null).show()
            } to true)
            cells.add(actionRowView(t("Reset map guard", "تصفير حماية الخريطة")) {
                getSharedPreferences("csq", Context.MODE_PRIVATE).edit().putBoolean("snapPending", false).putInt("strikes", 0).commit()
                val was = ClusterSquareService.running
                val wasMini = ClusterSquareService.mini
                if (was) ClusterSquareService.stop(this)
                if (was) ui.postDelayed({ if (wasMini) ClusterSquareService.startMini(this) else ClusterSquareService.start(this); if (settingsPanel?.visibility == View.VISIBLE) buildSettingsRows() }, 700)
                Toast.makeText(this, t("Map guard reset, test restarted.", "اتصفّرت الحماية واتعاد تشغيل التجربة."), Toast.LENGTH_LONG).show()
            } to true)
        }
        dnRow = noteView(t("Cluster day/night: ", "نهار/ليل العداد: ") + dnText + "   " + versionText())
        cells.add(dnRow!! to true)
        cells.add(noteView(t("Cluster feed: ", "تغذية العداد: ") + feeder.status()) to true)
        cells.add(noteView(pitchLine()) to true)
        grid(col, cells)
    }

    private fun pageVoice(col: LinearLayout) {
        val cells = ArrayList<Pair<View, Boolean>>()
        cells.add(cycleCell(t("Voice guidance", "الإرشاد الصوتي"), voiceLabel()) { cycleVoice() } to false)
        cells.add(cycleCell(t("Voice channel", "قناة الصوت"), voice.usageLabel) { voice.cycleUsage() } to false)
        cells.add(actionRowView(t("Voice test", "تجربة الصوت")) { voiceTestDialog() } to true)
        cells.add(actionRowView(t("Mic probe", "فحص المايك")) { Probe.mic(this) { m -> ui.post { showText("Mic probe", m + "\n\n" + Probe.standard(this)) } } } to true)
        cells.add(actionRowView(t("Speech test English", "تجربة التعرف إنجليزي")) { status(t("Speak after the beep...", "اتكلم دلوقتي...")); Probe.speech(this, "en-US") { m -> ui.post { showText("Speech test", m) } } } to true)
        cells.add(actionRowView(t("Speech test Arabic", "تجربة التعرف عربي")) { status(t("Speak now...", "اتكلم دلوقتي...")); Probe.speech(this, "ar-EG") { m -> ui.post { showText("Speech test", m) } } } to true)
        cells.add(actionRowView(t("Voice packages probe", "فحص حزم الصوت")) { showText("Voice packages", Probe.packages(this)) } to true)
        grid(col, cells)
    }

    private fun pageAlerts(col: LinearLayout) {
        val cells = ArrayList<Pair<View, Boolean>>()
        cells.add(cycleCell(t("Battery alert", "تنبيه البطارية"), battAlertLabel()) { cycleBattAlert() } to false)
        cells.add(toggleCell(t("Speed camera alerts", "تنبيه كاميرات السرعة"), camOn) {
            camOn = !camOn; prefs.edit().putBoolean("cam.on", camOn).apply(); if (!camOn) camV.visibility = View.GONE
        } to false)
        cells.add(actionRowView(t("Speed-sign probe (60 s)", "فحص لوحة السرعة (٦٠ ثانية)")) { signProbeDialog() } to true)
        cells.add(actionRowView(t("Battery diagnostic", "فحص البطارية")) { batteryDialog() } to true)
        grid(col, cells)
    }

    private fun pageSystem(col: LinearLayout) {
        val cells = ArrayList<Pair<View, Boolean>>()
        cells.add(cycleCell(t("Language", "اللغة"), if (ar) "العربية" else "English") {
            ar = !ar; prefs.edit().putBoolean("ar", ar).apply(); refreshButtons()
        } to false)
        cells.add(actionRowView(t("Help", "مساعدة")) { helpDialog() } to true)
        cells.add(actionRowView(t("Simulate x1 (test while parked)", "محاكاة x1 (تجربة وانت واقف)")) { hideSettings(); startNav(1.0) } to true)
        cells.add(actionRowView(t("Simulate x5 (test while parked)", "محاكاة x5 (تجربة وانت واقف)")) { hideSettings(); startNav(5.0) } to true)
        cells.add(actionRowView(t("Copy data to the car", "نسخ البيانات للعربية")) { copyDataFlow() } to true)
        cells.add(actionRowView(t("Data files check", "فحص ملفات البيانات")) { showDataFiles() } to true)
        cells.add(actionRowView(t("Network test (internet, search, routes)", "فحص الإنترنت والبحث والمسارات")) { networkTest() } to true)
        cells.add(noteView(t("Build ", "الإصدار ") + versionText() + t("  ·  package ", "  ·  الباكج ") + packageName) to true)
        grid(col, cells)
    }

    /** Item 21/22: recompute the current route with the new options (offline router only). */
    private fun routeOptsChanged() {
        val d = dest ?: return
        if (lastFix == null) return
        routeTo(d, true)
    }

    private fun countryCycle() {
        val i = Countries.ALL.indexOf(country)
        country = Countries.ALL[(i + 1) % Countries.ALL.size]
        prefs.edit().putString("country", country.code).apply()
        chargers = try { Chargers.load(this, country) } catch (e: Exception) { emptyList() }
        drawChargers()
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(country.lat, country.lon), country.zoom), 800)
        status(t("Country: ${country.name}, ${chargers.size} chargers", "البلد: ${arCountry(country.code)}، ${chargers.size} شاحن"))
    }

    override fun onBackPressed() {
        val p = settingsPanel
        if (p != null && p.visibility == View.VISIBLE) { p.visibility = View.GONE; return }
        super.onBackPressed()
    }

    // ---------- live traffic (personal build only) ----------

    private fun toggleTraffic() {
        trafficOn = !trafficOn
        prefs.edit().putBoolean("traffic.on", trafficOn).apply()
        if (trafficOn) {
            style?.let { addTrafficLayer(it) }
            status(if (hasInternet()) t("Traffic ON: live road conditions on the map", "الزحمة شغالة: حالة الطريق لايف على الخريطة")
                else t("Traffic needs internet (hotspot)", "الزحمة محتاجة إنترنت (هوت سبوت)"))
            val d = dest; val f = lastFix
            if (d != null && f != null) maybeTrafficEta(f, d)
        } else {
            removeTrafficLayer()
            trafficEtaSec = null
            status(t("Traffic OFF", "الزحمة مقفولة"))
        }
    }

    /** Raster overlay of live flow (red = slower than free flow), under the route and charger layers. */
    private fun addTrafficLayer(s: Style) {
        if (!Traffic.available(this)) return
        try {
            s.removeLayer("tt-traffic-layer"); s.removeSource("tt-traffic")
            // Cache-buster: flow tiles go stale after a few minutes, so each refresh is a new URL.
            val url = Traffic.tileUrl(this) + "&t=" + (System.currentTimeMillis() / 300000)
            s.addSource(RasterSource("tt-traffic", TileSet("2.2.0", url), 256))
            val tl = RasterLayer("tt-traffic-layer", "tt-traffic").withProperties(rasterOpacity(0.8f))
            if (s.getLayer("route-casing") != null) s.addLayerBelow(tl, "route-casing") else s.addLayer(tl)
        } catch (_: Throwable) {}
        ui.removeCallbacks(trafficRefresh)
        ui.postDelayed(trafficRefresh, 300_000)
    }

    private fun removeTrafficLayer() {
        ui.removeCallbacks(trafficRefresh)
        try { style?.removeLayer("tt-traffic-layer"); style?.removeSource("tt-traffic") } catch (_: Throwable) {}
    }

    private val trafficRefresh = object : Runnable {
        override fun run() { if (trafficOn) style?.let { addTrafficLayer(it) } }
    }

    /** Extra "traffic 35 min" text for the confirm card and the ETA strip; empty when offline or no data. */
    private fun trafficSuffix(): String {
        val live = trafficEtaSec ?: return ""
        return "  ·  " + (if (ar) "بالزحمة " else "traffic ") + max(1, (live / 60.0).roundToInt()) + (if (ar) " د" else " min")
    }

    /** One live-ETA fetch for a fresh route; re-renders the confirm card when it lands. */
    private fun maybeTrafficEta(from: Pt, to: Pt) {
        trafficEtaSec = null
        if (!trafficOn || !Traffic.available(this) || !hasInternet()) return
        val req = ++trafficReqId
        bg {
            val live = Traffic.liveEtaSec(from, to, this)
            ui.post {
                if (req != trafficReqId || live == null) return@post
                trafficEtaSec = live
                if (confirmBar.visibility == View.VISIBLE) enterConfirm()
            }
        }
    }

    /** During navigation, refresh the live ETA at most every 5 minutes. */
    private fun maybeTrafficRefresh(from: Pt) {
        if (!trafficOn || !Traffic.available(this) || !hasInternet()) return
        val now = System.currentTimeMillis()
        if (now - lastTrafficFetch < 300_000) return
        lastTrafficFetch = now
        val d = dest ?: return
        val req = ++trafficReqId
        bg {
            val live = Traffic.liveEtaSec(from, d, this)
            ui.post { if (req == trafficReqId && live != null) trafficEtaSec = live }
        }
    }

    /** Test and diagnostic actions, kept out of the normal menu so a driver never hits them by mistake. */

    // ---------- item 18: charger data update (Open Charge Map; bundled snapshot stays the fallback) ----------

    private fun ocmLabel(): String {
        val n = prefs.getInt("ocm.count", 0); val last = prefs.getLong("ocm.last", 0L)
        if (n <= 0 || last <= 0L) return " (" + t("built-in", "المدمجة") + ")"
        return " (" + n + ", " + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(last)) + ")"
    }

    /** 1.0 public: each user can paste their own TomTom key for online search and the traffic layer. */
    private fun tomtomKeyLabel(): String =
        if (prefs.getString("tt.key", "").orEmpty().isNotBlank()) t("set", "متسجل")
        else t("not set", "مش متسجل")

    private fun tomtomKeyDialog() {
        val input = android.widget.EditText(this).apply { setText(prefs.getString("tt.key", "")); setSingleLine(); hint = "TomTom API key" }
        val pad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), 0, dp(24), 0); addView(input) }
        AlertDialog.Builder(this).setTitle(t("TomTom key", "مفتاح TomTom"))
            .setMessage(t("Optional. With your own TomTom key the app adds online place search (when the offline data has no match) and the live traffic layer. Get a free key at developer.tomtom.com, then paste it here. The app works without it: the offline map, routing and search are unaffected. The key stays on this device.",
                "اختياري. بمفتاح TomTom بتاعك التطبيق بيضيف بحث الأماكن أونلاين (لما البيانات الأوفلاين مفيش فيها النتيجة) وطبقة الزحمة الحية. تقدر تجيب مفتاح مجاني من developer.tomtom.com وتلزقه هنا. التطبيق شغال من غيره: الخريطة والمسارات والبحث الأوفلاين زي ما هي. المفتاح بيفضل على الجهاز ده."))
            .setView(pad)
            .setPositiveButton(t("Save", "احفظ")) { _, _ ->
                prefs.edit().putString("tt.key", input.text.toString().trim()).apply()
                status(t("TomTom key saved", "تم حفظ مفتاح TomTom")); buildSettingsRows()
            }
            .setNeutralButton(t("Clear", "امسح")) { _, _ ->
                prefs.edit().putString("tt.key", "").apply()
                status(t("TomTom key cleared", "تم مسح مفتاح TomTom")); buildSettingsRows()
            }
            .setNegativeButton(t("Cancel", "إلغاء"), null)
            .show()
    }

    private fun chargerUpdateDialog() {
        val input = android.widget.EditText(this).apply { setText(prefs.getString("ocm.key", "")); setSingleLine(); hint = "OCM API key" }
        val pad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), 0, dp(24), 0); addView(input) }
        AlertDialog.Builder(this).setTitle(t("Charger data update", "تحديث بيانات الشواحن"))
            .setMessage(t("Charger data comes from Open Charge Map (CC BY 4.0). The built-in snapshot has 755 stations (Nov 29). An update downloads the latest Egypt list and also runs by itself once a week when there is internet. It needs a free OCM API key (openchargemap.org > my apps).",
                "بيانات الشواحن من Open Charge Map (CC BY 4.0). النسخة المدمجة فيها ٧٥٥ محطة (٢٩ نوفمبر). التحديث بينزّل أحدث قايمة لمصر وبيحصل لوحده مرة في الأسبوع لما يكون فيه نت. محتاج مفتاح OCM مجاني (openchargemap.org > my apps)."))
            .setView(pad)
            .setPositiveButton(t("Update now", "حدّث دلوقتي")) { _, _ ->
                val k = input.text.toString().trim()
                if (k.isEmpty()) { status(t("Paste your OCM API key first", "الصق مفتاح OCM الأول")); return@setPositiveButton }
                prefs.edit().putString("ocm.key", k).apply()
                ocmRefreshNow()
            }
            .setNeutralButton(t("Save key only", "احفظ المفتاح بس")) { _, _ -> prefs.edit().putString("ocm.key", input.text.toString().trim()).apply(); status(t("Key saved", "المفتاح اتحفظ")) }
            .setNegativeButton(t("Close", "إغلاق"), null).show()
    }

    private fun ocmRefreshNow() {
        val k = prefs.getString("ocm.key", "") ?: ""
        if (k.isEmpty()) return
        if (!hasInternet()) { status(t("No internet for the charger update", "مفيش نت لتحديث الشواحن")); return }
        status(t("Updating charger data...", "بنحدّث بيانات الشواحن..."))
        bg {
            val err = Ocm.refresh(this@MapActivity, k)
            ui.post {
                if (err.isEmpty()) {
                    chargers = try { Chargers.load(this@MapActivity, country) } catch (e: Exception) { chargers }
                    drawChargers()
                    status(t("Charger data updated: ", "بيانات الشواحن اتحدّثت: ") + chargers.size + t(" stations", " محطة"))
                } else status(t("Charger update failed: ", "فشل تحديث الشواحن: ") + err)
            }
        }
    }

    // ---------- voice guidance (device TTS; Arabic depends on a voice being installed on the unit) ----------

    private val voice by lazy { Voice(this, ui, prefs) { msg -> ui.post { status(msg) } } }
    private var ttsArOk: Boolean? = null
    private var spokenStep = -1
    private var spokenNear = false

    /** 0 = off, 1 = Arabic, 2 = English. A stored 1 falls back to English speech when the unit has no Arabic voice. */
    private fun voiceMode(): Int = prefs.getInt("voice", 0)
    private fun voiceLabel(): String = when (voiceMode()) { 1 -> "عربي"; 2 -> "English"; else -> t("OFF", "مقفول") }

    /** off -> English -> (Arabic, only when the unit actually has an Arabic voice) -> off. */
    private fun cycleVoice() {
        val next = when (voiceMode()) { 0 -> 2; 2 -> 1; else -> 0 }
        prefs.edit().putInt("voice", next).apply()
        status(t("Voice guidance: ", "الإرشاد الصوتي: ") + voiceLabel())
        if (next != 0) voice.playClips(listOf("now"), next == 1)
    }

    private fun speak(text: String, arVoice: Boolean) {
        voice.say(text, arVoice, { ttsArOk = false; status(t("No Arabic voice on this unit", "مفيش صوت عربي على الوحدة")) })
    }

    private fun showText(title: String, text: String) {
        try {
            val tvS = TextView(this); tvS.text = text; tvS.textSize = 20f; tvS.setTextColor(0xFF000000.toInt()); tvS.setBackgroundColor(0xFFFFFFFF.toInt()); tvS.setPadding(32, 24, 32, 24)
            val sv = android.widget.ScrollView(this); sv.addView(tvS)
            AlertDialog.Builder(this).setTitle(title).setView(sv).setPositiveButton("OK", null).show()
        } catch (_: Throwable) {}
    }

    private var copying = false
    private fun copyDataFlow() {
        if (copying) { status(t("Copy already running", "النسخ شغال")); return }
        status(t("Looking for the MG4Nav folder on the USB drive...", "بدور على فولدر MG4Nav على الفلاشة..."))
        bg {
            val plan = DataCopy.plan(this)
            ui.post {
                val b = AlertDialog.Builder(this).setTitle(t("Copy data to the car", "نسخ البيانات للعربية")).setMessage(plan.text)
                if (plan.ok) b.setPositiveButton(t("Copy", "انسخ")) { _, _ -> startDataCopy(plan) }.setNegativeButton(t("Cancel", "إلغاء"), null)
                else b.setPositiveButton("OK", null)
                b.show()
            }
        }
    }

    private fun startDataCopy(plan: DataCopy.Plan) {
        copying = true
        Thread {
            val res = try { DataCopy.copy(plan) { m -> status(m) } } catch (e: Throwable) { "FAILED: " + e.javaClass.simpleName }
            copying = false
            ui.post {
                if (res.startsWith("DONE")) {
                    try { OfflineMap.server?.stop() } catch (_: Throwable) {}
                    OfflineMap.server = null; OfflineMap.file = null
                    try { OfflineSearch.index?.close() } catch (_: Throwable) {}
                    OfflineSearch.index = null; OfflineSearch.file = null
                    OfflineRouting.router = null; OfflineRouting.file = null
                    bg {
                        try { OfflineRouting.start(this) } catch (_: Throwable) {}
                        try { OfflineSearch.start(this) } catch (_: Throwable) {}
                        ui.post { if (OfflineMap.start(this)) loadStyle(); status(res + " | " + OfflineMap.info) }
                    }
                } else status(res)
                AlertDialog.Builder(this).setTitle(t("Copy data to the car", "نسخ البيانات للعربية")).setMessage(res + "\n\n" + t("You can remove the USB drive now. The app uses the copy on the car.", "تقدر تشيل الفلاشة دلوقتي. التطبيق بيستخدم النسخة اللي على العربية.")).setPositiveButton("OK", null).show()
            }
        }.start()
    }

    private var dataLostShown = false
    private val dataWatch = object : Runnable {
        override fun run() { try { checkData() } catch (_: Throwable) {}; ui.postDelayed(this, 2000) }
    }
    private var mediaRx: android.content.BroadcastReceiver? = null
    /** 1.38: react to the USB being unmounted at once instead of waiting for the next 2 s check. */
    private fun registerMediaWatch() {
        try {
            val f = android.content.IntentFilter()
            for (a in listOf(Intent.ACTION_MEDIA_UNMOUNTED, Intent.ACTION_MEDIA_EJECT, Intent.ACTION_MEDIA_BAD_REMOVAL, Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_SHARED)) f.addAction(a)
            f.addDataScheme("file")
            mediaRx = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) { try { bg { checkData() } } catch (_: Throwable) {} }
            }
            registerReceiver(mediaRx, f)
        } catch (_: Throwable) {}
    }
    /** If an open data file has vanished (USB pulled), drop that engine and go online instead of failing. Safe to call from any thread. */
    private fun checkData() {
        val mf = OfflineMap.file; val sf = OfflineSearch.file; val rf = OfflineRouting.file
        val mapLost = mf != null && !mf.exists()
        val searchLost = sf != null && !sf.exists()
        val routeLost = rf != null && !rf.exists()
        if (!mapLost && !searchLost && !routeLost) return
        if (searchLost) { try { OfflineSearch.index?.close() } catch (_: Throwable) {}; OfflineSearch.index = null; OfflineSearch.file = null }
        if (routeLost) { OfflineRouting.router = null; OfflineRouting.file = null }
        ui.post {
            if (mapLost) {
                try { OfflineMap.server?.stop() } catch (_: Throwable) {}
                OfflineMap.server = null; OfflineMap.file = null
                try { loadStyle() } catch (_: Throwable) {}
            }
            val parts = ArrayList<String>(); val partsAr = ArrayList<String>()
            if (mapLost) { parts.add("map"); partsAr.add("الخريطة") }
            if (searchLost) { parts.add("search"); partsAr.add("البحث") }
            if (routeLost) { parts.add("routes"); partsAr.add("المسارات") }
            status(t("Data drive removed. Now ONLINE for: " + parts.joinToString(", ") + " (needs the phone hotspot). Current route and guidance keep running. To work offline again: plug the drive and use Offline > re-scan, or Settings > Copy data to the car.",
                "الفلاشة اتشالت. دلوقتي أونلاين لـ: " + partsAr.joinToString("، ") + " (محتاج هوت سبوت). المسار الحالي والإرشاد شغالين. للأوفلاين تاني: ركّب الفلاشة واعمل إعادة فحص، أو انسخ البيانات للعربية من الإعدادات."))
            if (route != null) ui.postDelayed({ try { drawRoute(); drawDest() } catch (_: Throwable) {} }, 2500)
        }
    }

    private fun networkTest() {
        status(t("Network test running (up to 1 minute)...", "فحص الشبكة شغال (لحد دقيقة)..."))
        bg {
            val txt = try { Net.selfTest() } catch (e: Throwable) { "Test failed: " + e.javaClass.simpleName + " " + e.message }
            ui.post {
                val tv = TextView(this); tv.text = txt; tv.textSize = 17f; tv.setTextColor(0xFF000000.toInt()); tv.setBackgroundColor(0xFFFFFFFF.toInt()); tv.setPadding(28, 20, 28, 20)
                val sv = android.widget.ScrollView(this); sv.addView(tv)
                AlertDialog.Builder(this).setTitle(t("Network test", "فحص الشبكة")).setView(sv).setPositiveButton("OK", null).show()
                status(t("Network test done", "فحص الشبكة خلص"))
            }
        }
    }

    private fun voiceTestDialog() {
        voice.playClips(listOf("d200", "turn_right", "cam_80"), voiceMode() == 1, true)
        status(t("Playing the voice test...", "بنجرّب الصوت..."))
        ui.postDelayed({
            val tvS = TextView(this); tvS.text = voice.report(); tvS.textSize = 22f; tvS.setTextColor(0xFF000000.toInt()); tvS.setBackgroundColor(0xFFFFFFFF.toInt()); tvS.setPadding(32, 24, 32, 24)
            val sv = android.widget.ScrollView(this); sv.addView(tvS)
            AlertDialog.Builder(this).setTitle(t("Voice test", "تجربة الصوت")).setView(sv).setPositiveButton("OK", null).show()
        }, 7000)
    }

    /** Speaks the upcoming maneuver: once when it becomes current (with distance), again at ~80 m ("now"). */
    private fun speakGuidance(nxt: RStep, stepIdx: Int, distToNext: Double) {
        val mode = voiceMode(); if (mode == 0) return
        val ar = mode == 1
        val man = ClipPlan.maneuver(nxt)
        if (stepIdx != spokenStep) {
            spokenStep = stepIdx; spokenNear = false
            val dk = ClipPlan.distKey(distToNext)
            voice.playClips(if (dk != null) listOf(dk, man) else listOf(man), ar)
        } else if (!spokenNear && distToNext <= 80) {
            spokenNear = true
            voice.playClips(listOf("now", man), ar)
        }
    }

    // ---------- battery telemetry (read-only; a failed read is "unreadable", never zero) ----------

    private var battDialog: AlertDialog? = null
    private var battTv: TextView? = null
    private var lowBattWarned = false
    private var lastBatt: Battery.Reading? = null
    private lateinit var battChip: TextView

    private fun battAlertPct(): Float = prefs.getFloat("battery.low", 20f)
    private fun battAlertLabel(): String = when (battAlertPct()) { 0f -> t("OFF", "مقفول"); 15f -> "15%"; else -> "20%" }
    private fun cycleBattAlert() {
        val next = when (battAlertPct()) { 20f -> 15f; 15f -> 0f; else -> 20f }
        prefs.edit().putFloat("battery.low", next).apply()
    }

    /** Slow poll (30 s). Everything inside Battery.read is try/catch, so navigation can never break here. */
    private val battTick = object : Runnable {
        override fun run() {
            bg {
                val r = try { Battery.read(this@MapActivity) } catch (_: Throwable) { null }
                if (r != null) ui.post { onBatt(r) }
            }
            ui.postDelayed(this, 30_000)
        }
    }

    private fun onBatt(r: Battery.Reading) {
        lastBatt = r
        updateBattChip(r)
        val soc = r.socPct
        val th = battAlertPct()
        if (soc != null && th > 0f) {
            if (soc <= th && !lowBattWarned && r.charging != true) {
                lowBattWarned = true
                AlertDialog.Builder(this)
                    .setTitle(t("Battery low: ", "البطارية ضعيفة: ") + soc.toInt() + "%")
                    .setMessage(t("Look for a charger?", "ندور على شاحن؟"))
                    .setPositiveButton(t("Nearest charger", "أقرب شاحن")) { _, _ -> nearestChargerDialog() }
                    .setNegativeButton(t("Later", "بعدين"), null)
                    .show()
            } else if (soc > th + 5f) lowBattWarned = false
        }
        refreshBattDialog()
    }

    /** Small chip under the street name: charge and range while driving. Red at/below the alert threshold. */
    private fun updateBattChip(r: Battery.Reading) {
        if (!::battChip.isInitialized) return
        val soc = r.socPct; val km = r.rangeKm
        if (soc == null && km == null) { battChip.visibility = View.GONE; return }
        val txtB = StringBuilder()
        if (soc != null) txtB.append(soc.toInt()).append('%')
        if (km != null) { if (txtB.isNotEmpty()) txtB.append("  ·  "); txtB.append(km).append(" km") }
        battChip.text = txtB.toString()
        val th = battAlertPct()
        battChip.setTextColor(if (soc != null && th > 0f && soc <= th) 0xFFD93025.toInt() else 0xFF222222.toInt())
        battChip.visibility = View.VISIBLE
    }

    /** Read-only diagnostic: every value the car exposes, its source, or "unreadable". */
    private fun batteryDialog() {
        val tv = TextView(this).apply { textSize = 19f; setPadding(dp(24), dp(16), dp(24), dp(8)) }
        battTv = tv
        battDialog = AlertDialog.Builder(this)
            .setTitle(t("Battery diagnostic", "فحص البطارية"))
            .setView(tv)
            .setPositiveButton(t("Close", "إغلاق"), null)
            .create()
        battDialog?.setOnDismissListener { battDialog = null; battTv = null }
        battDialog?.show()
        refreshBattDialog()
        bg { val r = try { Battery.read(this) } catch (_: Throwable) { null }; if (r != null) ui.post { onBatt(r) } }
    }

    private fun refreshBattDialog() {
        if (battDialog == null) return
        val unread = t("unreadable", "مش متاح")
        val r = lastBatt
        val sb = StringBuilder()
        if (r == null) sb.append(t("Reading...", "بنقرا..."))
        else {
            sb.append(t("Battery: ", "البطارية: ")).append(r.socPct?.let { it.toInt().toString() + "%" } ?: unread).append("\n")
            sb.append(t("Range: ", "المدى: ")).append(r.rangeKm?.let { "$it km" } ?: unread).append("\n")
            sb.append(t("Charging: ", "الشحن: ")).append(if (r.charging == null) unread else if (r.charging == true) t("yes", "أيوه") else t("no", "لا")).append("\n")
            sb.append(t("Power: ", "القدرة: ")).append(r.chargePowerKw?.let { String.format(Locale.US, "%.1f kW", it) } ?: unread).append("\n")
            sb.append("\n").append(t("sources soc/range/power: ", "المصادر soc/range/power: "))
                .append(r.socSource.ifEmpty { "-" }).append(" / ").append(r.rangeSource.ifEmpty { "-" }).append(" / ").append(r.powerSource.ifEmpty { "-" })
        }
        battTv?.text = sb.toString()
    }

    /** First launch: what the app needs, then a check that the three data files are actually here. */
    private fun maybeFirstRun() {
        if (isFinishing || prefs.getBoolean("intro.seen", false)) return
        prefs.edit().putBoolean("intro.seen", true).apply()
        AlertDialog.Builder(this).setTitle(t("Welcome to MG4 Navigator", "أهلاً بك في MG4 Navigator"))
            .setMessage(t(
                "Map, search and navigation all work offline, with no internet, as long as 3 data files are on the unit or a USB stick, all in the same folder:\n\negypt.mbtiles - the map\negypt.mroute - navigation\negypt.msearch - search\n\nThe next screen checks they are here.",
                "الخريطة والبحث والملاحة شغالين أوفلاين من غير إنترنت، بس محتاجين 3 ملفات بيانات على الجهاز أو على الفلاشة، كلهم في نفس الفولدر:\n\negypt.mbtiles\negypt.mroute\negypt.msearch\n\nالشاشة اللي جاية بتتأكد إنهم موجودين."))
            .setPositiveButton(t("Next", "التالي")) { _, _ -> showDataFiles() }
            .setNegativeButton(t("Skip", "تخطي"), null)
            .show()
    }

    /** The biggest data file with this extension the app can see, two folder levels deep (same scan as routing). */
    private fun findDataFile(ext: String): File? {
        val found = ArrayList<File>()
        fun take(f: File?) { try { if (f != null && f.isFile && f.name.endsWith(ext, true) && f.length() > 100_000) found.add(f) } catch (_: Throwable) {} }
        for (d in OfflineMap.dirs(this)) {
            val subs = ArrayList<File>()
            try { d.listFiles()?.forEach { if (it.isDirectory) subs.add(it) else take(it) } } catch (_: Throwable) {}
            for (sd in subs) try { sd.listFiles()?.forEach { take(it) } } catch (_: Throwable) {}
        }
        return found.distinctBy { it.absolutePath }.maxByOrNull { it.length() }
    }

    /** Found/missing report for egypt.mbtiles + egypt.mroute + egypt.msearch. Used by first run and by Advanced. */
    private fun showDataFiles() {
        status(t("Checking data files...", "بنفحص ملفات البيانات..."))
        bg {
            val rep = ArrayList<Triple<String, Boolean, String>>()
            for (e in listOf(".mbtiles" to "egypt.mbtiles", ".mroute" to "egypt.mroute", ".msearch" to "egypt.msearch")) {
                val f = findDataFile(e.first)
                rep.add(Triple(e.second, f != null, if (f != null) (f.length() / 1_000_000).toString() + " MB" else ""))
            }
            ui.post {
                if (isFinishing) return@post
                val sb = StringBuilder()
                var missing = 0
                for (r in rep) {
                    sb.append(r.first).append("  ...  ")
                    if (r.second) sb.append(t("found", "موجود")).append(" (").append(r.third).append(")")
                    else { sb.append(t("MISSING", "مش موجود")); missing++ }
                    sb.append("\n")
                }
                sb.append("\n").append(t(
                    if (missing == 0) "All set: map, search and navigation will work offline." else "Copy the missing files into one folder (MG4Nav or Download on the unit, or on a USB stick), then check again from More > Advanced.",
                    if (missing == 0) "تمام، الملفات كلها موجودة: الخريطة والبحث والملاحة هيشتغلوا أوفلاين." else "انسخ الملفات الناقصة في نفس الفولدر (MG4Nav أو Download على الجهاز، أو على الفلاشة)، وبعدين أعد الفحص من: المزيد > متقدم."))
                AlertDialog.Builder(this@MapActivity).setTitle(t("Data files", "ملفات البيانات"))
                    .setMessage(sb.toString())
                    .setPositiveButton(t("Done", "تمام"), null)
                    .setNeutralButton(t("Check again", "أعد الفحص")) { _, _ -> showDataFiles() }
                    .show()
            }
        }
    }

    /** Recent destinations, newest first: name + point, kept in prefs (max 8). */
    private fun recents(): MutableList<Triple<String, Double, Double>> {
        val out = ArrayList<Triple<String, Double, Double>>()
        try {
            for (ln in (prefs.getString("recents.v1", "") ?: "").split("\n")) {
                val i = ln.indexOf('\t'); if (i <= 0) continue
                val c = ln.substring(0, i).split(",")
                if (c.size == 2) out.add(Triple(ln.substring(i + 1), c[0].toDouble(), c[1].toDouble()))
            }
        } catch (_: Throwable) {}
        return out
    }

    private fun addRecent(name0: String, p: Pt) {
        try {
            val nm = name0.replace('\t', ' ').replace('\n', ' ').trim()
            if (nm.isEmpty()) return
            val list = recents()
            val it = list.iterator()
            while (it.hasNext()) { val r = it.next(); if (r.first.equals(nm, ignoreCase = true) || (abs(r.second - p.lat) < 0.001 && abs(r.third - p.lon) < 0.001)) it.remove() }
            list.add(0, Triple(nm, p.lat, p.lon))
            while (list.size > 8) list.removeAt(list.size - 1)
            prefs.edit().putString("recents.v1", list.joinToString("\n") { "" + it.second + "," + it.third + "\t" + it.first }).apply()
        } catch (_: Throwable) {}
    }

    /** Item 16: delete one recent by name, or wipe the whole recents list. Saved places (Home/Work/pins) live in other keys and are never touched. */
    private fun removeRecent(nm: String) {
        try {
            val list = recents()
            val it = list.iterator()
            while (it.hasNext()) { if (it.next().first.equals(nm, ignoreCase = true)) it.remove() }
            prefs.edit().putString("recents.v1", list.joinToString("\n") { e -> "" + e.second + "," + e.third + "\t" + e.first }).apply()
        } catch (_: Throwable) {}
    }
    private fun clearRecents() { prefs.edit().putString("recents.v1", "").apply() }

    private fun confirmDeleteRecent(nm: String, after: () -> Unit) {
        AlertDialog.Builder(this).setTitle(t("Delete this recent place?", "تمسح المكان ده من الأماكن الأخيرة؟"))
            .setMessage(nm)
            .setPositiveButton(t("Delete", "امسح")) { _, _ -> removeRecent(nm); refreshQuickStrip(); status(t("Removed from recents", "اتمسح من الأماكن الأخيرة")); after() }
            .setNegativeButton(t("Cancel", "إلغاء"), null).show()
    }
    private fun confirmClearRecents(after: () -> Unit) {
        AlertDialog.Builder(this).setTitle(t("Clear all recent places?", "تمسح كل الأماكن الأخيرة؟"))
            .setMessage(t("Saved places (Home, Work, pins) are kept.", "الأماكن المحفوظة (البيت، الشغل، البنزينات) هتفضل زي ما هي."))
            .setPositiveButton(t("Clear all", "امسح الكل")) { _, _ -> clearRecents(); refreshQuickStrip(); status(t("Recents cleared", "اتمسحت الأماكن الأخيرة")); after() }
            .setNegativeButton(t("Cancel", "إلغاء"), null).show()
    }

    /** Home, Work and the three most recent destinations as one-tap chips under the search box. */
    private fun refreshQuickStrip() {
        val qs = quickStrip ?: return
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        var n = 0
        fun chip(label: String, long: (() -> Unit)? = null, f: () -> Unit) {
            val b = Button(this).apply {
                text = label; isAllCaps = false; setTextColor(0xFF333333.toInt()); typeface = Typeface.DEFAULT_BOLD
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, pxm(24).toFloat())
                background = roundedM(Color.WHITE, pxm(40)); minHeight = 0; minWidth = 0
                setPadding(pxm(28), 0, pxm(28), 0); setOnClickListener { f() }
                if (long != null) setOnLongClickListener { long(); true }
            }
            row.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, pxm(72)).apply { setMargins(0, 0, pxm(12), 0) })
            n++
        }
        val home = savedGet("home"); val work = savedGet("work")
        if (home != null) chip("\uD83C\uDFE0 " + t("Home", "البيت")) { routeTo(home, false, t("Home", "البيت")) }
        if (work != null) chip("\uD83C\uDFE2 " + t("Work", "الشغل")) { routeTo(work, false, t("Work", "الشغل")) }
        // 1.43: a recent that IS the saved Home or Work must not be drawn a second time next to its own chip.
        fun savedPlace(p: Pt): Boolean = try {
            (home != null && Geo.dist(p, home) < 60.0) || (work != null && Geo.dist(p, work) < 60.0)
        } catch (_: Throwable) { false }
        val maxRec = if (home != null && work != null) 2 else 3
        for (r in recents().filter { !savedPlace(Pt(it.second, it.third)) }.take(maxRec))
            chip(r.first, { confirmDeleteRecent(r.first) {} }) { routeTo(Pt(r.second, r.third), false, r.first) }
        qs.removeAllViews()
        if (n > 0) qs.addView(row)
        qs.visibility = if (n == 0 || searchBox.visibility != View.VISIBLE) View.GONE else View.VISIBLE
    }

    /** Search that suggests places while he types, nearest first. */
    /** 1.41: search rows wrap to up to three lines instead of being clipped on a 1920x720 screen. */
    private inner class WrapAdapter(ctx: android.content.Context) : ArrayAdapter<String>(ctx, android.R.layout.simple_list_item_1) {
        override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
            val v = super.getView(position, convertView, parent)
            (v as? TextView)?.apply {
                maxLines = 3
                ellipsize = null
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(19).toFloat())
                setPadding(dp(8), dp(6), dp(8), dp(6))
            }
            return v
        }
    }

    private fun searchDialog(onPick: ((Pt, String) -> Unit)? = null) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(10), dp(18), dp(6)) }
        val et = EditText(this).apply {
            hint = t("Type a place: mall, street, district...", "اكتب مكان: مول، شارع، حي...")
            textSize = 24f; inputType = InputType.TYPE_CLASS_TEXT; setSingleLine()
            // 1.45: the keyboard's own Enter key submits the search, so it can go away and show the results.
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH or
                android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val list = ListView(this)
        val adapter = WrapAdapter(this)
        list.adapter = adapter
        box.addView(et)
        // 1.40: one visible control: Auto / Offline only / Online only. Tap cycles; the label shows the active mode.
        val modeBtn = Button(this).apply {
            isAllCaps = false; textSize = 20f; minHeight = 0
            text = t("Search mode: ", "وضع البحث: ") + searchModeLabel()
        }
        box.addView(modeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Category chips: one tap searches the Arabic generic word, which matches the Arabic-dominant index best.
        val cats = listOf(
            t("Pharmacy", "صيدلية") to "صيدلية", t("Hospital", "مستشفى") to "مستشفى",
            t("Petrol", "بنزين") to "بنزين", t("Restaurant", "مطعم") to "مطعم",
            t("Cafe", "كافيه") to "كافيه", t("Mall", "مول") to "مول",
            t("Supermarket", "سوبر ماركت") to "سوبر ماركت", t("Hotel", "فندق") to "فندق",
            t("Mosque", "مسجد") to "مسجد", t("School", "مدرسة") to "مدرسة")
        val catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, q0) in cats) {
            catRow.addView(Button(this).apply {
                text = label; isAllCaps = false; textSize = 20f; minHeight = 0; minWidth = 0
                setPadding(dp(16), dp(2), dp(16), dp(2))
                setOnClickListener { et.setText(q0); et.setSelection(q0.length) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(4), dp(6), dp(4), dp(2)) })
        }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(catRow) })
        // 1.45: the list gets the height the screen really has left (the old dp(430) was clipped on the unit),
        // so the whole result set is reachable by scrolling.
        val screenH = resources.displayMetrics.heightPixels
        box.addView(list, LinearLayout.LayoutParams.MATCH_PARENT, (screenH * 0.52f).toInt())
        val clearBtn = Button(this).apply {
            text = t("Clear recent places", "مسح الأماكن الأخيرة"); isAllCaps = false; textSize = 20f
            setTextColor(0xFFB00020.toInt()); minHeight = 0
            visibility = View.GONE
        }
        box.addView(clearBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(8), 0, 0) })
        val dlg = AlertDialog.Builder(this).setTitle(t("Search", "بحث")).setView(box).setNegativeButton(t("Close", "إغلاق"), null).create()
        var token = 0
        var items: List<Net.Suggest> = emptyList()
        var recentsMode = true
        fun titleNow(src: Int) {
            val base = t("Search", "بحث") + "  \u00b7  " + searchModeLabel()
            dlg.setTitle(if (src == 0) base else base + "  \u00b7  " + (if (src == 1) t("offline", "أوفلاين") else t("online", "أونلاين")))
        }
        fun showRecents() {
            recentsMode = true
            items = recents().map { Net.Suggest(it.first, "", Pt(it.second, it.third), 0.0) }
            adapter.clear()
            for (r0 in items) adapter.add("\uD83D\uDD58  " + r0.name)
            if (items.isEmpty()) adapter.add(t("Type at least 2 letters, or tap a category", "اكتب حرفين على الأقل، أو اضغط تصنيف"))
            clearBtn.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            titleNow(0)
        }
        // 1.40: offline first; when the offline data cannot answer and there is internet, the same query goes online.
        // Each row carries the mark of the source that answered, and the title says it too, so one photo is enough.
        fun runSearch(q: String) {
            token++; val my = token
            if (q.length < 2) { showRecents(); return }
            ui.postDelayed({
                if (my != token) return@postDelayed
                bg {
                    if (my != token) return@bg
                    var err: String? = null
                    var errKind = -1
                    try { checkData() } catch (_: Throwable) {}
                    val near = lastFix ?: map?.cameraPosition?.target?.let { Pt(it.latitude, it.longitude) }
                    val mode = searchMode
                    var src = 0
                    var res: List<Net.Suggest> = emptyList()
                    if (mode != 2) {
                        try {
                            res = OfflineSearch.search(q, near, 8).map { h ->
                                Net.Suggest(h.name, PoiKind.label(h.subtype, ar), h.pt, h.distKm)
                            }
                            if (res.isNotEmpty()) src = 1
                        } catch (_: Throwable) { res = emptyList() }
                    }
                    if (res.isEmpty() && mode != 1 && (mode == 2 || netUp())) {
                        try {
                            val on = Net.suggest(q, near, 8, country.code)
                            if (on.isNotEmpty()) { res = on; src = 2 }
                        } catch (e: Net.SearchError) { err = e.host + ": " + e.detail; errKind = e.kind }
                        catch (e: Exception) { err = e.message ?: e.javaClass.simpleName; errKind = 0 }
                    }
                    ui.post {
                        if (my != token) return@post
                        recentsMode = false
                        clearBtn.visibility = View.GONE
                        items = res
                        adapter.clear()
                        val mark = if (src == 1) "\u2B07  " else if (src == 2) "\u2601  " else ""
                        for (r in res) adapter.add(mark + r.name + (if (r.detail.isEmpty()) "" else "  \u00b7  " + r.detail.take(60)) +
                            (if (r.src.isNotEmpty()) "  \u00b7  " + r.src else "") +
                            (if (r.distKm > 0) String.format(Locale.US, "   %.1f km", r.distKm) else ""))
                        if (res.isEmpty()) adapter.add(when {
                            mode == 1 -> t("Offline data has no match for this. Tap the search mode button and pick Auto or Online.",
                                "مفيش نتيجة أوفلاين للبحث ده. اضغط زر وضع البحث واختار تلقائي أو أونلاين.")
                            err != null -> {
                                val e0 = err ?: ""
                                when (errKind) {
                                    2 -> t("No results for \"$q\"", "مفيش نتايج لـ \"$q\"")
                                    1 -> t("The search server refused the request. Try again in a minute.", "سيرفر البحث رفض الطلب. جرّب تاني بعد دقيقة.")
                                    else -> t("No internet: can't reach the search server. Check the hotspot.",
                                        "مفيش إنترنت: مش قادر أوصل لسيرفر البحث. اتأكد من الهوت سبوت.") + (if (e0.isEmpty()) "" else "  (" + e0.take(50) + ")")
                                }
                            }
                            mode == 0 && !netUp() -> t("Not in the offline data, and no internet. Connect the phone hotspot and try again.",
                                "مش موجود أوفلاين، ومفيش إنترنت. وصّل هوت سبوت الموبايل وجرّب تاني.")
                            else -> t("No results for \"$q\"", "مفيش نتايج لـ \"$q\"")
                        })
                        // 1.44: when TomTom's quota is gone, say it once instead of leaving him wondering why results thinned.
                        if (res.isEmpty() && Places.lastNote.isNotEmpty()) adapter.add("\u26A0  " + Places.lastNote)
                        titleNow(src)
                    }
                }
            }, 350)
        }
        modeBtn.setOnClickListener {
            searchMode = (searchMode + 1) % 3
            prefs.edit().putInt("srch.mode", searchMode).apply()
            modeBtn.text = t("Search mode: ", "وضع البحث: ") + searchModeLabel()
            runSearch(et.text.toString().trim())
        }
        clearBtn.setOnClickListener { confirmClearRecents { showRecents() } }
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { runSearch(s?.toString()?.trim() ?: "") }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        // 1.45: Enter submits and puts the soft keyboard away; tapping the field brings it back.
        fun keyboard(show: Boolean) {
            try {
                val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                if (show) { et.requestFocus(); imm.showSoftInput(et, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }
                else imm.hideSoftInputFromWindow(et.windowToken, 0)
            } catch (_: Throwable) {}
        }
        et.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                runSearch(et.text.toString().trim())
                keyboard(false)
                list.requestFocus()
                true
            } else false
        }
        et.setOnClickListener { keyboard(true) }
        list.setOnItemClickListener { _, _, pos, _ ->
            val it = items.getOrNull(pos) ?: return@setOnItemClickListener
            dlg.dismiss(); if (onPick != null) onPick(it.pt, it.name) else routeTo(it.pt, false, it.name)
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            if (!recentsMode) return@setOnItemLongClickListener false
            val it = items.getOrNull(pos) ?: return@setOnItemLongClickListener false
            confirmDeleteRecent(it.name) { showRecents() }; true
        }
        showRecents()
        dlg.show()
        // 1.45: if the dialog still came out taller than the screen, the list gives the difference back, so the
        // bottom rows are never cut off.
        ui.post {
            try {
                val over = (dlg.window?.decorView?.height ?: 0) - resources.displayMetrics.heightPixels
                if (over > 0) {
                    list.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        maxOf(dp(150), list.height - over - dp(10)))
                    list.requestLayout()
                }
            } catch (_: Throwable) {}
        }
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
        val items = arrayOf(t("Offline map file: re-scan", "ملف الخريطة أوفلاين: إعادة فحص"), t("Offline map file: choose file (copies into the app)", "ملف الخريطة أوفلاين: اختار ملف (بيتنسخ جوه التطبيق)"),
                t("Offline routing: check it now", "التوجيه أوفلاين: افحصه دلوقتي")) +
            areas.map { t("Online download: ", "تحميل أونلاين: ") + it.name }.toTypedArray() +
            arrayOf(t("Delete downloaded online maps", "امسح الخرايط اللي اتحمّلت اونلاين"))
        AlertDialog.Builder(this).setTitle(OfflineMap.info + "\n" + OfflineRouting.info)
            .setItems(items) { _, i ->
                when (i) {
                    0 -> { OfflineRouting.start(this); if (OfflineMap.start(this)) { loadStyle() }; status(OfflineMap.info + " | " + OfflineRouting.info) }
                    1 -> pickMapFile()
                    2 -> {
                        status(t("Checking offline routing...", "بنفحص التوجيه أوفلاين..."))
                        bg {
                            val rep = OfflineRouting.diagnose(this, Pt(30.0444, 31.2357), Pt(30.0600, 31.3300))
                            ui.post { AlertDialog.Builder(this).setTitle(t("Offline routing", "التوجيه أوفلاين")).setMessage(rep)
                                .setPositiveButton(t("OK", "حسناً"), null).show() }
                        }
                    }
                    items.size - 1 -> deleteOffline()
                    else -> downloadArea(areas[i - 3])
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
        if (chargers.isEmpty()) { status(t("No charger data for ${country.name} yet", "مفيش بيانات شواحن لـ${arCountry(country.code)} لحد الآن")); return }
        val from = lastFix ?: run {
            val c = map?.cameraPosition?.target
            if (c != null) { status(t("No GPS fix: using the map centre", "مفيش GPS: بنستخدم وسط الخريطة")); Pt(c.latitude, c.longitude) } else return
        }
        val pool = chargers.filter { it.compatible && (!dcOnly || it.hasDc) }
        val r = route
        val along = if (r != null && r.pts.size > 1) alongRoute(pool, r.pts, 8) else emptyList()
        val labels: Array<String>
        val targets: List<Charger>
        if (along.isNotEmpty()) {
            targets = along.map { it.first }
            labels = along.map { (c, off, pos) ->
                String.format(Locale.US, "%.1f km  ", pos / 1000) + c.title.take(36) +
                    (if (c.hasDc) "  DC" else "") + "\n" + c.describe() +
                    String.format(Locale.US, "  ·  %.1f km off route", off / 1000)
            }.toTypedArray()
        } else {
            val list = Chargers.nearest(pool, from, 6)
            targets = list.map { it.first }
            labels = list.map { (c, d) ->
                val km = String.format(Locale.US, "%.1f km", d / 1000)
                "$km  ${c.title.take(36)}${if (c.town.isNotBlank()) ", ${c.town}" else ""}" +
                    (if (c.hasDc) "  DC" else "") + "\n${c.describe()}"
            }.toTypedArray()
        }
        nearChg = targets; drawNearChargers()
        val base = if (along.isNotEmpty()) t("Chargers along the route (up to 5 km off)", "شواحن على الطريق (لحد 5 كم بعيد)")
                   else t("Nearest chargers (straight line, Type 2 / CCS2)", "أقرب الشواحن (خط مستقيم، Type 2 / CCS2)")
        AlertDialog.Builder(this).setTitle(base + (if (dcOnly) t("  ·  DC only", "  ·  DC فقط") else ""))
            .setItems(labels) { _, i -> routeTo(targets[i].pt, false, targets[i].title.ifBlank { t("Charger", "شاحن") }) }
            .setNeutralButton(if (dcOnly) t("DC only: ON", "DC فقط: شغال") else t("DC only: OFF", "DC فقط: مقفول")) { _, _ ->
                dcOnly = !dcOnly; prefs.edit().putBoolean("dconly", dcOnly).apply(); drawChargers(); nearestChargerDialog()
            }
            .setNegativeButton(t("Cancel", "إلغاء"), null).show()
    }


    private var probeOn = false

    /**
     * 1.44 (item 28): read-only sweep of the candidate vehicle values for 60 s. Nothing is written to the car. The report
     * stays on screen afterwards, so one photo answers whether the car publishes a traffic-sign value at all.
     */
    private fun signProbeDialog() {
        if (probeOn) { status(t("The probe is already running.", "الفحص شغال بالفعل.")); return }
        val tv = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(21).toFloat())
            setTextColor(0xFFE8EAED.toInt()); setPadding(dp(16), dp(12), dp(16), dp(12))
            text = t("Starting the 60 second sweep.\nDrive past one 50 or 60 sign with this open, then photograph this screen.",
                "بنبدأ فحص ٦٠ ثانية.\nعدّي جنب لوحة ٥٠ أو ٦٠ والسكرين دي مفتوحة، وبعدها صوّر الشاشة.")
        }
        val sv = android.widget.ScrollView(this).apply { addView(tv) }
        val d = android.app.AlertDialog.Builder(this).setTitle(t("Speed-sign probe", "فحص لوحة السرعة"))
            .setView(sv).setPositiveButton(t("Close", "قفل"), null).create()
        d.setOnDismissListener { probeOn = false }
        probeOn = true
        d.show()
        SignProbe.run(this, 60,
            { line -> ui.post { if (probeOn) tv.text = line } },
            { done -> ui.post { if (probeOn) tv.text = done } })
    }

    private fun helpDialog() {
        if (ar) {
            AlertDialog.Builder(this).setTitle("مساعدة").setMessage(
                "الخريطة والبحث والملاحة كلهم شغالين أوفلاين من غير إنترنت، من ملفات egypt الثلاثة (اتأكد منهم: المزيد > متقدم > فحص ملفات البيانات).\n" +
                "الإنترنت محتاجه بس لـ: " + (if (false) "" else "شكل القمر الصناعي وطبقة المرور، ") + "تحميل خرايط أوفلاين إضافية.\n\n" +
                "1. ابحث أو اضغط طويل على الخريطة تختار الوجهة، وبعدين اضغط ابدأ.\n" +
                "2. زرار الخطوات بيعرض كل لفات الطريق قبل ما تتحرك.\n" +
                "3. الإرشاد الصوتي من المزيد > متقدم (English / مقفول، وعربي بيظهر بس لو الوحدة فيها صوت عربي متثبت).\n" +
                "4. علامة البطارية تحت اسم الشارع بتوريك النسبة والمدى من العربية نفسها. تنبيه البطارية الضعيفة (20% أو 15%) من متقدم، وبيقترح أقرب شاحن.\n" +
                "5. والعربية واقفة: جرّب محاكاة x1 أو x5 من متقدم.\n" +
                "6. على الطريق: الراكب هو اللي يحدد المسار، السواق ما يلمسش الشاشة. إيقاف بينهي الإرشاد. لو العداد علّق: اعمل force-stop للتطبيق واقفل الكونتاكت وافتحه.\n\n" +
                "بيانات الخريطة: \u00a9 مساهمو OpenStreetMap وOpenFreeMap. صور القمر الصناعي: EOxCloudless https://cloudless.eox.at by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2025)، برخصة CC BY-NC-SA 4.0 (استخدام غير تجاري). الشواحن: Open Charge Map (CC BY 4.0) وOpenStreetMap. المرور: TomTom بمفتاحك. توفر الشواحن مش لحظي."
            ).setPositiveButton("حسناً", null).show()
            return
        }
        AlertDialog.Builder(this).setTitle("Help").setMessage(
            "Map, search and navigation all work offline, with no internet, from the 3 egypt data files (check: More > Advanced > Data files check).\n" +
            "Internet is only needed for: online search and routing when the offline files have no answer, downloading extra offline areas, the satellite style, and the traffic layer if you enter your own TomTom key.\n\n" +
            "1. Search or long-press the map to pick a destination, then press Start.\n" +
            "2. The Steps button lists every turn before you set off.\n" +
            "3. Voice guidance is in More > Advanced: Arabic or English, or off. The clips are built into the app, so no voice engine is needed on the unit.\n" +
            "4. The battery chip under the street name shows charge and range from the car itself. The low-battery alert (20% or 15%) is in Advanced and offers the nearest charger.\n" +
            "5. Parked: try Simulate x1 or x5 in Advanced.\n" +
            "6. Speed camera warnings (banner + beep) come from the same map data; toggle in Advanced. Charger data updates (Open Charge Map) are in Advanced too.\n" +
            "6. On the road: the passenger sets the route, the driver does not touch the screen. Stop ends guidance. If the cluster stays stuck: force-stop the app and cycle ignition.\n\n" +
            "Voice prompts: Arabic voice trained on ClArTTS (CC BY 4.0, clartts.com); English voice from the Piper voice datasets (CC0); both generated with Piper (github.com/OHF-Voice/piper1-gpl).\n" +
            "Map data: \u00a9 OpenStreetMap contributors, OpenFreeMap. Satellite imagery: EOxCloudless https://cloudless.eox.at by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2025), under CC BY-NC-SA 4.0 (non-commercial). Chargers: Open Charge Map (CC BY 4.0) and OpenStreetMap. Traffic: TomTom, with your own key. Charger availability is not live."
        ).setPositiveButton("OK", null).show()
    }

    /**
     * Item 13 experiment (personal build): immersive-sticky over the top status bar AND the left
     * dock. If the dock is the system navigation bar it hides and returns on an edge swipe; if it
     * is the car launcher's own window it stays and nothing breaks. LAYOUT_NO_LIMITS lets our
     * window paint under bars that report insets on this ROM.
     */
    @Suppress("DEPRECATION")
    private fun applyFullscreen() {
        try {
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        } catch (_: Throwable) {}
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFullscreen()
    }

    // ---------- lifecycle ----------
    override fun onStart() { super.onStart(); mapView.onStart() }
    override fun onResume() { super.onResume(); mapView.onResume() }
    override fun onPause() { mapView.onPause(); super.onPause() }
    override fun onStop() { mapView.onStop(); super.onStop() }
    override fun onLowMemory() { super.onLowMemory(); mapView.onLowMemory() }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); mapView.onSaveInstanceState(o) }
    override fun onDestroy() {
        try { dnExec.shutdownNow() } catch (_: Throwable) {}
        try { mediaRx?.let { unregisterReceiver(it) } } catch (_: Throwable) {}
        alive = false
        try { voice.shutdown() } catch (_: Throwable) {}
        try { toneG?.release() } catch (_: Throwable) {}
        toneG = null
        ui.removeCallbacksAndMessages(null)
        try { (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(locListener) } catch (_: Exception) {}
        if (client.isConnected && !navigating) feeder.end()
        client.unbind()
        mapView.onDestroy()
        io.shutdownNow()
        super.onDestroy()
    }
}
