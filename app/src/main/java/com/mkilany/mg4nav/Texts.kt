package com.mkilany.mg4nav

import kotlin.math.roundToInt

/** Maps OSRM maneuvers to cluster icon ids (EU/UK Telenav set) and to display text. */
object Texts {
    fun icon(s: RStep): Int {
        val m = s.modifier
        fun lr(left: Int, right: Int, other: Int) = if (m.contains("left")) left else if (m.contains("right")) right else other
        return when (s.type) {
            "turn", "end of road" -> when (m) {
                "uturn" -> Icon.U_TURN_LEFT
                "sharp left" -> 8; "sharp right" -> 7
                "slight left" -> Icon.SLIGHT_LEFT; "slight right" -> Icon.SLIGHT_RIGHT
                "left" -> Icon.TURN_LEFT; "right" -> Icon.TURN_RIGHT
                else -> Icon.CONTINUE
            }
            "new name", "continue", "depart" -> when (m) {
                "slight left" -> Icon.SLIGHT_LEFT; "slight right" -> Icon.SLIGHT_RIGHT
                "left" -> Icon.TURN_LEFT; "right" -> Icon.TURN_RIGHT
                "uturn" -> Icon.U_TURN_LEFT
                else -> Icon.CONTINUE
            }
            "merge" -> lr(33, 35, Icon.CONTINUE)
            "on ramp" -> lr(34, 32, Icon.CONTINUE)
            "off ramp" -> lr(36, 37, Icon.CONTINUE)
            "fork" -> lr(Icon.KEEP_LEFT, Icon.KEEP_RIGHT, Icon.CONTINUE)
            "roundabout", "rotary", "roundabout turn", "exit roundabout", "exit rotary" -> when {
                m.contains("left") -> 10
                m.contains("right") -> 11
                m == "uturn" -> 12
                else -> Icon.ROUNDABOUT_12
            }
            "arrive" -> lr(Icon.DEST_LEFT, Icon.DEST_RIGHT, Icon.DEST_AHEAD)
            else -> Icon.CONTINUE
        }
    }

    fun glyph(s: RStep): String = when {
        s.type == "arrive" -> "\u25CF"
        s.type.contains("round") || s.type == "rotary" -> "\u21BB"
        s.modifier == "uturn" -> "\u21A9"
        s.modifier == "sharp left" || s.modifier == "left" -> "\u2190"
        s.modifier == "sharp right" || s.modifier == "right" -> "\u2192"
        s.modifier == "slight left" -> "\u2196"
        s.modifier == "slight right" -> "\u2197"
        else -> "\u2191"
    }

    private fun dirEn(m: String) = when (m) {
        "sharp left" -> "sharp left"; "sharp right" -> "sharp right"
        "slight left" -> "slight left"; "slight right" -> "slight right"
        "left" -> "left"; "right" -> "right"; else -> ""
    }
    private fun dirAr(m: String) = when (m) {
        "sharp left" -> "حادًا لليسار"; "sharp right" -> "حادًا لليمين"
        "slight left" -> "قليلًا لليسار"; "slight right" -> "قليلًا لليمين"
        "left" -> "لليسار"; "right" -> "لليمين"; else -> ""
    }

    fun instruction(s: RStep, ar: Boolean): String {
        val d = if (ar) dirAr(s.modifier) else dirEn(s.modifier)
        val base = if (!ar) when (s.type) {
            "arrive" -> if (d.isNotEmpty() && (s.modifier == "left" || s.modifier == "right")) "Destination on the $d" else "You have arrived"
            "depart" -> "Head out"
            "merge" -> "Merge $d".trim()
            "on ramp" -> "Take the ramp $d".trim()
            "off ramp" -> "Take the exit $d".trim()
            "fork" -> "Keep $d".trim()
            "roundabout", "rotary", "roundabout turn" ->
                if (s.exit > 0) "At the roundabout take exit ${s.exit}" else "Enter the roundabout"
            "exit roundabout", "exit rotary" -> "Exit the roundabout"
            else -> when {
                s.modifier == "uturn" -> "Make a U-turn"
                s.modifier == "straight" || d.isEmpty() -> "Continue straight"
                s.modifier.startsWith("slight") || s.modifier.startsWith("sharp") -> "Turn $d"
                else -> "Turn $d"
            }
        } else when (s.type) {
            "arrive" -> if (s.modifier == "left" || s.modifier == "right") "الوجهة ${dirAr(s.modifier)}" else "لقد وصلت"
            "depart" -> "ابدأ التحرك"
            "merge" -> "اندمج $d".trim()
            "on ramp" -> "ادخل المنحدر $d".trim()
            "off ramp" -> "اخرج من المخرج $d".trim()
            "fork" -> "الزم $d".trim()
            "roundabout", "rotary", "roundabout turn" ->
                if (s.exit > 0) "في الدوّار اتخذ المخرج ${s.exit}" else "ادخل الدوّار"
            "exit roundabout", "exit rotary" -> "اخرج من الدوّار"
            else -> when {
                s.modifier == "uturn" -> "ادخل دورة للخلف"
                s.modifier == "straight" || d.isEmpty() -> "استمر للأمام"
                else -> "انعطف $d"
            }
        }
        val showName = s.name.isNotBlank() && s.type != "arrive" && s.type != "depart"
        return if (showName) (if (ar) "$base إلى ${s.name}" else "$base onto ${s.name}") else base
    }

    fun fmtDist(m: Double, ar: Boolean): String {
        val txt = if (m >= 1000) String.format(java.util.Locale.US, "%.1f", m / 1000) + (if (ar) " كم" else " km")
        else (if (m >= 100) (m / 10).roundToInt() * 10 else (m / 5).roundToInt() * 5).toString() + (if (ar) " م" else " m")
        return txt
    }
}
