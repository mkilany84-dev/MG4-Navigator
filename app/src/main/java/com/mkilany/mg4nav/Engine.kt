package com.mkilany.mg4nav

import org.json.JSONObject
import kotlin.math.*

data class Pt(val lat: Double, val lon: Double)

/** One OSRM step. [at] is where its maneuver happens (the start of the step). */
data class RStep(
    val type: String, val modifier: String, val exit: Int, val name: String,
    val distance: Double, val duration: Double, val startAlong: Double, val at: Pt
)

class Route(val pts: List<Pt>, val cum: DoubleArray, val steps: List<RStep>, val distance: Double, val duration: Double)

object Geo {
    private const val R = 6371000.0
    fun dist(a: Pt, b: Pt): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).pow(2)
        return 2 * R * asin(min(1.0, sqrt(h)))
    }
    fun bearing(a: Pt, b: Pt): Double {
        val y = sin(Math.toRadians(b.lon - a.lon)) * cos(Math.toRadians(b.lat))
        val x = cos(Math.toRadians(a.lat)) * sin(Math.toRadians(b.lat)) -
            sin(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * cos(Math.toRadians(b.lon - a.lon))
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }
}

object OsrmParser {
    /** Parses an OSRM /route response requested with steps=true&geometries=geojson&overview=full. */
    fun parse(json: String): Route? {
        val o = JSONObject(json)
        if (o.optString("code") != "Ok") return null
        val r = o.getJSONArray("routes").getJSONObject(0)
        val pts = ArrayList<Pt>()
        data class Raw(val type: String, val mod: String, val exit: Int, val name: String, val d: Double, val t: Double, val idx: Int, val at: Pt)
        val raws = ArrayList<Raw>()
        val legs = r.getJSONArray("legs")
        for (li in 0 until legs.length()) {
            val steps = legs.getJSONObject(li).getJSONArray("steps")
            for (si in 0 until steps.length()) {
                val s = steps.getJSONObject(si)
                val coords = s.getJSONObject("geometry").getJSONArray("coordinates")
                var first = -1
                for (ci in 0 until coords.length()) {
                    val c = coords.getJSONArray(ci)
                    val p = Pt(c.getDouble(1), c.getDouble(0))
                    if (pts.isNotEmpty() && ci == 0 && Geo.dist(pts.last(), p) < 0.5) { first = pts.size - 1; continue }
                    pts.add(p)
                    if (first < 0) first = pts.size - 1
                }
                if (first < 0) first = max(0, pts.size - 1)
                val m = s.getJSONObject("maneuver")
                val loc = m.getJSONArray("location")
                raws.add(Raw(m.optString("type"), m.optString("modifier", ""), m.optInt("exit", 0),
                    s.optString("name", ""), s.optDouble("distance", 0.0), s.optDouble("duration", 0.0),
                    first, Pt(loc.getDouble(1), loc.getDouble(0))))
            }
        }
        if (pts.size < 2) return null
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) cum[i] = cum[i - 1] + Geo.dist(pts[i - 1], pts[i])
        val steps = raws.map { RStep(it.type, it.mod, it.exit, it.name, it.d, it.t, cum[min(it.idx, cum.size - 1)], it.at) }
        return Route(pts, cum, steps, cum.last(), r.optDouble("duration", cum.last() / 12.0))
    }
}

data class Progress(
    val along: Double, val cross: Double, val stepIdx: Int, val next: RStep?,
    val distToNext: Double, val remaining: Double, val remainingSec: Double,
    val arrived: Boolean, val offRoute: Boolean
)

/** Matches position fixes to a route and tells what the next maneuver is. */
class Guidance(val route: Route) {
    private var seg = 0
    private var offCount = 0

    private fun scan(lat: Double, lon: Double, from: Int, to: Int): DoubleArray {
        var bestCross = Double.MAX_VALUE; var bestSeg = from; var bestAlong = 0.0
        val kx = cos(Math.toRadians(lat)) * 111320.0
        val ky = 110574.0
        for (i in from..to) {
            val a = route.pts[i]; val b = route.pts[i + 1]
            val bx = (b.lon - a.lon) * kx; val by = (b.lat - a.lat) * ky
            val px = (lon - a.lon) * kx; val py = (lat - a.lat) * ky
            val len2 = bx * bx + by * by
            val t = if (len2 < 1e-9) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
            val cx = px - t * bx; val cy = py - t * by
            val d = hypot(cx, cy)
            if (d < bestCross) { bestCross = d; bestSeg = i; bestAlong = route.cum[i] + t * (route.cum[i + 1] - route.cum[i]) }
        }
        return doubleArrayOf(bestCross, bestSeg.toDouble(), bestAlong)
    }

    fun update(lat: Double, lon: Double): Progress {
        val n = route.pts.size
        var best = scan(lat, lon, max(0, seg - 3), min(n - 2, seg + 150))
        if (best[0] > 60) {
            val g = scan(lat, lon, 0, n - 2)
            if (g[0] < best[0]) best = g
        }
        seg = best[1].toInt()
        val cross = best[0]; val along = best[2]
        offCount = if (cross > 45) offCount + 1 else 0
        var k = 0
        for (i in route.steps.indices) if (route.steps[i].startAlong <= along + 0.5) k = i
        // Skip "exit roundabout" steps: the roundabout entry step already says which exit to take.
        var nk = k + 1
        while (nk < route.steps.size - 1 && route.steps[nk].type.startsWith("exit ")) nk++
        val next = route.steps.getOrNull(nk)
        val dNext = max(0.0, (next?.startAlong ?: route.distance) - along)
        val rem = max(0.0, route.distance - along)
        val remSec = if (route.distance > 0) route.duration * rem / route.distance else 0.0
        return Progress(along, cross, k, next, dNext, rem, remSec, rem < 30.0, offCount >= 3)
    }
}

/** Moves a fake car along a route for parked testing. */
class Simulator(private val route: Route, private val speedMps: Double) {
    var along = 0.0
    fun step(seconds: Double): Triple<Pt, Double, Boolean> {
        along = min(route.distance, along + speedMps * seconds)
        var i = 0
        while (i < route.pts.size - 2 && route.cum[i + 1] < along) i++
        val a = route.pts[i]; val b = route.pts[i + 1]
        val seg = route.cum[i + 1] - route.cum[i]
        val t = if (seg < 1e-6) 0.0 else ((along - route.cum[i]) / seg).coerceIn(0.0, 1.0)
        val p = Pt(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)
        return Triple(p, Geo.bearing(a, b), along >= route.distance)
    }
}
