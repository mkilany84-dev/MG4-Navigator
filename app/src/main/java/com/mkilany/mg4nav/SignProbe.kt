package com.mkilany.mg4nav

import android.content.Context

/**
 * 1.44: the speed-sign probe (item 28). READ ONLY.
 *
 * No SAIC property id for a traffic sign is documented anywhere we have, and the MG4Dash grounding names none, so this
 * does not pretend to know one. It watches a fixed candidate set for 60 seconds and reports every value that CHANGES
 * while he drives past a sign. A sign property, if the car publishes one, is a value that moves when a sign appears.
 *
 * Candidate set: the 35 vehicle properties the grounding repo names, plus a window of 64 ids either side of the four
 * known vehicle-signal ids. Every read is a plain get on area 0: nothing is ever written, and an unknown id simply
 * comes back empty.
 */
object SignProbe {
    private const val WINDOW = 64
    private val BASES = intArrayOf(557880099, 555782944, 289442317, 289410560)

    /** Properties the MG4Dash project names, so a known value that moves is labelled instead of shown as a number. */
    private val KNOWN: Map<Int, String> = linkedMapOf(
                291518514 to "BAT_VOL",
        557873940 to "SWC_FUNCTION",
        557904907 to "ALTNG_CHRG_CRNT",
        557904908 to "CHRG_TRGT_SOC",
        557904909 to "RESER_CTRL",
        557904910 to "RESER_ST_HOUR",
        557904911 to "RESER_ST_MIN",
        557904912 to "RESER_SP_HOUR",
        557904913 to "RESER_SP_MIN",
        557904916 to "SPR_CHRG",
        557904917 to "BMS_CHRG_SP_RSN",
        557904937 to "DRVNG_PTC_HEAT",
        557904943 to "V2X_SP_SOC",
        557904944 to "V2X",
        559980951 to "OLD_ACC_AFT_CHRG",
        559980952 to "OLD_ACC_AFT_ST",
        559980953 to "OLD_TOTAL_AFT_CHRG",
        559980954 to "OLD_TOTAL_AFT_ST",
        559980961 to "OLD_RGEN_AFT_ST",
        559980962 to "OLD_RGEN_AFT_CHRG",
        559980964 to "REGEN_RNG_AFT_CHRG",
        559980987 to "CONS_TOTAL_AFT_CHRG",
        559980988 to "CONS_TOTAL_AFT_ST",
        559980989 to "CONS_ACCRY_AFT_CHRG",
        559980990 to "CONS_ACCRY_AFT_ST",
        559980991 to "CONS_RGEN_AFT_CHRG",
        559980992 to "CONS_RGEN_AFT_ST",
        559980993 to "CONS_ATC_AFT_CHRG",
        559980994 to "CONS_ATC_AFT_ST",
        560002054 to "BMS_PACK_VOL",
        560002055 to "BMS_PACK_CRNT",
        560002077 to "ELEC_CSUMP_PERKM",
        560002108 to "ONBD_CHRG_AC_CRNT",
        560002109 to "ONBD_CHRG_AC_VOL",
        561005086 to "CAL_DRIVE_HDL_TYPE"
    )

    private fun ids(): IntArray {
        val set = LinkedHashSet<Int>()
        set.addAll(KNOWN.keys)
        for (b in BASES) for (d in -WINDOW..WINDOW) set.add(b + d)
        return set.toIntArray().also { java.util.Arrays.sort(it) }
    }

    private fun label(id: Int): String = KNOWN[id] ?: ("0x" + Integer.toHexString(id))

    /**
     * Sweeps for [seconds], calling [onLine] with progress and [onDone] with the report he photographs. Runs on its own
     * thread. Nothing here touches the car.
     */
    fun run(ctx: Context, seconds: Int = 60, onLine: (String) -> Unit, onDone: (String) -> Unit) {
        val app = ctx.applicationContext
        Thread {
            val list = ids()
            val base = HashMap<Int, Int>(list.size)
            var readable = 0
            for (id in list) {
                val v = Battery.readPropIntArea(app, id, 0)
                if (v != null) { base[id] = v; readable++ }
            }
            val changes = LinkedHashMap<Int, String>()
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < seconds * 1000L) {
                Thread.sleep(2000)
                for (id in list) {
                    val v = Battery.readPropIntArea(app, id, 0) ?: continue
                    val was = base[id]
                    if (was == null) { base[id] = v; readable++; continue }
                    if (v != was) {
                        changes[id] = label(id) + " (" + id + "): " + was + " -> " + v
                        base[id] = v
                    }
                }
                val el = ((System.currentTimeMillis() - t0) / 1000).toInt()
                onLine("Watching " + list.size + " values (" + readable + " readable)\n" + el + " s of " + seconds + " s, " + changes.size + " changed")
            }
            val sb = StringBuilder()
            sb.append("SPEED-SIGN PROBE, ").append(seconds).append(" s\n")
            sb.append(list.size).append(" candidate values watched, ").append(readable).append(" readable, ")
                .append(changes.size).append(" changed\n\n")
            if (changes.isEmpty()) {
                sb.append("Nothing changed.\n\nEither the car does not publish a sign value, or none of the candidates is it.\n")
                sb.append("Run it again only if you passed a sign and it stayed empty; otherwise this answer is final.")
            } else {
                for (c in changes.values) sb.append(c).append("\n")
                sb.append("\nPhotograph this screen.")
            }
            onDone(sb.toString())
        }.start()
    }
}
