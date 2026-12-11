package com.mkilany.mg4nav

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter

/**
 * Item 24: cluster centre-square test. Runs as a foreground service so the window survives Home / app switches.
 * Draws our own window on Android display 1 over the cluster's 260 px square (recipe from DiPlay-MG4-Plus, car-tested on SWI68 R59).
 * Test only: coloured box + live counter + the cluster page number + one live map frame.
 */
class ClusterSquareService : Service() {
    /** 1.45: the turn card, written by MapActivity from its own route. Nothing in it comes from the car. */
    class Card(val icon: Int, val glyph: String, val distM: Int, val street: String, val then: String,
               val remM: Int, val remMin: Int, val eta: String, val ar: Boolean)

    companion object {
        @Volatile var running = false
        @Volatile var state = "not started"
        @Volatile var lat = 30.0444
        @Volatile var lon = 31.2357
        @Volatile var bearing = 0.0
        /** True = real mini-map, false = the old test box. Set before start. */
        @Volatile var mini = false
        @Volatile var speedMps = 0.0
        @Volatile var actFix = 0L
        @Volatile var fixTime = 0L
        @Volatile var styleName = "clean"
        @Volatile var routePts: List<Pt>? = null
        @Volatile var card: Card? = null
        /** 1.45: what the frame really used, measured from the rendered projection, not from what we asked for. */
        @Volatile var pitchAsked = 0.0
        @Volatile var pitchRead = -1.0
        @Volatile var frameRatio = -1.0
        /** 1.48: how long the last frame took, and which attempt produced it, for the Cluster settings tab. */
        @Volatile var frameMs = 0L
        @Volatile var squareStyle = ""
        /** 1.52: which renderer is drawing the square right now: mapview, painted, or the snapshot ladder label. */
        @Volatile var renderer = "snapshot"
        /** 1.52: the tilt the live map is using, so Settings can report it without a snapshot to measure. */
        @Volatile var liveTilt = 0.0

        private const val CH = "csq"
        private const val SQUARE = 260
        /** 1.45: 50 degrees, with the lead cut so the car stays clear of the turn card at the bottom. */
        private const val TILT_DEG = 50.0
        private const val LEAD_TILT_M = 22.0
        private const val LEAD_FLAT_M = 60.0
        private const val CARD_TOP = 186f
        /** 1.46: a snapshot that has not handed back a frame in this long is treated as stalled, not slow. */
        /** 1.48: the renderer only draws once every tile of the view has loaded, and a tilted view has many. 1.46 gave
         *  it 2.5 s and cancelled a frame that was still loading. A working frame in 1.47 arrived inside 6 s. */
        private const val STALL_MS = 12000L
        private val FOCAL = (SQUARE / 2.0) / Math.tan(Math.toRadians(36.87 / 2))
        private const val ML = 424
        private const val MT = 32

        /** 1.50: guidance ended. The card and the route line are drawn by us, so ending guidance has to clear them
         *  here as well as on the car's own page. clearAt makes the square repaint at once instead of waiting for its
         *  next scheduled frame, so the last instruction does not sit on the cluster after Stop. */
        @Volatile var clearAt = 0L
        fun clearGuidance() {
            card = null
            routePts = null
            clearAt = System.currentTimeMillis()
        }
        fun startMini(ctx: Context) { mini = true; launch(ctx, true) }
        fun start(ctx: Context) { mini = false; launch(ctx, false) }
        private fun launch(ctx: Context, wantMini: Boolean) {
            val i = Intent(ctx, ClusterSquareService::class.java).putExtra("mini", wantMini)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, ClusterSquareService::class.java)) }
    }

    private val main = Handler(Looper.getMainLooper())
    private var windows: WindowManager? = null
    private var root: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var shownX = 0
    private var shownY = 0
    private var tv1: TextView? = null
    private var tv2: TextView? = null
    private var tv3: TextView? = null
    private var img: ImageView? = null
    private var box: LinearLayout? = null
    private var tick = 0
    @Volatile private var page: Int? = null
    private var poller: Handler? = null
    private var snapshotter: MapSnapshotter? = null
    private var snapBusy = false
    private var snapMsg = "map: waiting"
    private var alive = false
    private var mapOff = false
    private var mapErr = ""
    private var miniMode = false
    /** 1.45: the tilt the last frame used, so the overlay can foreshorten the arrow to match. */
    @Volatile private var tiltNow = true
    private var lm: LocationManager? = null
    private var errTv: TextView? = null
    private var lastSnapAt = 0L
    private var frames = 0
    private var msSum = 0L
    private var msLast = 0L
    private var reuseCount = 0
    private var snapStyle = ""
    private var lastBearing = 0.0
    private var visibleNow = true
    private val locL = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            speedMps = if (l.hasSpeed()) l.speed.toDouble() else speedMps
            fixTime = System.currentTimeMillis()
            if (System.currentTimeMillis() - actFix > 3000) {
                lat = l.latitude; lon = l.longitude
                if (l.hasBearing() && speedMps > 1.5) bearing = l.bearing.toDouble()
            }
        }
        @Deprecated("old") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        alive = true
        running = true
        state = "starting"
        miniMode = mini
        run {
            // a new build gets a fresh try: clear a stale crash flag once per app version
            val pf0 = getSharedPreferences("csq", Context.MODE_PRIVATE)
            val ver = try { packageManager.getPackageInfo(packageName, 0).versionCode } catch (_: Throwable) { -1 }
            if (pf0.getInt("guardVer", -2) != ver) pf0.edit().putInt("guardVer", ver).putBoolean("snapPending", false).putInt("strikes", 0).commit()
        }
        run {
            val pf1 = getSharedPreferences("csq", Context.MODE_PRIVATE)
            sessionStart = System.currentTimeMillis()
            val clean = pf1.getBoolean("cleanStop", true)
            logEv("service start; previous run " + (if (clean) "stopped cleanly" else "did NOT stop cleanly") + if (pf1.getBoolean("snapPending", false)) " (frame was in flight)" else "")
            pf1.edit().putBoolean("cleanStop", false).commit()
            if (pf1.getBoolean("snapPending", false)) {
                val st = pf1.getInt("strikes", 0) + 1
                pf1.edit().putInt("strikes", st).putBoolean("snapPending", false).commit()
                logEv("strike " + st + " of 3")
                if (st >= 3) {
                    mapOff = true
                    mapErr = "snapshot interrupted the app 3 times"
                    snapMsg = "map DISABLED: 3 interrupted runs. Settings > Reset map guard to retry"
                    logEv("map disabled")
                } else snapMsg = "map: retry after interrupted run (strike " + st + "/3)"
            }
        }
        if (miniMode) regLoc()
        try { startFg() } catch (e: Throwable) { state = "foreground failed: " + e.javaClass.simpleName }
        main.post { openWindow() }
    }

    private fun startFg() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val n: Notification = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CH, "Cluster square", NotificationManager.IMPORTANCE_MIN))
            Notification.Builder(this, CH).setContentTitle("MG4 Navigator").setContentText(if (miniMode) "Cluster mini-map running" else "Cluster square running").setSmallIcon(android.R.drawable.ic_menu_mapmode).build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setContentTitle("MG4 Navigator").setContentText(if (miniMode) "Cluster mini-map running" else "Cluster square running").setSmallIcon(android.R.drawable.ic_menu_mapmode).build()
        }
        startForeground(4401, n)
    }

    private fun regLoc() {
        try {
            val m = getSystemService(Context.LOCATION_SERVICE) as LocationManager; lm = m
            try { m.removeUpdates(locL) } catch (_: Throwable) {}
            for (pv in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) if (m.allProviders.contains(pv)) {
                try { m.requestLocationUpdates(pv, 1000L, 0f, locL, Looper.getMainLooper()) } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    private fun switchMode(req: Boolean) {
        logEv("mode switch to " + (if (req) "MINI" else "TEST"))
        miniMode = req; mini = req
        snapGen++
        try { snapshotter?.cancel() } catch (_: Throwable) {}
        snapshotter = null; snapBusy = false; snapStyle = ""; reuseCount = 0; frames = 0; msSum = 0; msLast = 0; lastSnapAt = 0L
        snapMsg = "map: waiting"; snapStartAt = 0L; firstSnapLogged = false
        forceFlat = false; selfPaint = false; stuckCount = 0
        renderedFrames = 0; mapStyleName = ""; mapPaused = true; mapStartedAt = 0L; overlayBmp = null
        ladderAdopted = false
        try { mapView?.onPause(); mapView?.onStop(); mapView?.onDestroy() } catch (_: Throwable) {}
        mapView = null; map = null
        if (req) renderer = "mapview" else renderer = "snapshot"
        getSharedPreferences("csq", Context.MODE_PRIVATE).edit().putBoolean("snapPending", false).commit()
        val r = root
        if (r != null) try { windows?.removeViewImmediate(r) } catch (_: Throwable) {}
        root = null; params = null; openWindowAgain = false
        if (req) regLoc() else try { lm?.removeUpdates(locL) } catch (_: Throwable) {}
        main.post { openWindow() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            if (intent != null && intent.hasExtra("mini")) {
                val req = intent.getBooleanExtra("mini", miniMode)
                if (req != miniMode && alive) switchMode(req)
            }
        } catch (t: Throwable) { logEv("onStartCommand " + t.javaClass.simpleName) }
        return START_NOT_STICKY
    }

    private fun openWindow() {
        try {
            val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val display = dm.getDisplay(1)
            if (display == null) { state = "FAIL step 1: no display 1 on this unit"; return }
            val size = Point()
            @Suppress("DEPRECATION") display.getRealSize(size)
            val side = minOf(SQUARE, size.x, size.y)
            shownX = if (size.x >= ML + side) ML + (size.x - ML - side) / 2 else (size.x - side) / 2
            shownY = if (size.y >= MT + side) MT + (size.y - MT - side) / 2 else (size.y - side) / 2
            val dctx = createDisplayContext(display)
            val wm = dctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val frame = FrameLayout(dctx)
            frame.setBackgroundColor(Color.BLACK)
            if (miniMode) {
                frame.setBackgroundColor(0xFF0C0C0C.toInt())
                var mv: org.maplibre.android.maps.MapView? = null
                try {
                    MapLibre.getInstance(applicationContext)
                    val opts = org.maplibre.android.maps.MapLibreMapOptions.createFromAttributes(dctx).textureMode(true)
                    val v = org.maplibre.android.maps.MapView(dctx, opts)
                    v.onCreate(null)
                    frame.addView(v, FrameLayout.LayoutParams(side, side))
                    v.getMapAsync { m ->
                        try {
                            map = m
                            m.uiSettings.isLogoEnabled = false
                            m.uiSettings.isAttributionEnabled = false
                            m.uiSettings.isZoomGesturesEnabled = false
                            m.uiSettings.isScrollGesturesEnabled = false
                            m.uiSettings.isRotateGesturesEnabled = false
                            m.uiSettings.isTiltGesturesEnabled = false
                            m.uiSettings.isCompassEnabled = false
                        } catch (_: Throwable) {}
                        mapStyleName = ""
                        applyMapStyle()
                        applyCamera()
                        renderer = "mapview"
                        logEv("mapview ready")
                    }
                    try { v.addOnDidFinishRenderingFrameListener { _, _, _ -> renderedFrames++; if (renderedFrames == 1) logEv("mapview first frame") } } catch (_: Throwable) {}
                    v.onStart(); v.onResume()
                    mapPaused = false
                    mapStartedAt = System.currentTimeMillis()
                    renderer = "mapview"
                    mv = v
                    logEv("mapview created")
                } catch (t: Throwable) {
                    logEv("mapview failed: " + t.javaClass.simpleName + ": " + (t.message ?: ""))
                    renderer = "snapshot"
                    try { if (mv != null) { frame.removeView(mv); mv.onDestroy() } } catch (_: Throwable) {}
                    mv = null
                }
                mapView = mv
                img = ImageView(dctx).apply {
                    scaleType = ImageView.ScaleType.FIT_XY
                    setBackgroundColor(if (mv != null) Color.TRANSPARENT else 0xFF0C0C0C.toInt())
                }
                frame.addView(img, FrameLayout.LayoutParams(side, side))
                errTv = TextView(dctx).apply { setTextColor(Color.WHITE); setBackgroundColor(0xCC000000.toInt()); setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 20f); setPadding(6, 2, 6, 2); visibility = View.GONE }
                frame.addView(errTv, FrameLayout.LayoutParams(side, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            }
            val col = LinearLayout(dctx).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFFD81B60.toInt()) }
            box = col
            fun tv(sz: Float) = TextView(dctx).apply { setTextColor(Color.WHITE); setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sz); setPadding(8, 2, 8, 2) }
            tv1 = tv(22f).apply { text = "MG4Nav cluster test" }
            tv2 = tv(20f); tv3 = tv(18f)
            if (!miniMode) {
                col.addView(tv1); col.addView(tv2); col.addView(tv3)
                img = ImageView(dctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF202020.toInt()) }
                col.addView(img, LinearLayout.LayoutParams(side, side - 100))
                frame.addView(col, FrameLayout.LayoutParams(side, side))
            }
            val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            // Window types to try in order: SYSTEM_ERROR (what DiPlay uses), APPLICATION_OVERLAY, SYSTEM_ALERT, SYSTEM_OVERLAY.
            val types = intArrayOf(2010, 2038, 2003, 2006)
            var lp: WindowManager.LayoutParams? = null
            val errs = StringBuilder()
            var usedType = 0
            for (ty in types) {
                val cand = WindowManager.LayoutParams(side, side, ty, flags, PixelFormat.TRANSLUCENT).apply {
                    gravity = Gravity.TOP or Gravity.START; x = shownX; y = shownY; title = "mg4nav-cluster-square"
                }
                try { wm.addView(frame, cand); lp = cand; usedType = ty; break } catch (e: Throwable) {
                    errs.append(ty).append(":").append(e.javaClass.simpleName).append(" ")
                }
            }
            if (lp == null) { state = "FAIL step 1: window refused for every type tried (" + errs.toString().trim() + ")"; return }
            windows = wm; root = frame; params = lp
            state = (if (miniMode) "MINI-MAP " else "") + "step 1 OK: window added on display 1 (${size.x}x${size.y}) square ${side}px at $shownX,$shownY, window type $usedType" + (if (errs.isNotEmpty()) " (refused first: " + errs.toString().trim() + ")" else "")
            if (poller == null) { startPoller(); main.postDelayed(ticker, 500) }
        } catch (e: Throwable) {
            state = "FAIL step 1: " + e.javaClass.simpleName + ": " + (e.message ?: "")
        }
    }

    private fun startPoller() {
        val ht = HandlerThread("csq-page").also { it.start() }
        val h = Handler(ht.looper)
        poller = h
        h.post(object : Runnable {
            override fun run() {
                if (!alive) return
                try { page = Battery.clusterTab(applicationContext) } catch (e: Throwable) { page = null; Battery.vhalErr = "poll: " + e.javaClass.simpleName }
                h.postDelayed(this, if (miniMode) 100L else 1000L)
            }
        })
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!alive) return
            tick++
            if (miniMode) { miniTick(); main.postDelayed(this, 150); return }
            watchdog()
            val p = page
            // Show on the media page (2); if the page cannot be read, stay visible so the test still tells us something.
            val visible = p == null || p == 1 || p == 2
            box?.setBackgroundColor(if (tick % 2 == 0) 0xFFD81B60.toInt() else 0xFF1E88E5.toInt())
            tv2?.text = "tick $tick  (2 Hz)"
            tv3?.text = "page=" + (p?.toString() ?: ("unreadable: " + Battery.vhalErr)) + " (shows on 1=nav, 2=media) " + if (visible) "shown" else "hidden"
            val lp = params; val r = root
            if (lp != null && r != null) {
                val a = if (visible) 1f else 0f
                if (lp.alpha != a) { lp.alpha = a; try { windows?.updateViewLayout(r, lp) } catch (_: Throwable) {} }
            }
            if (visible && tick % 4 == 0) snap()
            tv1?.text = "TEST | " + snapMsg + (if (frames == 0 && snapStartAt > 0) " " + ((System.currentTimeMillis() - snapStartAt) / 1000) + "s" else "")
            state = state.substringBefore("\n\n") + "\n\nMODE: TEST (not the mini-map)\n\nPAGE: " + (page?.toString() ?: "NOT READ") + "  (0 trip, 1 nav, 2 media)\n\nPAGE ERROR: " + Battery.vhalErr + "\n\nCAR: " + Battery.carDiag + "\n\nMAP: " + snapMsg
            main.postDelayed(this, 500)
        }
    }

    private fun miniTick() {
        watchdog()
        // 1.50: Stop or arrival in the app: take the card and the route off the square now, not on the next frame.
        if (clearAt != lastClearAt) {
            lastClearAt = clearAt
            lastSnapAt = 0L
            val base = lastBase
            val snap = lastSnap
            try {
                if (!selfPaint && base != null && snap != null) img?.setImageBitmap(drawOverlay(base, snap))
                else if (selfPaint) img?.setImageBitmap(paintSquare())
            } catch (_: Throwable) {}
        }
        val p = page
        val nowMs = System.currentTimeMillis()
        if (p != lastPg) {
            pageLog.add(java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()) + " " + (lastPg?.toString() ?: "-") + ">" + (p?.toString() ?: "-"))
            if (pageLog.size > 10) pageLog.removeAt(0)
            lastPg = p
            logEv("page " + (p?.toString() ?: "-"))
            if (p == null || p == 2) lastSnapAt = 0L
        }
        val want = p == null || p == 2
        // show at once; hide only after ~1s off page 2
        shown = want
        val visible = shown
        visibleNow = visible
        val lp = params; val r = root
        if (lp != null && r != null) {
            val a = if (visible) 1f else 0f
            if (lp.alpha != a) { lp.alpha = a; try { windows?.updateViewLayout(r, lp) } catch (_: Throwable) {} }
            // 1.52: a live map costs nothing worth paying while the page is hidden.
            if (visible == mapPaused && mapView != null) {
                mapPaused = !visible
                try { if (visible) mapView?.onResume() else mapView?.onPause() } catch (_: Throwable) {}
            }
            // re-place the window if the system removed it (ignition / screen wake)
            if (tick % 40 == 0 && !r.isAttachedToWindow) {
                try { windows?.removeViewImmediate(r) } catch (_: Throwable) {}
                root = null; params = null
                openWindowAgain = true
            }
        }
        if (openWindowAgain) { openWindowAgain = false; openWindow(); return }
        val now = System.currentTimeMillis()
        val moving = speedMps > 1.0
        if (renderer == "mapview" && mapView != null) {
            if (visible) {
                applyMapStyle()
                val camEvery = if (moving) 200L else 1000L
                if (now - lastCamAt >= camEvery) { lastCamAt = now; applyCamera() }
                if (now - lastOverlayAt >= 200L) { lastOverlayAt = now; drawOverlayLive() }
            }
            if (renderedFrames == 0 && mapStartedAt > 0 && now - mapStartedAt > 15000L) fallbackToPainted()
        } else if (renderer != "painted") {
            val every = if (moving) 1000L else 5000L
            if ((visible && now - lastSnapAt >= every) || (!visible && now - lastSnapAt >= 10000L)) { lastSnapAt = now; snap() }
        }
        val fixAge = if (fixTime == 0L && actFix == 0L) -1 else ((now - maxOf(fixTime, actFix)) / 1000).toInt()
        val avg = if (frames > 0) msSum / frames else 0
        // text on the square only when something is wrong
        val problem = when {
            renderer == "mapview" && renderedFrames > 0 -> ""
            renderer == "painted" -> ""
            mapOff || snapMsg.startsWith("map FAIL") -> snapMsg
            selfPaint -> ""
            frames == 0 -> "MINI | map waiting " + (if (snapStartAt > 0) ((now - snapStartAt) / 1000).toString() else "-") + "s | GPS age " + fixAge + "s | page " + (p?.toString() ?: "?") + " | tiles " + (if (OfflineMap.server == null) "online" else "offline") + (if (stuckCount > 0) " | stuck x" + stuckCount else "")
            fixAge < 0 || fixAge > 15 -> "no GPS fix"
            else -> ""
        }
        errTv?.let { if (problem.isEmpty()) { if (it.visibility != View.GONE) it.visibility = View.GONE } else { it.text = problem; it.visibility = View.VISIBLE } }
        state = state.substringBefore("\n\n") + "\n\nMODE: MINI-MAP\n\nPAGE: " + (page?.toString() ?: "NOT READ") + "  (map only on 2 media; page 1 = car turn-by-turn)  visible=" + visible + "\npage log: " + pageLog.joinToString(" | ") +
            "\n\nPAGE ERROR: " + Battery.vhalErr + "\n\nCAR: " + Battery.carDiag +
            "\n\nRENDERER: " + renderer + (if (renderer == "mapview") "  frames=" + renderedFrames + "  tilt=" + liveTilt.toInt() else "") +
            "\n\nMAP: " + snapMsg + (if (forceFlat) "  camera=flat (fallback)" else "  camera=tilt " + TILT_DEG.toInt()) + "  selfPaint=" + selfPaint +
            "  style=" + adoptedStyle + "\nLADDER: " + (if (ladderResult.isEmpty()) "(not run)" else ladderResult) + "\nframes=" + frames + " last=" + msLast + "ms avg=" + avg + "ms zoom=" + zoomFor() +
            "\nstrikes=" + getSharedPreferences("csq", Context.MODE_PRIVATE).getInt("strikes", 0) + "/3\nGPS age=" + fixAge + "s speed=" + String.format("%.1f", speedMps * 3.6) + "km/h route=" + (routePts?.size ?: 0) + " pts" +
            "\n\nEVENT LOG:\n" + (getSharedPreferences("csq", Context.MODE_PRIVATE).getString("evlog", "") ?: "")
    }
    private var openWindowAgain = false
    private var lastClearAt = 0L

    // ---- 1.52 live map in the square ---------------------------------------------------------------------------
    // The static snapshotter cannot draw here: for a non-continuous map the renderer builds nothing until the style,
    // the sprite and every tile in view report loaded, and this unit never gets there with symbol layers. A continuous
    // map skips that gate entirely, which is why the main map shows street names with the same style and tile server.
    // So the square is now a real MapView, and the route, arrow and card are drawn on a transparent view above it.
    private var mapView: org.maplibre.android.maps.MapView? = null
    private var map: org.maplibre.android.maps.MapLibreMap? = null
    private var renderedFrames = 0
    private var mapStyleName = ""
    private var mapPaused = true
    private var mapStartedAt = 0L
    private var lastCamAt = 0L
    private var lastOverlayAt = 0L
    private var overlayBmp: Bitmap? = null
    private var ladderAdopted = false
    /** 1.50: the last frame before our overlay was drawn on it, so ending guidance can re-composite the square at once
     *  without waiting for a new frame from the renderer. */
    private var lastBase: Bitmap? = null
    private var lastSnap: org.maplibre.android.snapshotter.MapSnapshot? = null
    private var sessionStart = 0L
    private var snapGen = 0
    private var snapStartAt = 0L
    private var firstSnapLogged = false
    private var stuckCount = 0
    /** 1.46: escalation when the snapshotter never hands back a frame: stage 1 the flat camera, stage 2 we paint it. */
    private var forceFlat = false
    private var selfPaint = false
    private var lastSnapTryAt = 0L

    // ---- 1.48 ladder -------------------------------------------------------------------------------------------
    // 1.47 answered the 1.46 question: a real tilted frame does arrive (asked 50 deg, 39% of a flat frame, reads
    // 52.6), so the tilt was never the blocker. The renderer is gated on a full load (see snap()), and 1.46 gave it
    // 2.5 s. So now: try the most faithful style first, keep the first one that renders, and never cancel a working
    // frame early. Order and budget per attempt, then the painted square as the last resort.
    //   tag style        tilt  budget  label
    //    1  names (full offline style, symbol layers kept)  50  12 s  3D+names
    //    2  names        flat   10 s  flat+names
    //    3  full (no symbol layers)  flat   8 s  flat
    private var ladderDone = false
    private var ladderBusy = false
    private var ladderResult = ""
    private var adoptedStyle = "names"
    private var adoptLabel = ""
    private var ladderMs = 0L
    private var ladderSnap: MapSnapshotter? = null
    private var ladderGen = 0
    private var ladderT0 = 0L
    private var ladderTag = ""
    private var bestBmp: Bitmap? = null
    // 1.52: the 1.50 ladder, restored exactly, because that is the one that rendered on his car: the labelled tilted
    // style first, then the labelled flat one, then the style without symbol layers. It is now only the fallback for
    // when the live map below cannot start.
    //   tag style  tilt  budget  label
    private val ladderSteps = arrayOf(
        arrayOf("1", "names", "50.0", "12000", "3D+names"),
        arrayOf("2", "names", "0.0", "10000", "flat+names"),
        arrayOf("3", "full", "0.0", "8000", "flat")
    )
    private var ladderIdx = 0
    private fun watchdog() {
        val now = System.currentTimeMillis()
        if (snapBusy && snapStartAt > 0 && now - snapStartAt > STALL_MS) {
            stuckCount++
            snapGen++
            try { snapshotter?.cancel() } catch (_: Throwable) {}
            snapshotter = null; snapBusy = false; snapStyle = ""; reuseCount = 0
            getSharedPreferences("csq", Context.MODE_PRIVATE).edit().putBoolean("snapPending", false).commit()
            // 1.46: never cancel the same request forever. No frame from the tilted camera gets a flat one; no frame
            // from the flat camera either and we draw the square ourselves, so the cluster is never blank.
            if (frames == 0 && !forceFlat) {
                forceFlat = true
                logEv("no frame in " + STALL_MS + "ms: retry with the flat camera (#" + stuckCount + ")")
            } else if (frames == 0 && !selfPaint) {
                selfPaint = true
                logEv("no frame from the flat camera either: drawing the square ourselves (#" + stuckCount + ")")
                try { img?.setImageBitmap(paintSquare()) } catch (_: Throwable) {}
            } else {
                logEv("snapshot stuck " + STALL_MS + "ms, recreated (#" + stuckCount + ")")
            }
        }
    }
    private fun logEv(m: String) {
        try {
            val pf = getSharedPreferences("csq", Context.MODE_PRIVATE)
            val line = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()) + " " + m
            val all = ((pf.getString("evlog", "") ?: "").split("\n").filter { it.isNotEmpty() } + line).takeLast(20)
            pf.edit().putString("evlog", all.joinToString("\n")).apply()
        } catch (_: Throwable) {}
    }
    private val pageLog = ArrayList<String>()
    private var lastPg: Int? = -9
    private var offSince = 0L
    private var shown = true

    private fun zoomFor(): Double { val kmh = speedMps * 3.6; return if (kmh < 30) 17.0 else if (kmh < 60) 16.0 else 15.0 }

    /** 1.38: offline tiles when the data file is served, otherwise the online style (same source the main map falls back to). Never throws. */
    private fun styleFor(name: String): String {
        val offline = try { OfflineMap.server != null } catch (_: Throwable) { false }
        if (offline) { try { return OfflineMap.styleJson(this, name) } catch (_: Throwable) {} }
        return assets.open("styles/$name.json").bufferedReader().use { it.readText() }
    }

    /** The bare style the ladder starts with: no source, no sprite, no glyph, so nothing can stall its load. */
    private val BARE_STYLE = "{\"version\":8,\"sources\":{},\"layers\":[{\"id\":\"bg\",\"type\":\"background\"," +
        "\"paint\":{\"background-color\":\"#0a2a4a\"}}]}"

    /**
     * variant "full": what 1.46 shipped (symbol layers dropped, sprite and glyphs still declared).
     * variant "nosprite": the same minus the sprite and glyph URLs, so the style load needs nothing but tiles.
     * variant "bare": nothing but a background colour.
     */
    /**
     * 1.49: the day style is drawn for a 1920 px screen. At 260 px, with a #EDEFF2 background and white roads, it reads
     * as washed out, which is what he saw. The square gets its own day palette: a darker base, near-white roads with
     * dark casings, thicker lines and larger labels. The night style already reads well, so it is passed through
     * untouched. This changes the cluster square only; the main map keeps its own style.
     */
    private fun squareStyleJson(name: String): String {
        val raw = try { styleFor(name) } catch (_: Throwable) { return "" }
        if (name == "clean-night") return raw
        return try { retuneDay(org.json.JSONObject(raw)).toString() } catch (_: Throwable) { raw }
    }

    private val DAY_FILLS = mapOf(
        "#edeff2" to "#39424C",   // background, residential landuse, ice
        "#e2e5ea" to "#4A545F",   // buildings
        "#c5e3b6" to "#2E5638",   // park
        "#8ec3ec" to "#1E3A55",   // water
        "#b9dbaa" to "#2A4C34",   // wood
        "#e3e6ea" to "#3F4954"    // aeroway
    )

    private fun retuneDay(j: org.json.JSONObject): org.json.JSONObject {
        val layers = j.getJSONArray("layers")
        for (i in 0 until layers.length()) {
            val l = layers.getJSONObject(i)
            val id = l.optString("id")
            val type = l.optString("type")
            val paint = l.optJSONObject("paint") ?: org.json.JSONObject()
            when (type) {
                "background" -> paint.put("background-color", "#39424C")
                "fill" -> {
                    val c = paint.optString("fill-color").lowercase()
                    val n = DAY_FILLS[c]
                    if (n != null) paint.put("fill-color", n)
                    if (paint.has("fill-outline-color")) paint.put("fill-outline-color", "#2B333C")
                }
                "line" -> {
                    val warm = id.contains("motorway") || id.contains("trunk")
                    val casing = id.contains("casing")
                    val col = when {
                        id.contains("waterway") -> "#2A4A6B"
                        id.contains("boundary") -> "#66757F"
                        id.contains("path") -> "#7E8894"
                        id.contains("subtle") -> "#161B20"
                        casing && warm -> "#6B4E0C"
                        casing -> "#161B20"
                        warm -> "#FFC94D"
                        else -> "#F2F5F8"
                    }
                    paint.put("line-color", col)
                    for (k in arrayOf("line-width", "line-gap-width")) {
                        if (paint.has(k)) paint.put(k, scaleOut(paint.opt(k), 1.45))
                    }
                }
                "symbol" -> {
                    val layout = l.optJSONObject("layout") ?: org.json.JSONObject()
                    if (layout.has("text-size")) layout.put("text-size", scaleOut(layout.opt("text-size"), 1.35))
                    l.put("layout", layout)
                    paint.put("text-color", "#FFFFFF")
                    paint.put("text-halo-color", "#0E1318")
                    paint.put("text-halo-width", 2.0)
                    paint.put("text-halo-blur", 0.3)
                }
            }
            l.put("paint", paint)
        }
        return j
    }

    /** Multiplies the output values of a width or size expression and leaves the zoom stops alone. */
    private fun scaleOut(v: Any?, k: Double): Any {
        if (v is Number) return v.toDouble() * k
        if (v !is org.json.JSONArray || v.length() == 0) return v ?: 0.0
        val head = v.optString(0)
        val from = when (head) { "interpolate" -> 4; "step" -> 2; else -> return v }
        val out = org.json.JSONArray()
        for (i in 0 until v.length()) {
            val x = v.opt(i)
            if (i >= from && i % 2 == 0 && x is Number) out.put(x.toDouble() * k) else out.put(x)
        }
        return out
    }

    private fun miniStyleJson(variant: String = "names"): String {
        if (variant == "bare") return BARE_STYLE
        // "names": the full offline style, symbol layers kept, so street names and icons come back. Only usable when
        // the local server serves the glyphs and the sprite; online it would wait for remote fonts in a snapshot.
        val day = if (styleName == "clean-night") "clean-night" else "clean"
        if (variant == "names" && OfflineMap.server != null) {
            val full = squareStyleJson(day)
            if (full.isNotEmpty()) return full
        }
        val j = org.json.JSONObject(squareStyleJson(day).ifEmpty { styleFor(day) })
        val layers = j.getJSONArray("layers"); val keep = org.json.JSONArray()
        for (i in 0 until layers.length()) { val l = layers.getJSONObject(i); if (l.optString("type") != "symbol") keep.put(l) }
        j.put("layers", keep)
        if (variant == "nosprite") { j.remove("sprite"); j.remove("glyphs") }
        return j.toString()
    }

    /** The style the ladder asks for, by variant name. */
    private fun styleVariant(variant: String): String = miniStyleJson(variant)

    private fun drawOverlay(bmp: Bitmap, snapshot: org.maplibre.android.snapshotter.MapSnapshot): Bitmap {
        val out = bmp.copy(Bitmap.Config.ARGB_8888, true) ?: return bmp
        drawOverlayParts(Canvas(out)) { ll -> snapshot.pixelForLatLng(ll) }
        return out
    }

    /** Route, arrow and card, over whatever map surface is behind them. */
    private fun drawOverlayParts(cv: Canvas, project: (LatLng) -> android.graphics.PointF?) {
        val carPx = project(LatLng(lat, lon)) ?: return
        val pts = routePts
        if (pts != null && pts.size > 1) {
            // nearest route point to the car, then up to ~3 km ahead
            var bi = 0; var bd = Double.MAX_VALUE
            val cosl = Math.cos(Math.toRadians(lat))
            for (i in pts.indices) { val dy = pts[i].lat - lat; val dx = (pts[i].lon - lon) * cosl; val d = dx * dx + dy * dy; if (d < bd) { bd = d; bi = i } }
            if (Math.sqrt(bd) * 111320.0 < 200.0) {
                val qp = ArrayList<android.graphics.PointF>()
                var acc = 0.0; var i = bi
                while (i < pts.size && acc < 3000.0 && i < bi + 1500) {
                    val q = project(LatLng(pts[i].lat, pts[i].lon))
                    if (q != null) qp.add(q)
                    if (i > bi) { val dy = (pts[i].lat - pts[i - 1].lat) * 111320.0; val dx = (pts[i].lon - pts[i - 1].lon) * 111320.0 * cosl; acc += Math.sqrt(dx * dx + dy * dy) }
                    i++
                }
                // 1.45: the route tapers with distance, 9 px at the car down to 4 px at the top, so the square reads as 3D.
                val pt = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
                val per = Math.max(2, qp.size / 12)
                var k = 0
                while (k < qp.size - 1) {
                    val j = Math.min(qp.size - 1, k + per)
                    val sub = Path()
                    if (k == 0) sub.moveTo(carPx.x, carPx.y) else sub.moveTo(qp[k].x, qp[k].y)
                    for (m in k..j) sub.lineTo(qp[m].x, qp[m].y)
                    val my = (qp[k].y + qp[j].y) / 2f
                    val t = ((carPx.y - my) / Math.max(1f, carPx.y)).coerceIn(0f, 1f)
                    val w = 9f - 5f * t
                    pt.color = Color.WHITE; pt.strokeWidth = w * 1.6f; cv.drawPath(sub, pt)
                    pt.color = 0xFF7B1FA2.toInt(); pt.strokeWidth = w; cv.drawPath(sub, pt)
                    k = j
                }
            }
        }
        // car arrow (the map is heading-up, so it points up); 1.45: squashed to cos(tilt) so it lies on the road
        val sq = if (tiltNow) Math.cos(Math.toRadians(TILT_DEG)).toFloat() else 1f
        val ar = Path(); val x = carPx.x; val y = carPx.y
        ar.moveTo(x, y - 20f * sq); ar.lineTo(x + 15f, y + 14f * sq); ar.lineTo(x, y + 7f * sq); ar.lineTo(x - 15f, y + 14f * sq); ar.close()
        val f = Paint(Paint.ANTI_ALIAS_FLAG)
        f.style = Paint.Style.FILL; f.color = 0xFF7B1FA2.toInt(); cv.drawPath(ar, f)
        f.style = Paint.Style.STROKE; f.strokeWidth = 3f; f.color = Color.WHITE; cv.drawPath(ar, f)
        drawCard(cv)
        // 1.49: nothing is written on the cluster square itself. The pitch numbers live in Settings > Cluster, where
        // the diagnostics are; a number over the map would confuse anyone else in the car.
    }

    /** 1.45: the turn card inside the square. Everything on it comes from our own route. */
    private fun drawCard(cv: Canvas) {
        val c = card ?: return
        try {
            val left = 6f; val right = (SQUARE - 6).toFloat(); val top = CARD_TOP; val bottom = (SQUARE - 6).toFloat()
            cv.drawRoundRect(left, top, right, bottom, 10f, 10f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE610131A.toInt() })
            cv.drawLine(left + 10f, top + 1f, right - 10f, top + 1f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF; strokeWidth = 1.5f })
            // turn icon: white rounded square with our own glyph, on the right because Arabic reads right to left
            val isz = 44f; val ix = right - 8f - isz; val iy = (top + bottom) / 2f - isz / 2f
            cv.drawRoundRect(ix, iy, ix + isz, iy + isz, 12f, 12f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
            val gp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF7B1FA2.toInt(); textSize = 30f; textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            val gm = gp.fontMetrics
            cv.drawText(c.glyph, ix + isz / 2f, iy + isz / 2f - (gm.ascent + gm.descent) / 2f, gp)
            val tx = ix - 8f
            val d = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE; textSize = 24f; textAlign = Paint.Align.RIGHT; typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            cv.drawText(Texts.fmtDist(c.distM.toDouble(), c.ar), tx, top + 26f, d)
            val s = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE6EDF3.toInt(); textSize = 15f; textAlign = Paint.Align.RIGHT }
            var street = c.street
            while (street.length > 3 && s.measureText(street) > tx - 8f) street = street.substring(0, street.length - 2)
            if (street.isNotEmpty()) cv.drawText(street, tx, top + 46f, s)
            val t3 = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9AA0A6.toInt(); textSize = 13f; textAlign = Paint.Align.RIGHT }
            if (c.then.isNotEmpty()) cv.drawText(c.then, tx, bottom - 8f, t3)
            val l3 = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9AA0A6.toInt(); textSize = 13f; textAlign = Paint.Align.LEFT }
            cv.drawText(c.eta, left + 8f, bottom - 8f, l3)
        } catch (_: Throwable) {}
    }

    /** 1.46: the square drawn by us when no map frame ever arrives: background, the route ahead, the car arrow and
     *  the turn card. A flat top-down projection from our own route, so it needs no tiles and no renderer. */
    private fun paintSquare(): Bitmap {
        val b = Bitmap.createBitmap(SQUARE, SQUARE, Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        try {
            cv.drawColor(0xFF171B21.toInt())
            val z = zoomFor()
            val mpp = 78271.517 * Math.cos(Math.toRadians(lat)) / Math.pow(2.0, z)
            val cx = SQUARE / 2f
            val cy = 150f
            val pts = routePts
            if (pts != null && pts.size > 1) {
                val cosl = Math.cos(Math.toRadians(lat))
                val br = Math.toRadians(bearing)
                val sb = Math.sin(br); val cb = Math.cos(br)
                val qp = ArrayList<android.graphics.PointF>()
                for (p in pts) {
                    val dN = (p.lat - lat) * 111320.0
                    val dE = (p.lon - lon) * 111320.0 * cosl
                    val along = dE * sb + dN * cb
                    val across = dE * cb - dN * sb
                    if (along < -20.0) continue
                    if (along > 320.0) break
                    qp.add(android.graphics.PointF((cx + across / mpp).toFloat(), (cy - along / mpp).toFloat()))
                }
                if (qp.size > 1) {
                    val pt = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
                    val per = Math.max(2, qp.size / 12)
                    var k = 0
                    while (k < qp.size - 1) {
                        val j = Math.min(qp.size - 1, k + per)
                        val sub = Path()
                        if (k == 0) sub.moveTo(cx, cy) else sub.moveTo(qp[k].x, qp[k].y)
                        for (m in k..j) sub.lineTo(qp[m].x, qp[m].y)
                        val t = ((cy - (qp[k].y + qp[j].y) / 2f) / cy).coerceIn(0f, 1f)
                        val w = 9f - 5f * t
                        pt.color = Color.WHITE; pt.strokeWidth = w * 1.6f; cv.drawPath(sub, pt)
                        pt.color = 0xFF7B1FA2.toInt(); pt.strokeWidth = w; cv.drawPath(sub, pt)
                        k = j
                    }
                }
            }
            val sq = Math.cos(Math.toRadians(TILT_DEG)).toFloat()
            val ar = Path()
            ar.moveTo(cx, cy - 20f * sq); ar.lineTo(cx + 15f, cy + 14f * sq); ar.lineTo(cx, cy + 7f * sq); ar.lineTo(cx - 15f, cy + 14f * sq); ar.close()
            val f = Paint(Paint.ANTI_ALIAS_FLAG)
            f.style = Paint.Style.FILL; f.color = 0xFF7B1FA2.toInt(); cv.drawPath(ar, f)
            f.style = Paint.Style.STROKE; f.strokeWidth = 3f; f.color = Color.WHITE; cv.drawPath(ar, f)
            drawCard(cv)
            val n = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8A8F98.toInt(); textSize = 11f }
            cv.drawText((if (frames > 0) "map ok" else "no map frame") + " \u00b7 z" + z.toInt() + " \u00b7 app-drawn", 7f, 14f, n)
            if (ladderResult.isNotEmpty()) {
                val n2 = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFD54F.toInt(); textSize = 11f }
                cv.drawText(ladderResult, 7f, 28f, n2)
            }
        } catch (_: Throwable) {}
        return b
    }

    // ---- 1.47 ladder -------------------------------------------------------------------------------------------

    private fun runLadder() {
        if (ladderBusy || ladderDone) return
        // Once per build: the answer is stored, so every later start goes straight to the map instead of spending
        // twenty seconds on the diagnosis again. A new version re-runs it, because the prefs survive an in-place update.
        try {
            val pf = getSharedPreferences("csq", Context.MODE_PRIVATE)
            if (pf.getString("ladderVer", "") == BuildConfig.VERSION_NAME) {
                ladderDone = true
                ladderResult = pf.getString("ladder", "") ?: ""
                adoptedStyle = pf.getString("style", "names") ?: "names"
                adoptLabel = pf.getString("adopt", "") ?: ""
                forceFlat = pf.getBoolean("flat", false)
                logEv("ladder reused from " + BuildConfig.VERSION_NAME + ": " + ladderResult)
                return
            }
        } catch (_: Throwable) {}
        ladderBusy = true
        ladderIdx = 0
        ladderResult = ""
        adoptedStyle = "names"
        adoptLabel = ""
        bestBmp = null
        // 1.51: a fresh ladder must start from the tilt the settings ask for, whatever an earlier run left behind.
        forceFlat = false
        logEv("ladder start: 3D+names / flat+names / flat")
        try { img?.setImageBitmap(paintSquare()) } catch (_: Throwable) {}
        nextLadder()
    }

    private fun nextLadder() {
        if (!ladderBusy) return
        if (ladderIdx >= ladderSteps.size) { ladderFinish(ladderAdopted); return }
        val tag = ladderSteps[ladderIdx][0]
        val variant = ladderSteps[ladderIdx][1]
        val tilt = ladderSteps[ladderIdx][2].toDoubleOrNull() ?: 0.0
        val budget = ladderSteps[ladderIdx][3].toLongOrNull() ?: 8000L
        val label = ladderSteps[ladderIdx][4]
        ladderIdx++
        ladderTag = tag
        ladderGen++
        val gen = ladderGen
        ladderT0 = System.currentTimeMillis()
        ladderResult = (if (ladderResult.isEmpty()) "" else ladderResult + " ") + tag + "..."
        try { img?.setImageBitmap(paintSquare()) } catch (_: Throwable) {}
        try {
            val z = if (miniMode) zoomFor() else 15.0
            val cam = CameraPosition.Builder().target(LatLng(lat, lon)).zoom(z).bearing(bearing).tilt(tilt).build()
            val style = Style.Builder().fromJson(styleVariant(variant))
            val side = if (miniMode) SQUARE else SQUARE - 100
            val opts = MapSnapshotter.Options(SQUARE, side)
                .withStyleBuilder(style)
                .withPixelRatio(1f)
                .withLogo(false)
                .withCameraPosition(cam)
            val s = NoOverlaySnapshotter(applicationContext, opts)
            ladderSnap = s
            s.start({ snapshot ->
                if (gen != ladderGen || !ladderBusy) return@start
                main.removeCallbacks(ladderTimeout)
                var ok = false
                var bmp: Bitmap? = null
                try { bmp = snapshot.bitmap; ok = bmp != null } catch (_: Throwable) { ok = false }
                val ms = System.currentTimeMillis() - ladderT0
                markLadder(tag, if (ok) "ok" else "nil", ms)
                if (!ok) { nextLadder(); return@start }
                // first real success wins: this is the most faithful style that actually renders here
                adoptedStyle = variant
                adoptLabel = label
                ladderMs = ms
                forceFlat = tilt == 0.0
                ladderAdopted = true
                try { bestBmp = if (miniMode) drawOverlay(bmp!!, snapshot) else bmp } catch (_: Throwable) { bestBmp = bmp }
                if (ladderIdx >= ladderSteps.size) ladderFinish(true) else nextLadder()
            }, { err ->
                if (gen != ladderGen || !ladderBusy) return@start
                main.removeCallbacks(ladderTimeout)
                markLadder(tag, "err", System.currentTimeMillis() - ladderT0)
                logEv("ladder " + tag + " error: " + err)
                nextLadder()
            })
            main.postDelayed(ladderTimeout, budget)
        } catch (e: Throwable) {
            markLadder(tag, "exc", 0)
            logEv("ladder " + tag + " threw " + e.javaClass.simpleName + ": " + (e.message ?: ""))
            main.postDelayed({ nextLadder() }, 300L)
        }
    }

    private val ladderTimeout = object : Runnable {
        override fun run() {
            if (!ladderBusy) return
            ladderGen++
            try { ladderSnap?.cancel() } catch (_: Throwable) {}
            ladderSnap = null
            markLadder(ladderTag, "no", 0)
            nextLadder()
        }
    }

    private fun markLadder(tag: String, verdict: String, ms: Long) {
        val parts = ArrayList<String>()
        for (p in ladderResult.split(" ")) {
            if (p.isEmpty()) continue
            if (p == tag + "..." || p.startsWith(tag + " ")) continue
            parts.add(p)
        }
        parts.add(tag + " " + verdict)
        ladderResult = parts.joinToString(" ")
        logEv("ladder " + tag + " " + verdict + (if (ms > 0) " in " + ms + "ms" else ""))
        try { getSharedPreferences("csq", Context.MODE_PRIVATE).edit().putString("ladder", ladderResult).apply() } catch (_: Throwable) {}
        try { if (selfPaint || frames == 0) img?.setImageBitmap(paintSquare()) } catch (_: Throwable) {}
    }

    private fun ladderFinish(adopted: Boolean) {
        ladderBusy = false
        ladderDone = true
        try { ladderSnap?.cancel() } catch (_: Throwable) {}
        ladderSnap = null
        if (adopted) {
            selfPaint = false
            logEv("ladder adopted " + adoptLabel + " (" + adoptedStyle + (if (forceFlat) ", flat" else ", tilt") + ") in " + ladderMs + "ms")
        } else {
            adoptedStyle = "names"
            adoptLabel = "none"
            forceFlat = false
            if (frames == 0) { selfPaint = true; logEv("ladder: no style rendered a frame; drawing the square ourselves") }
        }
        val b = bestBmp
        if (b != null && !selfPaint) { try { img?.setImageBitmap(b) } catch (_: Throwable) {} }
        else { try { img?.setImageBitmap(paintSquare()) } catch (_: Throwable) {} }
        try {
            getSharedPreferences("csq", Context.MODE_PRIVATE).edit()
                .putString("ladder", ladderResult).putString("style", adoptedStyle)
                .putString("adopt", adoptLabel).putBoolean("flat", forceFlat)
                .putString("ladderVer", BuildConfig.VERSION_NAME).apply()
        } catch (_: Throwable) {}
        logEv("ladder done: " + ladderResult + " -> style " + adoptedStyle + " (" + adoptLabel + ")")
        snapBusy = false
        snapStartAt = 0L
        snapStyle = ""
        reuseCount = 0
    }

    /** 1.45: what the renderer really did. The frame itself is the evidence: project a point 200 m ahead and compare
     *  that pixel distance with a flat camera at the same zoom. 100% = flat; about 42% at 50 deg on zoom 17. */
    private fun measurePitch(snapshot: org.maplibre.android.snapshotter.MapSnapshot, z: Double) {
        val p0 = snapshot.pixelForLatLng(LatLng(lat, lon))
        val br = Math.toRadians(bearing)
        val m = 200.0
        val dLat = Math.cos(br) * m / 111320.0
        val dLon = Math.sin(br) * m / (111320.0 * Math.cos(Math.toRadians(lat)))
        val p1 = snapshot.pixelForLatLng(LatLng(lat + dLat, lon + dLon))
        val meas = Math.abs(p0.y - p1.y)
        val mpp = 78271.517 * Math.cos(Math.toRadians(lat)) / Math.pow(2.0, z)
        val flat = m / mpp
        if (!meas.isFinite() || meas <= 0.0 || flat <= 0.0) return
        frameRatio = meas / flat
        pitchAsked = if (tiltNow) TILT_DEG else 0.0
        pitchRead = pitchFromRatio(frameRatio, z)
    }

    /** Same geometry the camera uses, so the ratio can be read back as a pitch. Monotonic, so bisection is enough. */
    private fun pitchFromRatio(ratio: Double, z: Double): Double {
        val mpp = 78271.517 * Math.cos(Math.toRadians(lat)) / Math.pow(2.0, z)
        fun predicted(t: Double): Double {
            if (t < 0.5) return 1.0
            val th = Math.toRadians(90.0 - t)
            val ct = Math.cos(th); val st = Math.sin(th)
            val kc = ct / st
            val h = FOCAL * mpp / (kc * ct + st)
            val dCar = kc * h - LEAD_TILT_M
            fun y(d: Double) = FOCAL * (ct - (d / h) * st) / ((d / h) * ct + st)
            return (y(dCar) - y(dCar + 200.0)) / (200.0 / mpp)
        }
        var lo = 0.0; var hi = 60.0
        repeat(24) { val mid = (lo + hi) / 2.0; if (predicted(mid) > ratio) lo = mid else hi = mid }
        return (lo + hi) / 2.0
    }

    // ---- 1.52 live map helpers ---------------------------------------------------------------------------------

    /** Camera for the live map: same zoom, bearing, tilt and lead the snapshot used, so the square looks the same. */
    private fun applyCamera() {
        val m = map ?: return
        try {
            val z = zoomFor()
            val tiltOn = !forceFlat && (try {
                getSharedPreferences("mg4nav", Context.MODE_PRIVATE).getBoolean("cl.tilt", true)
            } catch (_: Throwable) { true })
            tiltNow = tiltOn
            val mpp = 78271.517 * Math.cos(Math.toRadians(lat)) / Math.pow(2.0, z)
            val ahead = (if (tiltOn) LEAD_TILT_M else LEAD_FLAT_M) * mpp
            val br = Math.toRadians(bearing)
            val tlat = lat + Math.cos(br) * ahead / 111320.0
            val tlon = lon + Math.sin(br) * ahead / (111320.0 * Math.cos(Math.toRadians(lat)))
            val tilt = if (tiltOn) TILT_DEG else 0.0
            m.cameraPosition = CameraPosition.Builder().target(LatLng(tlat, tlon)).zoom(z).bearing(bearing).tilt(tilt).build()
            pitchAsked = tilt
            liveTilt = tilt
        } catch (_: Throwable) {}
    }

    /** Day or night style, with the square's own palette. Reapplied only when the style actually changes. */
    private fun applyMapStyle() {
        val m = map ?: return
        val name = if (styleName == "clean-night") "clean-night" else "clean"
        if (name == mapStyleName) return
        try {
            val json = squareStyleJson(name)
            if (json.isEmpty()) return
            m.setStyle(Style.Builder().fromJson(json)) { mapStyleName = name; applyCamera() }
        } catch (_: Throwable) {}
    }

    /** Route, arrow and card on the transparent view above the live map. */
    private fun drawOverlayLive() {
        val m = map ?: return
        try {
            val b = overlayBmp ?: Bitmap.createBitmap(SQUARE, SQUARE, Bitmap.Config.ARGB_8888).also { overlayBmp = it }
            val cv = Canvas(b)
            cv.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
            drawOverlayParts(cv) { ll ->
                try { val p = m.projection.toScreenLocation(ll); android.graphics.PointF(p.x, p.y) } catch (_: Throwable) { null }
            }
            val iv = img ?: return
            if (iv.drawable == null) iv.setImageBitmap(b) else iv.invalidate()
        } catch (_: Throwable) {}
    }

    /** Nothing rendered from the live map: take it down and paint the square ourselves, as before. */
    private fun fallbackToPainted() {
        if (renderer == "painted") return
        logEv("mapview produced no frame in 15 s: painted square")
        renderer = "painted"
        selfPaint = true
        try { mapView?.onPause() } catch (_: Throwable) {}
        try { mapView?.let { v -> (v.parent as? android.view.ViewGroup)?.removeView(v) } } catch (_: Throwable) {}
        mapView = null; map = null
        try {
            img?.setBackgroundColor(0xFF0C0C0C.toInt())
            img?.setImageBitmap(paintSquare())
        } catch (_: Throwable) {}
    }

    /** Step 5: one live map frame through MapSnapshotter (offline style, car position, heading-up). */
    private fun snap() {
        if (snapBusy || mapOff) return
        // 1.47: one staged diagnosis before the first real frame. It names the stage that stalls and adopts whatever
        // variant does render, so the square never depends on a guess.
        if (!ladderDone) { runLadder(); return }
        // 1.46: while we are painting the square ourselves, a real frame is only tried once a minute: a dead tile
        // source cannot spin the CPU, and a recovered one still takes the square back.
        if (selfPaint && System.currentTimeMillis() - lastSnapTryAt < 60000L) return
        lastSnapTryAt = System.currentTimeMillis()
        val pf = getSharedPreferences("csq", Context.MODE_PRIVATE)
        snapBusy = true
        val gen = ++snapGen
        snapStartAt = System.currentTimeMillis()
        if (!firstSnapLogged) { firstSnapLogged = true; logEv("first snapshot started") }
        pf.edit().putBoolean("snapPending", true).commit()
        try {
            MapLibre.getInstance(applicationContext)
            val z = if (miniMode) zoomFor() else 15.0
            var tlat = lat; var tlon = lon
            val tiltOn = miniMode && !forceFlat && try { getSharedPreferences("mg4nav", Context.MODE_PRIVATE).getBoolean("cl.tilt", true) } catch (_: Throwable) { true }
            tiltNow = tiltOn
            if (miniMode) {
                // put the car in the lower part of the square: aim the camera ahead of it. A tilted camera already drops
                // the horizon, so the lead is halved in 3D or the car ends up too low in the square.
                val mpp = 78271.517 * Math.cos(Math.toRadians(lat)) / Math.pow(2.0, z)
                val ahead = (if (tiltOn) LEAD_TILT_M else LEAD_FLAT_M) * mpp
                val br = Math.toRadians(bearing)
                tlat = lat + Math.cos(br) * ahead / 111320.0
                tlon = lon + Math.sin(br) * ahead / (111320.0 * Math.cos(Math.toRadians(lat)))
            }
            // 1.44: 3D mini-map. Tilt is a camera property of the same snapshotter, so the cluster still receives a flat
            // square bitmap and nothing on the cluster side changes. 38 degrees keeps the near ground readable at 260 px.
            val cam = CameraPosition.Builder().target(LatLng(tlat, tlon)).zoom(z).bearing(bearing)
                .tilt(if (tiltOn) TILT_DEG else 0.0).build()
            val wantStyle = (if (miniMode) styleName else "test") + (if (OfflineMap.server == null) "~online" else "") + "/" + adoptedStyle
            var s = snapshotter
            if (miniMode && s != null && snapStyle == wantStyle && reuseCount < 300) {
                reuseCount++
                s.setCameraPosition(cam)
            } else {
                val style = Style.Builder().fromJson(if (miniMode) miniStyleJson(adoptedStyle) else styleFor("clean"))
                val side = if (miniMode) SQUARE else SQUARE - 100
                val opts = MapSnapshotter.Options(SQUARE, side)
                    .withStyleBuilder(style)
                    .withPixelRatio(1f)
                    .withLogo(false)
                    .withCameraPosition(cam)
                snapshotter?.cancel()
                s = NoOverlaySnapshotter(applicationContext, opts)
                snapshotter = s; snapStyle = wantStyle; reuseCount = 0
            }
            val t0 = System.currentTimeMillis()
            s.start({ snapshot ->
                if (gen != snapGen) return@start
                snapBusy = false
                try {
                    var bmp: Bitmap = snapshot.bitmap
                    if (miniMode) { lastBase = bmp; lastSnap = snapshot }
                    if (miniMode) bmp = drawOverlay(bmp, snapshot)
                    img?.setImageBitmap(bmp)
                    try { measurePitch(snapshot, z) } catch (_: Throwable) {}
                    msLast = System.currentTimeMillis() - t0; msSum += msLast; frames++
                    frameMs = msLast; squareStyle = adoptLabel
                    if (frames == 1) logEv("first frame ok " + msLast + "ms")
                    if (frames == 1 && selfPaint) { selfPaint = false; logEv("real frame arrived, back to the map") }
                    if (System.currentTimeMillis() - sessionStart > 60000L && pf.getInt("strikes", 0) != 0) { pf.edit().putInt("strikes", 0).apply(); logEv("strikes reset (60s of good frames)") }
                    snapMsg = "map ok " + (System.currentTimeMillis() - t0) + "ms"
                    state = "step 5 OK: live map frame rendered (" + (System.currentTimeMillis() - t0) + " ms)  pitch asked " +
                        String.format(java.util.Locale.US, "%.0f", pitchAsked) + " deg, frame " + Math.round(frameRatio * 100) +
                        "% of flat, reads " + String.format(java.util.Locale.US, "%.1f", pitchRead) + " deg"
                } catch (e: Throwable) { mapErr = e.javaClass.simpleName + " " + (e.message ?: ""); snapMsg = "map FAIL " + mapErr }
                pf.edit().putBoolean("snapPending", false).commit()
            }, { err ->
                if (gen != snapGen) return@start
                logEv("snapshot error: " + err)
                snapBusy = false
                snapshotter = null
                mapErr = "snapshotter error: " + err
                snapMsg = "map FAIL " + err
                state = "step 5 FAIL: " + err
                pf.edit().putBoolean("snapPending", false).commit()
            })
        } catch (e: Throwable) {
            snapBusy = false
            snapshotter = null
            mapErr = e.javaClass.simpleName + ": " + (e.message ?: "")
            snapMsg = "map FAIL " + mapErr
            state = "step 5 FAIL: " + mapErr
            pf.edit().putBoolean("snapPending", false).commit()
        }
    }

    override fun onDestroy() {
        try { getSharedPreferences("csq", Context.MODE_PRIVATE).edit().putBoolean("snapPending", false).putBoolean("cleanStop", true).commit() } catch (_: Throwable) {}
        logEv("service stopped cleanly")
        alive = false
        running = false
        main.removeCallbacksAndMessages(null)
        poller?.looper?.quitSafely()
        try { snapshotter?.cancel() } catch (_: Throwable) {}
        try { mapView?.onPause(); mapView?.onStop(); mapView?.onDestroy() } catch (_: Throwable) {}
        mapView = null; map = null
        try { lm?.removeUpdates(locL) } catch (_: Throwable) {}
        val r = root
        if (r != null) try { windows?.removeViewImmediate(r) } catch (_: Throwable) {}
        root = null
        state = "stopped"
        super.onDestroy()
    }
}

/** MapLibre 11.5.2 draws its logo/attribution with decodeResource(), which returns null for the XML logo on Android 9 (NPE).
 *  Skip the whole overlay; this is a private test, and nothing global is touched. */
class NoOverlaySnapshotter(ctx: Context, opts: MapSnapshotter.Options) : MapSnapshotter(ctx, opts) {
    override fun addOverlay(mapSnapshot: org.maplibre.android.snapshotter.MapSnapshot) { /* no logo, no attribution */ }
}
