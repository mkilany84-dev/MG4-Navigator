package com.mkilany.mg4nav

import android.content.Context
import android.content.res.Configuration

/**
 * 1.42: what the cluster should look like right now.
 *
 * Order, changed in 1.42: the car's LIGHTS first, then the car's own day/night flag, then the unit's Android night bit,
 * then the sun at the car's position. 1.41 put the day/night flag first and returned early, so the light properties were
 * never read once that flag answered; the owner asked for the time of day AND the car's lights, and his lights-on test in
 * daylight left the cluster light.
 *
 * The light signal is VEH_SIDE_LGHT, the property the MG4Dash project calls the car's only real light signal, with the
 * encoding it documents: 0 = off, 3 = on. The day/night flag reads 0 in daylight on this unit and does not move with the
 * lights, so it is only ever a fallback.
 *
 * Nothing is trusted blindly: [Decision.raw] carries every value that was read and [Decision.source] names the input that
 * decided, so one photo of the settings line answers the next question.
 */
object DayNight {
    private const val P_DAYNIGHT = 289442317   // PMS_SYSTEM_DAY_NIGHT_MODE; 0 = day (seen on R67), non-zero = night
    private const val P_SIDE = 557880099       // VEH_SIDE_LGHT: 0 = off, 3 = on
    private const val P_HEAD = 289410560       // HEADLIGHTS_STATE, encoding not documented
    private const val P_DIP = 555782944        // DIPD_BEAM_LGHT (boolean type)
    private const val P_DRL = 557880145        // DRL (lit in daylight too, so never a night signal)
    private const val P_LIGHTSW = 557880119    // LIGHT_SWITCH_POS_STS
    private const val SIDE_ON = 3              // documented value for "position lights on"

    @Volatile private var lastNight: Boolean? = null

    class Decision(val night: Boolean, val source: String, val raw: String)

    /** [wantExtra] adds the diagnostic-only properties, used while the settings line is on screen. */
    fun decide(ctx: Context, lat: Double?, lon: Double?, wantExtra: Boolean): Decision {
        val side = Battery.readPropInt(ctx, P_SIDE)
        val head = Battery.readPropInt(ctx, P_HEAD)
        val car = Battery.readPropInt(ctx, P_DAYNIGHT)
        val sysNight = try {
            (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        } catch (_: Throwable) { false }
        val sun = if (lat != null && lon != null) sunIsNight(lat, lon) else null

        val sb = StringBuilder("lights=").append(side ?: "-").append("/").append(head ?: "-")
            .append(" car=").append(car ?: "-")
            .append(" sys=").append(if (sysNight) "night" else "day")
            .append(" sun=").append(if (sun == null) "?" else if (sun) "night" else "day")
        if (wantExtra) {
            sb.append(" drl=").append(Battery.readPropInt(ctx, P_DRL) ?: "-")
                .append(" sw=").append(Battery.readPropInt(ctx, P_LIGHTSW) ?: "-")
        }

        // 1. the lights. Position lights on is the documented, reliable signal; the headlight state is only used when
        //    the position lights cannot be read, because its encoding is not documented.
        val sideOn = side == SIDE_ON
        val headOn = head != null && head != 0
        if (sideOn) return out(true, "lights", sb)
        if (side == null && headOn) return out(true, "lights-head", sb)

        // 2. the car's own day/night flag: 0 = day on R67, anything else is night.
        if (car != null) return out(car != 0, "car", sb)

        // 3. the unit's night bit, trusted only when it says night (some units pin it to day all the time).
        if (sysNight) return out(true, "system", sb)

        // 4. the sun at the car's position.
        if (sun != null) return out(sun, "sun", sb)

        // Nothing readable: hold what we had rather than flipping.
        return out(lastNight ?: false, "hold", sb)
    }

    private fun out(night: Boolean, source: String, sb: StringBuilder): Decision {
        lastNight = night
        return Decision(night, source, sb.toString())
    }

    /** True when the sun is below about -2 degrees at this position (rough civil dusk/dawn). */
    fun sunIsNight(lat: Double, lon: Double): Boolean {
        val c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        val n = c.get(java.util.Calendar.DAY_OF_YEAR)
        val hrs = c.get(java.util.Calendar.HOUR_OF_DAY) + c.get(java.util.Calendar.MINUTE) / 60.0
        val decl = Math.toRadians(23.44 * Math.sin(2 * Math.PI * (284 + n) / 365.0))
        val h = Math.toRadians((hrs + lon / 15.0 - 12.0) * 15.0)
        val la = Math.toRadians(lat)
        val sinAlt = Math.sin(la) * Math.sin(decl) + Math.cos(la) * Math.cos(decl) * Math.cos(h)
        return sinAlt < Math.sin(Math.toRadians(-2.0))
    }
}
