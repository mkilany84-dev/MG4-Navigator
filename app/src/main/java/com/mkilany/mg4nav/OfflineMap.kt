package com.mkilany.mg4nav

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

/** Local MBTiles + glyph + sprite server on 127.0.0.1 so MapLibre can render fully offline. */
class TileServer(private val ctx: Context, private val db: SQLiteDatabase) {
    private val ss = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = ss.localPort
    val base: String get() = "http://127.0.0.1:$port"
    /** 1.46: the deepest zoom this file really holds. A style that claims more makes MapLibre ask the server for
     *  child tiles the file does not have; in a snapshot that is a frame that never finishes, so the square stays blank.
     *  Read from the file itself: the tile index first (one row, fast), then the mbtiles metadata, then today's 14. */
    val maxZoom: Int = run {
        var z = 0
        try {
            db.rawQuery("SELECT zoom_level FROM tiles INDEXED BY tile_index ORDER BY zoom_level DESC LIMIT 1", null).use { c ->
                if (c.moveToFirst()) z = c.getInt(0)
            }
        } catch (_: Throwable) { z = 0 }
        if (z !in 1..22) try {
            db.rawQuery("SELECT value FROM metadata WHERE name='maxzoom'", null).use { c ->
                if (c.moveToFirst()) z = (c.getString(0) ?: "").trim().toIntOrNull() ?: 0
            }
        } catch (_: Throwable) {}
        if (z in 1..22) z else 14
    }
    /** 1.47: a stalled connection used to hold one of six threads for up to 10 s, and a headless snapshot that needs
     *  every tile before it draws could wait behind them for ever. More threads and a shorter idle read. */
    private val pool = Executors.newFixedThreadPool(16)
    @Volatile private var running = true

    fun start() {
        Thread({
            while (running) {
                try { val s = ss.accept(); pool.execute { handle(s) } } catch (_: Throwable) { if (!running) break }
            }
        }, "tile-server").apply { isDaemon = true }.start()
    }

    fun stop() { running = false; try { ss.close() } catch (_: Throwable) {}; pool.shutdownNow(); try { db.close() } catch (_: Throwable) {} }

    private fun handle(s: Socket) {
        try {
            s.soTimeout = 4000
            val inp = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val line = inp.readLine() ?: return
            while (true) { val h = inp.readLine() ?: break; if (h.isEmpty()) break }
            val path = line.split(" ").getOrNull(1)?.substringBefore('?') ?: return
            val out = s.getOutputStream()
            var body: ByteArray? = null
            var type = "application/octet-stream"
            var gz = false
            try {
                when {
                    path.startsWith("/t/") -> {
                        val p = path.removePrefix("/t/").removeSuffix(".pbf").split("/")
                        val z = p[0].toInt(); val x = p[1].toInt(); val y = p[2].toInt()
                        db.rawQuery("SELECT tile_data FROM tiles WHERE zoom_level=? AND tile_column=? AND tile_row=?",
                            arrayOf(z.toString(), x.toString(), ((1 shl z) - 1 - y).toString())).use { c ->
                            if (c.moveToFirst()) body = c.getBlob(0)
                        }
                        type = "application/x-protobuf"
                        val b = body
                        gz = b != null && b.size > 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()
                    }
                    path.startsWith("/fonts/") -> {
                        val rel = URLDecoder.decode(path.removePrefix("/"), "UTF-8")
                        if (!rel.contains("..")) body = try { ctx.assets.open(rel).use { it.readBytes() } } catch (_: Throwable) { null }
                        type = "application/x-protobuf"
                    }
                    path.startsWith("/sprite/") -> {
                        val name = URLDecoder.decode(path.removePrefix("/sprite/"), "UTF-8")
                        if (!name.contains("..")) body = try { ctx.assets.open("sprites/$name").use { it.readBytes() } } catch (_: Throwable) { null }
                        type = if (name.endsWith(".png")) "image/png" else "application/json"
                    }
                }
            } catch (_: Throwable) { body = null }
            val b = body
            if (b == null) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            } else {
                val hdr = "HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${b.size}\r\n" +
                    (if (gz) "Content-Encoding: gzip\r\n" else "") + "Connection: close\r\n\r\n"
                out.write(hdr.toByteArray()); out.write(b)
            }
            out.flush()
        } catch (_: Throwable) {
        } finally { try { s.close() } catch (_: Throwable) {} }
    }
}

object OfflineMap {
    var server: TileServer? = null
    var file: File? = null
    var info: String = "No offline map file found"

