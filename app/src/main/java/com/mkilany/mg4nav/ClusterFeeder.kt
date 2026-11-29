package com.mkilany.mg4nav

import android.content.SharedPreferences

/** Pushes guidance to the cluster, only when values changed. Guide status ints come from prefs (set in the M1 test screen). */
class ClusterFeeder(private val client: SaicMapServiceClient, private val prefs: SharedPreferences) {
    var active = false
        private set
    private var lIcon = -1; private var lDist = -1; private var lText = ""; private var lRoad = ""
    private var lRem = -1; private var lMin = -1; private var lAt = 0L

    private fun start() = prefs.getInt("guideStart", 1)
    private fun finish() = prefs.getInt("guideFinish", 0)

    fun begin() {
        if (active) return
        client.isMapNavigating(true)
        client.requestProjection()
        client.guideStatusChange(start())
        active = true
        lIcon = -1; lDist = -1; lText = ""; lRoad = ""; lRem = -1; lMin = -1
    }

    private fun roundDist(m: Int) = when {
        m >= 1000 -> (m / 50) * 50
        m >= 200 -> (m / 10) * 10
        else -> (m / 5) * 5
    }

    fun update(icon: Int, distM: Int, text: String, road: String, remM: Int, remMin: Int) {
        if (!active) return
        val d = roundDist(distM)
        if (icon != lIcon || d != lDist || text != lText) {
            client.guideInfosChange(icon, d, text); lIcon = icon; lDist = d; lText = text
        }
        if (road != lRoad) { client.roadInfoChange(road); lRoad = road }
        val now = System.currentTimeMillis()
        if (now - lAt > 5000) {
            val r = (remM / 50) * 50
            if (r != lRem) { client.remainingDistanceChange(r); lRem = r }
            if (remMin != lMin) { client.remainingTimesChange(remMin); lMin = remMin }
            lAt = now
        }
    }

    fun end() {
        if (!active) return
        client.guideStatusChange(finish())
        client.isMapNavigating(false)
        active = false
    }
}
