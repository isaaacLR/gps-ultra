package com.gpsultra.app.ui

import java.util.Locale
import kotlin.math.roundToInt

object Fmt {
    fun coords(lat: Double, lon: Double): String = String.format(Locale.US, "%.6f, %.6f", lat, lon)

    fun coord(v: Double): String = String.format(Locale.US, "%.6f", v)

    fun distance(m: Double): String =
        if (m < 1000) "${m.roundToInt()} m" else String.format(Locale.US, "%.2f km", m / 1000.0)

    fun radius(m: Double): String =
        if (m < 1000) "${m.roundToInt()} m" else String.format(Locale.US, "%.1f km", m / 1000.0)

    fun speed(mps: Double): String = String.format(Locale.US, "%.1f km/h", mps * 3.6)

    fun duration(sec: Double): String {
        if (sec.isNaN() || sec.isInfinite()) return "—"
        val s = sec.roundToInt()
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min"
            else -> String.format(Locale.US, "%d h %02d min", s / 3600, (s % 3600) / 60)
        }
    }
}
