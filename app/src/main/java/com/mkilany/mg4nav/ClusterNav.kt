package com.mkilany.mg4nav

import android.os.Handler
import android.os.Looper

/** EU/UK Telenav icon ids (ClusterIdTelenav, ic_tbt_N) from the Mapper README. */
object Icon {
    const val CONTINUE = 0; const val TURN_LEFT = 1; const val TURN_RIGHT = 2
    const val SLIGHT_LEFT = 3; const val SLIGHT_RIGHT = 4
    const val U_TURN_LEFT = 5; const val ROUNDABOUT_12 = 9
    const val KEEP_LEFT = 17; const val KEEP_RIGHT = 18
    const val DEST_AHEAD = 20; const val DEST_LEFT = 21; const val DEST_RIGHT = 22
}

data class Step(val icon: Int, val distanceM: Int, val text: String, val road: String)

/**
 * Plays a scripted route to the cluster, then ends guidance.
 * guideStart / guideFinish are the int values for guideStatusChange. They are NOT
 * published in the reference README, so they are configurable from the UI.
 */
class ClusterNav(private val client: SaicMapServiceClient, private val log: (String) -> Unit) {
    var guideStart = 1
    var guideFinish = 0
    private val h = Handler(Looper.getMainLooper())
    @Volatile private var running = false

    val fakeRoute = listOf(
        Step(Icon.CONTINUE, 1200, "Continue straight", "Road 90"),
        Step(Icon.TURN_RIGHT, 600, "Turn right", "Road 90"),
        Step(Icon.KEEP_LEFT, 450, "Keep left", "Ring Road"),
        Step(Icon.ROUNDABOUT_12, 300, "Roundabout, straight", "Ring Road"),
        Step(Icon.TURN_LEFT, 200, "Turn left", "Nile Corniche"),
        Step(Icon.DEST_RIGHT, 80, "Destination on right", "Nile Corniche")
    )

    fun start() {
        if (running) return
        running = true
        client.isMapNavigating(true)
        client.requestProjection()
        client.guideStatusChange(guideStart)
        var totalM = fakeRoute.sumOf { it.distanceM }
        var idx = 0
        val tick = object : Runnable {
            override fun run() {
                if (!running) return
                if (idx >= fakeRoute.size) { stop(); return }
                val s = fakeRoute[idx++]
                client.guideInfosChange(s.icon, s.distanceM, s.text)
                client.roadInfoChange(s.road)
                client.remainingDistanceChange(totalM)
                client.remainingTimesChange((totalM / 600).coerceAtLeast(1))
                totalM -= s.distanceM
                h.postDelayed(this, 4000)
            }
        }
        h.post(tick)
    }

    /** Clean end of guidance. Safe to call repeatedly. */
    fun stop() {
        running = false
        h.removeCallbacksAndMessages(null)
        client.guideStatusChange(guideFinish)
        client.isMapNavigating(false)
        log("guidance finished")
    }

    fun sendSingle(icon: Int, dist: Int, text: String) {
        client.isMapNavigating(true); client.requestProjection()
        client.guideStatusChange(guideStart)
        client.guideInfosChange(icon, dist, text)
    }
}
