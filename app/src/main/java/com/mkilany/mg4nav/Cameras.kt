package com.mkilany.mg4nav

import android.content.Context
import org.json.JSONArray

/** Speed camera warning points, extracted from the same Egypt OSM data the map is built from. */
data class SpeedCam(val pt: Pt, val maxKmh: Int)

object Cameras {
    @Volatile var list: List<SpeedCam> = emptyList(); private set

    fun load(ctx: Context) {
        list = try {
            val arr = JSONArray(ctx.assets.open("cameras_eg.json").bufferedReader().use { it.readText() })
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                SpeedCam(Pt(o.getDouble("lat"), o.getDouble("lon")), o.optString("max").toIntOrNull() ?: 0)
            }
        } catch (e: Exception) { emptyList() }
    }

    /** Index of the nearest camera within [maxM] metres of [p], with its distance in metres; null when none. */
    fun nearest(p: Pt, maxM: Double): Pair<Int, Double>? {
        var bi = -1; var bd = maxM
        for (i in list.indices) {
            val d = Geo.dist(p, list[i].pt)
            if (d < bd) { bd = d; bi = i }
        }
        return if (bi < 0) null else bi to bd
    }
}
