package com.mkilany.mg4nav

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import java.lang.reflect.Method

/**
 * Read-only battery telemetry for the MG4 head unit, written for this app from the public
 * docs and source of malys/EVABRPUploader (MIT) and the MG4Dash approach. No EVHardware
 * code is used (its licence is noncommercial); the binder constants below are implementation
 * facts of the car, not copied code.
 *
 * Primary path (the same one the stock charging screen uses):
 *   hub service com.saicmotor.service.vehicle / .VehicleService (IHubService)
 *   -> transaction 1 with the name "vehiclecharging" returns the charging binder
 *   (com.saicmotor.sdk.vehiclesettings.IVehicleChargingService)
 *   -> tx 3 = SOC float %, tx 4 = range int km, tx 9 = charging status int.
 *
 * Fallback (SWI68 vendor VHAL via CarPropertyManager over reflection):
 *   SOC 0x2160F404 (float %), range 0x2140F41C (int km),
 *   pack volts 0x2160F406 (float V), pack amps 0x2160F407 (float A) -> kW = V*A/1000,
 *   BMS charge status 0x2140F409 (int), AC plug 0x2140F43E, DC plug 0x2140F43F,
 *   energy since charge 0x2160A1BB (float kWh).
 *   These ids are confirmed on SWI68 R69 and assumed on R67; every value is validated and
 *   any failure reads as null ("unreadable"), never as zero.
 *
 * Confirmed on the owner's SWI68 R67 (Dec 2, diagnostic screen): hub path reads SOC (48%)
 * and range (257 km) and charging=no correctly; hub charge power returns nothing ("-"),
 * VHAL power not reached because the hub answers first. SOC/range are the values we ship.
 *
 * Hard rules: never a SET transaction, every call in try/catch, null means unreadable.
 */
object Battery {

    private const val HUB_PKG = "com.saicmotor.service.vehicle"
    private const val HUB_ACTION = "com.saicmotor.service.vehicle.VehicleService"
    private const val HUB_DESC = "com.saicmotor.sdk.vehiclesettings.IHubService"
    private const val TX_GET_SERVICE = 1
    private const val CHG_NAME = "vehiclecharging"
    private const val CHG_DESC = "com.saicmotor.sdk.vehiclesettings.IVehicleChargingService"
    private const val TX_SOC = 3
    private const val TX_RANGE_KM = 4
    private const val TX_CHG_STATUS = 9

    private const val P_SOC = 0x2160F404
    private const val P_RANGE = 0x2140F41C
    private const val P_VOLTS = 0x2160F406
    private const val P_AMPS = 0x2160F407
    private const val P_BMS_STATUS = 0x2140F409
    private const val P_PLUG_AC = 0x2140F43E
    private const val P_PLUG_DC = 0x2140F43F
    private const val P_KWH_SINCE_CHARGE = 0x2160A1BB

    /** One telemetry sample; every field null means "the car would not say". [source] notes which path answered. */
    class Reading {
        var socPct: Float? = null
        var rangeKm: Int? = null
        var charging: Boolean? = null
        var chargePowerKw: Float? = null
        var kwhSinceCharge: Float? = null
        var socSource = ""
        var rangeSource = ""
        var powerSource = ""
        val anyReadable: Boolean get() = socPct != null || rangeKm != null || chargePowerKw != null
    }

    // ---------- hub binding ----------

    @Volatile private var hubBinder: IBinder? = null
    @Volatile private var chgBinder: IBinder? = null
    @Volatile private var bound = false

