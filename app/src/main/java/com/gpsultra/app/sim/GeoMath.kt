package com.gpsultra.app.sim

import com.gpsultra.app.model.LatLon
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object GeoMath {
    private const val EARTH_RADIUS = 6371008.8

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)

    fun distance(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val dLat = rad(bLat - aLat)
        val dLon = rad(bLon - aLon)
        val h = sin(dLat / 2) * sin(dLat / 2) +
                cos(rad(aLat)) * cos(rad(bLat)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    fun distance(a: LatLon, b: LatLon) = distance(a.lat, a.lon, b.lat, b.lon)

    /** Initial bearing from a to b in degrees [0, 360). */
    fun bearing(a: LatLon, b: LatLon): Double {
        val p1 = rad(a.lat)
        val p2 = rad(b.lat)
        val dl = rad(b.lon - a.lon)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (deg(atan2(y, x)) + 360.0) % 360.0
    }

    fun destination(from: LatLon, bearingDeg: Double, distanceM: Double): LatLon {
        val d = distanceM / EARTH_RADIUS
        val b = rad(bearingDeg)
        val p1 = rad(from.lat)
        val l1 = rad(from.lon)
        val p2 = asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(b))
        val l2 = l1 + atan2(sin(b) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
        return LatLon(deg(p2), normalizeLon(deg(l2)))
    }

    /** Linear interpolation, safe across the antimeridian. Fine for the short segments we use. */
    fun interpolate(a: LatLon, b: LatLon, f: Double): LatLon {
        var dLon = b.lon - a.lon
        if (dLon > 180) dLon -= 360
        if (dLon < -180) dLon += 360
        return LatLon(a.lat + (b.lat - a.lat) * f, normalizeLon(a.lon + dLon * f))
    }

    /** Smallest absolute difference between two bearings, 0..180. */
    fun angleDiff(a: Double, b: Double): Double {
        val d = abs(((b - a) % 360.0 + 540.0) % 360.0 - 180.0)
        return d
    }

    /** Moves from angle a towards b by fraction f along the shortest arc. */
    fun lerpAngle(a: Double, b: Double, f: Double): Double {
        val diff = ((b - a) % 360.0 + 540.0) % 360.0 - 180.0
        return (a + diff * f + 360.0) % 360.0
    }

    fun offsetMeters(p: LatLon, eastM: Double, northM: Double): LatLon {
        val dLat = northM / EARTH_RADIUS
        val dLon = eastM / (EARTH_RADIUS * cos(rad(p.lat)).coerceAtLeast(1e-6))
        return LatLon(p.lat + deg(dLat), normalizeLon(p.lon + deg(dLon)))
    }

    fun normalizeLon(lon: Double): Double {
        var l = lon
        while (l > 180) l -= 360
        while (l < -180) l += 360
        return l
    }

    fun pathLength(points: List<LatLon>): Double {
        var t = 0.0
        for (i in 0 until points.size - 1) t += distance(points[i], points[i + 1])
        return t
    }
}
