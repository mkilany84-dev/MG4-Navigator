package com.mkilany.mg4nav

import org.json.JSONObject

/**
 * TomTom live traffic for the personal build only: a flow-tile overlay on the map plus a
 * traffic-aware ETA next to the offline one. Everything here needs internet (the hotspot);
 * offline, the overlay silently shows nothing and the traffic ETA line disappears, so the
 * offline experience is unchanged. build.sh blanks KEY for the public build, and
 * BuildVariant.PUBLIC blocks every use as a second guard.
 */
object Traffic {
    /** 1.47: the key comes from the local untracked keys.local.properties at build time (build.gradle
     *  buildConfigField), and is empty when the build runs with -PnoKeys=1. The source tree never carries it. */
    val KEY: String = BuildConfig.TOMTOM_KEY

    /** 1.0 public: a key the user types in the settings wins; otherwise the built-in key of the personal build, and
     *  nothing at all in a public build with no key typed. Same rule Places uses, so one field feeds both. */
    fun userKey(ctx: android.content.Context?): String = try {
        ctx?.getSharedPreferences("mg4nav", android.content.Context.MODE_PRIVATE)?.getString("tt.key", "").orEmpty().trim()
    } catch (_: Throwable) { "" }

    fun effectiveKey(ctx: android.content.Context?): String {
        val own = userKey(ctx)
        if (own.isNotEmpty()) return own
        return if (BuildVariant.PUBLIC) "" else KEY
    }

    fun available(ctx: android.content.Context?): Boolean = effectiveKey(ctx).isNotEmpty()

    /** Raster flow tiles, relative-delay style (red = slower than free flow). {z}/{x}/{y} stay literal for MapLibre. */
    fun tileUrl(ctx: android.content.Context?): String =
        "https://api.tomtom.com/traffic/map/4/tile/flow/relative-delay/{z}/{x}/{y}.png?key=" + effectiveKey(ctx)

    /** Live with-traffic travel time in seconds from `from` to `to`, or null when offline or the call fails. */
    fun liveEtaSec(from: Pt, to: Pt, ctx: android.content.Context? = null): Int? {
        if (!available(ctx)) return null
        return try {
            val url = "https://api.tomtom.com/routing/1/calculateRoute/" +
                from.lat + "," + from.lon + ":" + to.lat + "," + to.lon +
                "/json?traffic=true&key=" + KEY
            val routes = JSONObject(Net.get(url, 8000)).getJSONArray("routes")
            routes.getJSONObject(0).getJSONObject("summary").getInt("travelTimeInSeconds")
        } catch (_: Throwable) { null }
    }
}