    private val hubConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) { hubBinder = service }
        override fun onServiceDisconnected(name: ComponentName?) { hubBinder = null; chgBinder = null }
    }

    /** Idempotent; safe to call on every poll. Never throws. */
    fun connect(ctx: Context) {
        if (bound) return
        bound = true
        try {
            val i = Intent(HUB_ACTION).setPackage(HUB_PKG)
            ctx.applicationContext.bindService(i, hubConn, Context.BIND_AUTO_CREATE)
        } catch (_: Throwable) {}
    }

    private fun chargingBinder(): IBinder? {
        val hub = hubBinder?.takeIf { it.isBinderAlive } ?: run { chgBinder = null; return null }
        chgBinder?.takeIf { it.isBinderAlive }?.let { return it }
        val sub = transact(hub, HUB_DESC, TX_GET_SERVICE, { it.writeString(CHG_NAME) }) { it.readStrongBinder() }
        chgBinder = sub
        return sub
    }

    // ---------- vendor VHAL fallback (reflection; android.car is not on our classpath) ----------

    @Volatile private var cpm: Any? = null
    @Volatile private var cpmTried = false
    @Volatile private var carRef: Any? = null
    @Volatile private var carConnected = false
    @Volatile var vhalErr: String = "not tried"
    @Volatile private var getFloatM: Method? = null
    @Volatile private var getIntM: Method? = null

    @Volatile var carDiag: String = "not probed"
    @Volatile private var carStartedAt = 0L
    @Volatile private var carAttempts = 0

    private fun probeCar(ctx: Context) {
        val sb = StringBuilder()
        try {
            val pm = ctx.packageManager
            sb.append("automotive=").append(pm.hasSystemFeature("android.hardware.type.automotive"))
            val i = Intent("android.car.ICar").setPackage("com.android.car")
            val ri = pm.resolveService(i, 0)
            sb.append(" carService=").append(if (ri != null) "found" else "NOT FOUND")
            try { Class.forName("android.car.Car"); sb.append(" carClass=yes") } catch (_: Throwable) { sb.append(" carClass=NO") }
            sb.append(" perms:")
            for (pn in listOf("CAR_VENDOR_EXTENSION", "CAR_INFO", "CAR_ENERGY", "CAR_POWERTRAIN")) {
                val g = ctx.checkSelfPermission("android.car.permission." + pn) == android.content.pm.PackageManager.PERMISSION_GRANTED
                sb.append(" ").append(pn.removePrefix("CAR_")).append("=").append(if (g) "yes" else "no")
            }
        } catch (e: Throwable) { sb.append("probe failed ").append(e.javaClass.simpleName) }
        carDiag = sb.toString()
    }

    private fun startCar(ctx: Context) {
        carAttempts++
        carStartedAt = System.currentTimeMillis()
        try {
            val carClass = Class.forName("android.car.Car")
            val cpmClass = Class.forName("android.car.hardware.property.CarPropertyManager")
            getFloatM = cpmClass.getMethod("getFloatProperty", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            getIntM = cpmClass.getMethod("getIntProperty", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) { carConnected = true }
                override fun onServiceDisconnected(name: ComponentName?) { carConnected = false; cpm = null }
            }
            carRef = carClass.getMethod("createCar", Context::class.java, ServiceConnection::class.java)
                .invoke(null, ctx.applicationContext, conn)
            // Android 9: createCar(context, connection) does NOT connect by itself (MG4Dash CarProps.kt calls connect() too)
            carClass.getMethod("connect").invoke(carRef)
            vhalErr = "attempt " + carAttempts + ": car created + connect() called, waiting for callback"
        } catch (e: Throwable) { vhalErr = "createCar attempt " + carAttempts + ": " + (e.cause ?: e).javaClass.simpleName + " " + ((e.cause ?: e).message ?: "") }
    }

    private fun carPropertyManager(ctx: Context): Any? {
        if (cpm != null) return cpm
        if (!cpmTried) {
            cpmTried = true
            probeCar(ctx)
            // Car.createCar on the main thread (some builds require the caller's looper)
            android.os.Handler(android.os.Looper.getMainLooper()).post { startCar(ctx) }
            return null
        }
        val c = carRef
        if (carConnected && c != null) {
            try {
                val svc = try { Class.forName("android.car.Car").getField("PROPERTY_SERVICE").get(null) as String } catch (_: Throwable) { "property" }
                cpm = c.javaClass.getMethod("getCarManager", String::class.java).invoke(c, svc)
                vhalErr = if (cpm == null) "getCarManager(property) returned null" else "ok"
            } catch (e: Throwable) { vhalErr = "getCarManager: " + (e.cause ?: e).javaClass.simpleName + " " + ((e.cause ?: e).message ?: "") }
        } else if (!carConnected && carStartedAt > 0 && System.currentTimeMillis() - carStartedAt > 10000 && carAttempts < 6) {
            val old = carRef
            try { old?.javaClass?.getMethod("disconnect")?.invoke(old) } catch (_: Throwable) {}
            android.os.Handler(android.os.Looper.getMainLooper()).post { startCar(ctx) }
            vhalErr = "not connected after 10s, retrying (attempt " + (carAttempts + 1) + ")"
        } else if (!carConnected && carStartedAt > 0) vhalErr = "car service not connected (attempt " + carAttempts + ", " + ((System.currentTimeMillis() - carStartedAt) / 1000) + "s)"
        return cpm
    }

    private fun vhalFloat(ctx: Context, prop: Int): Float? {
        val m = carPropertyManager(ctx) ?: return null
        return try {
            val v = getFloatM?.invoke(m, prop, 0) as? Float
            v?.takeIf { it.isFinite() }
        } catch (_: Throwable) { null }
    }

    private fun vhalInt(ctx: Context, prop: Int): Int? {
        val m = carPropertyManager(ctx) ?: return null
        return try { getIntM?.invoke(m, prop, 0) as? Int } catch (e: Throwable) {
            vhalErr = "read 0x" + Integer.toHexString(prop) + ": " + (e.cause ?: e).javaClass.simpleName + " " + ((e.cause ?: e).message ?: ""); null }
    }

    /** Areas the car publishes its properties on, in the order MG4Dash tries them; the one that answers is remembered.
     *  1.42: 1.41 only tried 3 and 0, and 0x1000000 (the global area the lights and the day/night mode use) was missing. */
    private val PROP_AREAS = intArrayOf(0, 1, 4, 0x10, 0x40, 0x100, 117, 0x1000000)
    private val propArea = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    /** Read an int property from whichever area answers. Read-only, never throws, null means the car would not say.
     *  Used by DayNight; the battery path is untouched. */
    /** 1.44: one read on one area, for the speed-sign probe's sweep. No cache, no retries, null on any failure. */
    fun readPropIntArea(ctx: Context, prop: Int, area: Int): Int? {
        return try {
            val m = carPropertyManager(ctx) ?: return null
            getIntM?.invoke(m, prop, area) as? Int
        } catch (_: Throwable) { null }
    }

    fun readPropInt(ctx: Context, prop: Int): Int? {
        val m = carPropertyManager(ctx) ?: return null
        val cached = propArea[prop]
        val areas = if (cached != null) intArrayOf(cached) else PROP_AREAS
        for (a in areas) {
            try {
                val v = getIntM?.invoke(m, prop, a) as? Int ?: continue
                propArea[prop] = a
                return v
            } catch (_: Throwable) { }
        }
        return null
    }

    // ---------- parcel plumbing (token, transact, readException, result) ----------

    private fun <T> transact(b: IBinder, desc: String, code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): T? {
        val data = Parcel.obtain(); val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(desc); write(data)
            if (!b.transact(code, data, reply, 0)) return null
            reply.readException()
            read(reply)
        } catch (_: Throwable) { null } finally {
            try { data.recycle() } catch (_: Throwable) {}
            try { reply.recycle() } catch (_: Throwable) {}
        }
    }

    private fun chgFloat(code: Int): Float? =
        chargingBinder()?.let { transact(it, CHG_DESC, code, {}) { r -> r.readFloat() } }

    private fun chgInt(code: Int): Int? =
        chargingBinder()?.let { transact(it, CHG_DESC, code, {}) { r -> r.readInt() } }

    /** Item 24: cluster page (vendor property 0x21407b18): 0 trip, 1 navigation, 2 media, 3 call, 4 warnings, 5 settings, 6 active safety. Null when unreadable. */
    fun clusterTab(ctx: Context): Int? = vhalInt(ctx, 0x21407b18)

    // ---------- the one public read ----------

    /** One sample. Slow-poll this (30 s is plenty); never call on a hot path. Never throws. */
    fun read(ctx: Context): Reading {
        val r = Reading()
        try { connect(ctx) } catch (_: Throwable) {}

        // SOC: hub charging service, then vendor VHAL.
        try {
            val v = chgFloat(TX_SOC)?.takeIf { it in 0f..100f }
            if (v != null) { r.socPct = v; r.socSource = "hub" }
        } catch (_: Throwable) {}
        if (r.socPct == null) {
            val v = vhalFloat(ctx, P_SOC)?.takeIf { it in 0f..100f }
            if (v != null) { r.socPct = v; r.socSource = "vhal" }
        }

        // Range: hub, then vendor VHAL.
        try {
            val v = chgInt(TX_RANGE_KM)?.takeIf { it in 0..1500 }
            if (v != null) { r.rangeKm = v; r.rangeSource = "hub" }
        } catch (_: Throwable) {}
        if (r.rangeKm == null) {
            val v = vhalInt(ctx, P_RANGE)?.takeIf { it in 0..1500 }
            if (v != null) { r.rangeKm = v; r.rangeSource = "vhal" }
        }

        // Charging state: hub status, then vendor plug/status ids. Status codes are vendor-specific;
        // nonzero means "doing something with the plug" on SWI68, so treat 0 as not charging.
        try {
            val v = chgInt(TX_CHG_STATUS)
            if (v != null) r.charging = v != 0
        } catch (_: Throwable) {}
        if (r.charging == null) {
            val ac = vhalInt(ctx, P_PLUG_AC); val dc = vhalInt(ctx, P_PLUG_DC)
            if (ac != null || dc != null) r.charging = (ac ?: 0) != 0 || (dc ?: 0) != 0
        }

        // Charge power: V x A from the pack (SWI68 has no direct kW property).
        try {
            val volts = vhalFloat(ctx, P_VOLTS)?.takeIf { it in 100f..1000f }
            val amps = vhalFloat(ctx, P_AMPS)?.takeIf { kotlin.math.abs(it) <= 1000f }
            if (volts != null && amps != null) {
                r.chargePowerKw = volts * amps / 1000f
                r.powerSource = "vhal-va"
            }
        } catch (_: Throwable) {}

        // Energy taken since the charge started (kWh, car's own counter).
        r.kwhSinceCharge = vhalFloat(ctx, P_KWH_SINCE_CHARGE)?.takeIf { it in 0f..200f }

        return r
    }
}