    /** Folders searched for a *.mbtiles file (head unit internal storage and USB sticks). */
    fun dirs(ctx: Context): List<File> {
        val l = ArrayList<File>()
        ctx.getExternalFilesDirs(null)?.forEach { if (it != null) l.add(it) }
        l.add(ctx.filesDir)
        listOf("/sdcard/MG4Nav", "/sdcard/Download", "/sdcard", "/storage/emulated/0/MG4Nav", "/storage/emulated/0/Download", "/storage/emulated/0").forEach { l.add(File(it)) }
        File("/storage").listFiles()?.forEach { v -> if (v.name != "self" && v.name != "emulated") { l.add(v); l.add(File(v, "MG4Nav")); l.add(File(v, "Download")) } }
        File("/mnt/media_rw").listFiles()?.forEach { l.add(it) }
        File("/mnt/usb_storage").listFiles()?.forEach { l.add(it) }
        return l
    }

    private fun isInternal(ctx: Context, f: File): Boolean {
        val p = f.absolutePath
        return p.startsWith(ctx.filesDir.absolutePath) || p.contains("/Android/data/" + ctx.packageName) || p.startsWith("/sdcard") || p.startsWith("/storage/emulated")
    }
    /** Largest file wins; when sizes are equal the copy on the car's own storage wins over the USB drive. */
    fun pick(ctx: Context, files: List<File>): File? = files.distinctBy { it.absolutePath }.maxWithOrNull(compareBy<File>({ it.length() }, { if (isInternal(ctx, it)) 1 else 0 }))

    fun find(ctx: Context): File? {
        val found = ArrayList<File>()
        for (d in dirs(ctx)) {
            try { d.listFiles()?.forEach { if (it.isFile && it.name.endsWith(".mbtiles", true) && it.length() > 1_000_000) found.add(it) } } catch (_: Throwable) {}
        }
        return pick(ctx, found)
    }

    /** Finds and opens the map file and starts the local server. Returns true when offline tiles are available. */
    @Synchronized fun start(ctx: Context): Boolean {
        if (server != null) return true
        return try {
            val f = find(ctx)
            if (f == null) { info = "No *.mbtiles file found. Put egypt.mbtiles in the MG4Nav folder of the head unit or on a USB stick."; return false }
            val db = SQLiteDatabase.openDatabase(f.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            val s = TileServer(ctx.applicationContext, db)
            s.start()
            server = s; file = f
            info = "Offline map: ${f.absolutePath} (${f.length() / 1_000_000} MB, tiles to z${s.maxZoom})"
            true
        } catch (e: Throwable) { info = "Offline map failed to open: ${e.message}"; false }
    }

    fun styleJson(ctx: Context, name: String): String {
        val s = server!!
        val j = JSONObject(ctx.assets.open("styles/$name.json").bufferedReader().use { it.readText() })
        val srcs = j.getJSONObject("sources")
        srcs.remove("ne2_shaded")
        val tiles = JSONArray().put(s.base + "/t/{z}/{x}/{y}.pbf")
        srcs.put("openmaptiles", JSONObject().put("type", "vector").put("tiles", tiles).put("minzoom", 0).put("maxzoom", s.maxZoom)
            .put("attribution", "\u00a9 OpenMapTiles \u00a9 OpenStreetMap contributors"))
        val layers = j.getJSONArray("layers"); val keep = JSONArray()
        for (i in 0 until layers.length()) { val l = layers.getJSONObject(i); if (l.optString("source") != "ne2_shaded") keep.put(l) }
        j.put("layers", keep)
        j.put("sprite", s.base + "/sprite/ofm")
        j.put("glyphs", s.base + "/fonts/{fontstack}/{range}.pbf")
        return j.toString()
    }
}

/** Offline routing from a *.mroute graph file found in the same folders as the map file. */
object OfflineRouting {
    @Volatile var router: OfflineRouter? = null
    @Volatile var file: File? = null
    @Volatile var info: String = "No offline routing file (*.mroute) found"

    /** Every *.mroute the app can see, two folder levels deep, so a file inside a subfolder is not missed. */
    fun scan(ctx: Context): List<File> {
        val found = ArrayList<File>()
        fun take(f: File?) {
            try {
                if (f != null && f.isFile && f.name.endsWith(".mroute", true) && f.length() > 1_000_000) found.add(f)
            } catch (_: Throwable) {}
        }
        for (d in OfflineMap.dirs(ctx)) {
            val subs = ArrayList<File>()
            try { d.listFiles()?.forEach { if (it.isDirectory) subs.add(it) else take(it) } } catch (_: Throwable) {}
            for (sd in subs) {
                try { sd.listFiles()?.forEach { if (it.isDirectory) { try { it.listFiles()?.forEach { x -> take(x) } } catch (_: Throwable) {} } else take(it) } } catch (_: Throwable) {}
            }
        }
        return found.distinctBy { it.absolutePath }
    }

