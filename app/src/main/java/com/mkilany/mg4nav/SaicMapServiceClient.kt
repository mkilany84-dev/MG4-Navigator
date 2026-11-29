package com.mkilany.mg4nav

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel

/**
 * Minimal client for SAIC's MapService binder (cluster / IPK navigation tab).
 *
 * Transaction numbers and names come from the public README of
 * jamakr4/MG4-AA-IPK-NavigationMapper (documented on an EU/UK firmware, _eh32_eu_P).
 * Argument order follows the documented method signatures. Nothing here has been
 * run on a real car by the author: see README.
 */
class SaicMapServiceClient(private val ctx: Context, private val log: (String) -> Unit) {

    companion object {
        const val PKG = "com.saicmotor.adapterservice"
        const val CLS = "com.saicmotor.adapterservice.services.MapService"
        const val DESCRIPTOR = "com.saicmotor.adapterservice.IMapService"

        const val TX_IS_MAP_NAVIGATING = 22
        const val TX_REQUEST_PROJECTION = 27
        const val TX_GUIDE_STATUS_CHANGE = 29
        const val TX_GUIDE_INFOS_CHANGE = 30
        const val TX_ROAD_INFO_CHANGE = 31
        const val TX_REMAINING_TIMES_CHANGE = 38
        const val TX_REMAINING_DISTANCE_CHANGE = 39
    }

    private var binder: IBinder? = null
    val isConnected: Boolean get() = binder?.isBinderAlive == true

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            binder = service
            log("MapService connected")
        }
        override fun onServiceDisconnected(name: ComponentName) {
            binder = null
            log("MapService disconnected")
        }
    }

    fun bind() {
        val i = Intent().setComponent(ComponentName(PKG, CLS))
        val ok = try { ctx.bindService(i, conn, Context.BIND_AUTO_CREATE) } catch (e: SecurityException) {
            log("bind denied: ${e.message}"); false
        }
        log("bindService -> $ok")
    }

    fun unbind() {
        try { ctx.unbindService(conn) } catch (_: Exception) {}
        binder = null
        log("unbound")
    }

    /** Runs one transaction; returns first int of the reply (0 if none), or null on failure. */
    private fun tx(code: Int, name: String, write: (Parcel) -> Unit): Int? {
        val b = binder
        if (b == null || !b.isBinderAlive) { log("$name: not connected"); return null }
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            write(data)
            b.transact(code, data, reply, 0)
            reply.readException()
            val r = if (reply.dataAvail() >= 4) reply.readInt() else 0
            log("$name -> $r")
            r
        } catch (e: Exception) {
            log("$name FAILED: ${e.javaClass.simpleName}: ${e.message}")
            null
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    fun isMapNavigating(on: Boolean) = tx(TX_IS_MAP_NAVIGATING, "isMapNavigating($on)") { it.writeInt(if (on) 1 else 0) }
    fun requestProjection() = tx(TX_REQUEST_PROJECTION, "requestProjection()") { }
    fun guideStatusChange(status: Int) = tx(TX_GUIDE_STATUS_CHANGE, "guideStatusChange($status)") { it.writeInt(status) }
    fun guideInfosChange(iconId: Int, distanceM: Int, text: String) =
        tx(TX_GUIDE_INFOS_CHANGE, "guideInfosChange($iconId,$distanceM,'$text')") {
            it.writeInt(iconId); it.writeInt(distanceM); it.writeString(text)
        }
    fun roadInfoChange(road: String) = tx(TX_ROAD_INFO_CHANGE, "roadInfoChange('$road')") { it.writeString(road) }
    fun remainingTimesChange(minutes: Int) = tx(TX_REMAINING_TIMES_CHANGE, "remainingTimesChange($minutes)") { it.writeInt(minutes) }
    fun remainingDistanceChange(meters: Int) = tx(TX_REMAINING_DISTANCE_CHANGE, "remainingDistanceChange($meters)") { it.writeInt(meters) }
}
