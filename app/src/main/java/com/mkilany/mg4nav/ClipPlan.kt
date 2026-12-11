package com.mkilany.mg4nav

/** Maps route steps and distances to the pre-recorded clip names (assets/clips/<lang>/<key>.ogg). */
object ClipPlan {
    private val dists = intArrayOf(50, 100, 150, 200, 250, 300, 400, 500, 600, 800, 1000, 1500, 2000, 3000, 5000)

    fun distKey(m: Double): String? {
        if (m < 40) return null
        var best = dists[0]; var bd = Double.MAX_VALUE
        for (d in dists) { val x = Math.abs(d - m); if (x < bd) { bd = x; best = d } }
        return "d$best"
    }

    fun camKey(maxKmh: Int): String {
        if (maxKmh <= 0) return "cam"
        val v = (Math.round(maxKmh / 10.0) * 10).toInt().coerceIn(20, 140)
        return "cam_$v"
    }

    fun maneuver(s: RStep): String {
        val m = s.modifier
        val l = m.contains("left"); val r = m.contains("right")
        return when (s.type) {
            "arrive" -> if (l) "dest_left" else if (r) "dest_right" else "arrive"
            "depart" -> "depart"
            "merge" -> if (l) "merge_left" else if (r) "merge_right" else "merge"
            "on ramp" -> if (l) "ramp_left" else if (r) "ramp_right" else "ramp"
            "off ramp" -> if (l) "exit_left" else if (r) "exit_right" else "exit"
            "fork" -> if (l) "keep_left" else if (r) "keep_right" else "straight"
            "roundabout", "rotary", "roundabout turn" -> if (s.exit in 1..6) "rb_" + s.exit else "rb_enter"
            "exit roundabout", "exit rotary" -> "rb_exit"
            else -> when {
                m == "uturn" -> "uturn"
                m == "straight" || (!l && !r) -> "straight"
                m == "sharp left" -> "sharp_left"
                m == "sharp right" -> "sharp_right"
                m == "slight left" -> "slight_left"
                m == "slight right" -> "slight_right"
                l -> "turn_left"
                else -> "turn_right"
            }
        }
    }
}