    @Synchronized fun start(ctx: Context): Boolean {
        if (router != null) return true
        return try {
            val found = scan(ctx)
            val f = OfflineMap.pick(ctx, found)
            if (f == null) { info = "No *.mroute file found (looked in the app folders, the USB stick and /sdcard). Put egypt.mroute in the MG4Nav folder."; return false }
            router = OfflineRouter(f); file = f
            info = "Offline routing: ${f.absolutePath} (${f.length() / 1_000_000} MB)"
            true
        } catch (e: Throwable) { info = "Offline routing failed to open: ${e.javaClass.simpleName} ${e.message}"; false }
    }

    /** One-line state for the status bar: is an offline graph loaded, and from where. */
    fun stateLine(ctx: Context): String {
        if (router == null) start(ctx)
        return if (router != null) info else "Routing: online only. " + info
    }

    /** Runs a real offline route between two Cairo points and reports what happened, for the "why is routing online" question. */
    fun diagnose(ctx: Context, from: Pt, to: Pt): String {
        val sb = StringBuilder()
        val files = scan(ctx)
        sb.append("Files found: ").append(if (files.isEmpty()) "none" else files.joinToString { it.absolutePath + " (" + (it.length() / 1_000_000) + " MB)" }).append("\n")
        val ok = start(ctx)
        sb.append("Open: ").append(if (ok) "ok, " + info else "FAILED, " + info).append("\n")
        val r = router ?: return sb.append("Result: no offline graph, routing will use the internet.").toString()
        return try {
            val t0 = System.currentTimeMillis()
            val res = r.route(from.lat, from.lon, to.lat, to.lon)
            sb.append("Test route Tahrir -> Nasr City: ").append((res.distance / 1000).toInt()).append(" km, ")
              .append((res.duration / 60).toInt()).append(" min, ").append(res.type.size).append(" steps in ")
              .append(System.currentTimeMillis() - t0).append(" ms. Offline routing works.")
            sb.toString()
        } catch (e: Throwable) {
            sb.append("Test route FAILED: ").append(e.javaClass.simpleName).append(": ").append(e.message)
            sb.toString()
        }
    }

    /** [limit, posted] for the road nearest to a position, or null when there is no offline graph or no limit. */
    fun limitAt(p: Pt): IntArray? = try { if (!alive()) null else router?.limitAt(p.lat, p.lon) } catch (_: Throwable) { null }

    /** 1.38: false (and the graph is dropped) as soon as its file is gone, so a pulled USB drive is never read through the memory map. */
    @Synchronized fun alive(): Boolean {
        val f = file ?: return router != null
        if (f.exists()) return true
        router = null; file = null
        return false
    }

    private fun toRoute(r: OfflineRouter.Result, preferEnglish: Boolean): Route {
        val pts = ArrayList<Pt>(r.lat.size)
        for (i in r.lat.indices) pts.add(Pt(r.lat[i], r.lon[i]))
        val steps = ArrayList<RStep>()
        for (i in r.type.indices) {
            val nm = if (preferEnglish && r.nameEn[i].isNotEmpty()) r.nameEn[i] else r.nameLocal[i]
            steps.add(RStep(r.type[i], r.mod[i], r.exit[i], nm, r.sDist[i], r.sDur[i], r.sAlong[i], Pt(r.sLat[i], r.sLon[i])))
        }
        return Route(pts, r.cum, steps, r.distance, r.duration)
    }

    fun route(from: Pt, to: Pt, preferEnglish: Boolean): Route = toRoute((if (alive()) router else null)!!.route(from.lat, from.lon, to.lat, to.lon), preferEnglish)

    /** Best route and, when the graph offers a meaningfully different one, an alternative as second. */
    fun routeWithAlt(from: Pt, to: Pt, preferEnglish: Boolean): Pair<Route, Route?> {
        val rs = (if (alive()) router else null)!!.routeWithAlt(from.lat, from.lon, to.lat, to.lon)
        return toRoute(rs[0], preferEnglish) to (if (rs.size > 1) toRoute(rs[1], preferEnglish) else null)
    }
}
