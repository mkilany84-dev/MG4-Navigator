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
    private val pool = Executors.newFixedThreadPool(6)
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
            s.soTimeout = 10000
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

    fun find(ctx: Context): File? {
        val found = ArrayList<File>()
        for (d in dirs(ctx)) {
            try { d.listFiles()?.forEach { if (it.isFile && it.name.endsWith(".mbtiles", true) && it.length() > 1_000_000) found.add(it) } } catch (_: Throwable) {}
        }
        return found.distinctBy { it.absolutePath }.maxByOrNull { it.length() }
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
            info = "Offline map: ${f.absolutePath} (${f.length() / 1_000_000} MB)"
            true
        } catch (e: Throwable) { info = "Offline map failed to open: ${e.message}"; false }
    }

    fun styleJson(ctx: Context, name: String): String {
        val s = server!!
        val j = JSONObject(ctx.assets.open("styles/$name.json").bufferedReader().use { it.readText() })
        val srcs = j.getJSONObject("sources")
        srcs.remove("ne2_shaded")
        val tiles = JSONArray().put(s.base + "/t/{z}/{x}/{y}.pbf")
        srcs.put("openmaptiles", JSONObject().put("type", "vector").put("tiles", tiles).put("minzoom", 0).put("maxzoom", 14)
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
    @Volatile var info: String = "No offline routing file (*.mroute) found"

    @Synchronized fun start(ctx: Context): Boolean {
        if (router != null) return true
        return try {
            val found = ArrayList<File>()
            for (d in OfflineMap.dirs(ctx)) try { d.listFiles()?.forEach { if (it.isFile && it.name.endsWith(".mroute", true) && it.length() > 1_000_000) found.add(it) } } catch (_: Throwable) {}
            val f = found.distinctBy { it.absolutePath }.maxByOrNull { it.length() }
            if (f == null) { info = "No *.mroute file found. Put egypt.mroute next to the map file."; return false }
            router = OfflineRouter(f)
            info = "Offline routing: ${f.absolutePath} (${f.length() / 1_000_000} MB)"
            true
        } catch (e: Throwable) { info = "Offline routing failed to open: ${e.javaClass.simpleName} ${e.message}"; false }
    }

    fun route(from: Pt, to: Pt, preferEnglish: Boolean): Route {
        val r = router!!.route(from.lat, from.lon, to.lat, to.lon)
        val pts = ArrayList<Pt>(r.lat.size)
        for (i in r.lat.indices) pts.add(Pt(r.lat[i], r.lon[i]))
        val steps = ArrayList<RStep>()
        for (i in r.type.indices) {
            val nm = if (preferEnglish && r.nameEn[i].isNotEmpty()) r.nameEn[i] else r.nameLocal[i]
            steps.add(RStep(r.type[i], r.mod[i], r.exit[i], nm, r.sDist[i], r.sDur[i], r.sAlong[i], Pt(r.sLat[i], r.sLon[i])))
        }
        return Route(pts, r.cum, steps, r.distance, r.duration)
    }
}
