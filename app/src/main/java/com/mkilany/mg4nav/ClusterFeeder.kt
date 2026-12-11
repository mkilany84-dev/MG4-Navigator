package com.mkilany.mg4nav

import android.content.SharedPreferences

/** Pushes guidance to the cluster, only when values changed. Guide status ints come from prefs (set in the M1 test screen). */
class ClusterFeeder(private val client: SaicMapServiceClient, private val prefs: SharedPreferences) {
    var active = false
        private set
    /** 1.40: true only once the car has actually accepted the guidance setup, so a photo can tell it apart. */
    @Volatile var startSent = false
        private set
    @Volatile private var updates = 0
    @Volatile private var lastWhat = "-"
    private var lIcon = -1; private var lDist = -1; private var lText = ""; private var lRoad = ""
    private var lRem = -1; private var lMin = -1; private var lAt = 0L

    private fun start() = prefs.getInt("guideStart", 1)
    private fun finish() = prefs.getInt("guideFinish", 0)

    fun begin() {
        if (active) return
        active = true
        lIcon = -1; lDist = -1; lText = ""; lRoad = ""; lRem = -1; lMin = -1
        updates = 0; lastWhat = "-"
        // These three are queued by the client when the binder is not alive yet, and re-sent on connect.
        startSent = setup()
        client.onConnected = { if (active) { if (setup()) startSent = true } }
    }

    /** The guidance setup: marks navigation on the car, asks for the projection, starts the guide status. */
    private fun setup(): Boolean {
        val nav = client.isMapNavigating(true) != null
        client.requestProjection()
        val st = client.guideStatusChange(start()) != null
        return nav && st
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
        updates++
        lastWhat = "$icon ${d}m"
    }

    fun end() {
        if (!active) return
        client.guideStatusChange(finish())
        client.isMapNavigating(false)
        active = false
        client.onConnected = null
    }

    /** One line for the status text and the settings row: what the cluster feed actually did. */
    fun status(): String = (if (active) "on" else "off") +
        ", connected=" + client.isConnected + ", startSent=" + startSent +
        ", updates=" + updates + ", last=" + lastWhat
}
