package com.gpsultra.app.sim

import com.gpsultra.app.model.LatLon
import com.gpsultra.app.model.MovementMode
import com.gpsultra.app.model.RouteLoop
import com.gpsultra.app.model.SimConfig
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One simulated fix produced by a movement engine. */
data class SimPoint(
    val lat: Double,
    val lon: Double,
    val speed: Double,
    val bearing: Double,
    val pausedAtPoint: Boolean = false,
    val finished: Boolean = false
)

interface MovementEngine {
    fun step(dt: Double): SimPoint
}

/**
 * Smoothly varying speed factor around 1.0. Picks a new target every few seconds and eases
 * towards it, so speed changes feel like a person or vehicle, not random jitter.
 */
class SpeedModulator(private val variation: Double, private val rnd: Random) {
    private var factor = 1.0
    private var target = 1.0
    private var retargetIn = 0.0

    fun next(dt: Double): Double {
        if (variation <= 0.001) return 1.0
        retargetIn -= dt
        if (retargetIn <= 0) {
            target = 1.0 + (rnd.nextDouble() * 2 - 1) * variation
            retargetIn = 4.0 + rnd.nextDouble() * 10.0
        }
        val k = 1.0 - exp(-dt / 3.0)
        factor += (target - factor) * k
        return factor
    }
}

/**
 * Moves along a polyline with realistic kinematics: limited acceleration, braking before
 * stops and sharp corners, optional pauses at nodes and smooth speed variation.
 */
class PathTraverser(
    private val nodes: List<LatLon>,
    private val pauseAt: DoubleArray,
    private val baseSpeed: Double,
    variation: Double,
    private val continuous: Boolean,
    private val endSpeedFactor: Double,
    private val rnd: Random,
    initialSpeed: Double = 0.0
) {
    private val n = nodes.size
    private val segLen = DoubleArray(max(0, n - 1)) { GeoMath.distance(nodes[it], nodes[it + 1]) }
    private val segBearing = DoubleArray(max(0, n - 1)) { GeoMath.bearing(nodes[it], nodes[it + 1]) }
    private val totalLength = segLen.sum()
    private val accel = (baseSpeed * 0.35).coerceIn(0.35, 3.0)
    private val decel = accel * 1.25
    private val modulator = SpeedModulator(variation, rnd)

    private var seg = 0
    private var along = 0.0
    private var pauseLeft = 0.0
    private var pendingFinish = false

    var speed = initialSpeed
        private set
    var exitSpeed = 0.0
        private set
    var finished = n < 2 || totalLength < 0.5
        private set
    var bearing = initialBearing()
        private set

    private fun initialBearing(): Double {
        for (i in segLen.indices) if (segLen[i] > 0.3) return segBearing[i]
        return 0.0
    }

    fun position(): LatLon {
        if (n == 0) return LatLon(0.0, 0.0)
        if (n == 1 || totalLength < 0.5) return nodes[0]
        val l = segLen[seg]
        val f = if (l <= 1e-9) 1.0 else (along / l).coerceIn(0.0, 1.0)
        return GeoMath.interpolate(nodes[seg], nodes[seg + 1], f)
    }

    /** Speed allowed when passing through node [nodeIdx] (end of the current segment). */
    private fun passSpeed(nodeIdx: Int, cruise: Double): Double {
        if (pauseAt[nodeIdx] > 0.0) return 0.0
        val out = when {
            nodeIdx < n - 1 -> segBearing[nodeIdx]
            continuous -> segBearing[0]
            else -> return cruise * endSpeedFactor
        }
        val turn = GeoMath.angleDiff(segBearing[nodeIdx - 1], out)
        val f = 1.0 - (turn / 180.0) * 0.9
        return cruise * f.coerceIn(0.1, 1.0)
    }

    fun step(dt: Double): SimPoint {
        if (finished) {
            speed = 0.0
            val p = position()
            return SimPoint(p.lat, p.lon, 0.0, bearing, finished = true)
        }
        if (pauseLeft > 0.0) {
            pauseLeft -= dt
            speed = 0.0
            if (pauseLeft <= 0.0 && pendingFinish) finished = true
            val p = position()
            return SimPoint(p.lat, p.lon, 0.0, bearing, pausedAtPoint = !finished, finished = finished)
        }

        val cruise = baseSpeed * modulator.next(dt)
        val remaining = segLen[seg] - along
        val vPass = passSpeed(seg + 1, cruise)
        val vBrake = sqrt(vPass * vPass + 2.0 * decel * max(0.0, remaining))
        val desired = min(cruise, vBrake)
        speed = if (speed < desired) min(desired, speed + accel * dt) else max(desired, speed - decel * 1.5 * dt)
        if (speed < MIN_CREEP && remaining > 0.01) speed = min(MIN_CREEP, max(cruise, MIN_CREEP))

        var move = speed * dt
        var guard = 0
        while (move > 1e-9 && !finished && guard++ < 10000) {
            val rem = segLen[seg] - along
            if (move < rem) {
                along += move
                move = 0.0
            } else {
                move -= rem
                val arrived = seg + 1
                if (arrived >= n - 1) {
                    if (continuous) {
                        seg = 0
                        along = 0.0
                    } else {
                        along = segLen[seg]
                        exitSpeed = speed
                        val finalPause = pauseAt[n - 1]
                        if (finalPause > 0.0) {
                            pauseLeft = finalPause * (0.85 + rnd.nextDouble() * 0.3)
                            pendingFinish = true
                            exitSpeed = 0.0
                        } else {
                            finished = true
                        }
                        speed = 0.0
                        break
                    }
                } else {
                    seg = arrived
                    along = 0.0
                }
                val pause = pauseAt[arrived]
                if (pause > 0.0) {
                    pauseLeft = pause * (0.85 + rnd.nextDouble() * 0.3)
                    speed = 0.0
                    move = 0.0
                }
            }
        }
        if (!finished && segLen[seg] > 0.3) bearing = segBearing[seg]
        val p = position()
        return SimPoint(p.lat, p.lon, speed, bearing, pausedAtPoint = pauseLeft > 0.0, finished = finished)
    }

    companion object {
        private const val MIN_CREEP = 0.3
    }
}

class StaticEngine(private val p: LatLon) : MovementEngine {
    override fun step(dt: Double) = SimPoint(p.lat, p.lon, 0.0, 0.0)
}

class RouteEngine(
    points: List<LatLon>,
    pauses: List<Double>,
    loop: RouteLoop,
    repeat: Boolean,
    speed: Double,
    variation: Double,
    rnd: Random
) : MovementEngine {
    private val traverser: PathTraverser

    init {
        val nodes = ArrayList<LatLon>()
        val p = ArrayList<Double>()
        nodes.addAll(points)
        p.addAll(pauses)
        when (loop) {
            RouteLoop.ONE_WAY -> Unit
            RouteLoop.ROUND_TRIP -> for (i in points.size - 2 downTo 0) {
                nodes.add(points[i]); p.add(pauses[i])
            }
            RouteLoop.LOOP -> {
                nodes.add(points[0]); p.add(pauses[0])
            }
        }
        if (p.isNotEmpty()) p[0] = 0.0
        val continuous = repeat && loop != RouteLoop.ONE_WAY
        traverser = PathTraverser(nodes, p.toDoubleArray(), speed, variation, continuous, 0.0, rnd)
    }

    override fun step(dt: Double) = traverser.step(dt)
}

/**
 * Natural wandering inside a circle: picks random targets, travels along smooth quadratic
 * curves that continue the current heading (no sharp jumps), varies speed and sometimes pauses.
 */
class RandomAreaEngine(
    private val center: LatLon,
    private val radius: Double,
    private val speed: Double,
    private val variation: Double,
    private val pauseProb: Double,
    private val pauseMin: Double,
    private val pauseMax: Double,
    private val rnd: Random
) : MovementEngine {
    private var current = center
    private var heading = rnd.nextDouble() * 360.0
    private var leg: PathTraverser = newLeg(0.0)

    private fun randomPointInArea(): LatLon {
        val r = radius * sqrt(rnd.nextDouble())
        return GeoMath.destination(center, rnd.nextDouble() * 360.0, r)
    }

    private fun newLeg(initialSpeed: Double): PathTraverser {
        val minLeg = min(max(radius * 0.25, 10.0), radius * 1.5)
        var target = randomPointInArea()
        var tries = 0
        while (GeoMath.distance(current, target) < minLeg && tries < 12) {
            target = randomPointInArea(); tries++
        }
        val len = max(GeoMath.distance(current, target), 1.0)
        var ctrl = GeoMath.destination(current, heading, len * (0.3 + rnd.nextDouble() * 0.3))
        val dc = GeoMath.distance(center, ctrl)
        if (dc > radius * 0.98 && dc > 0) ctrl = GeoMath.interpolate(center, ctrl, radius * 0.9 / dc)

        val segments = (len / 6.0).toInt().coerceIn(8, 60)
        val pts = ArrayList<LatLon>(segments + 1)
        for (i in 0..segments) {
            val t = i.toDouble() / segments
            val a = GeoMath.interpolate(current, ctrl, t)
            val b = GeoMath.interpolate(ctrl, target, t)
            pts.add(GeoMath.interpolate(a, b, t))
        }
        val pauses = DoubleArray(pts.size)
        val willPause = rnd.nextDouble() < pauseProb
        if (willPause) pauses[pts.size - 1] = pauseMin + rnd.nextDouble() * max(0.0, pauseMax - pauseMin)
        return PathTraverser(
            pts, pauses, speed, variation,
            continuous = false,
            endSpeedFactor = if (willPause) 0.0 else 0.55,
            rnd = rnd,
            initialSpeed = initialSpeed
        )
    }

    override fun step(dt: Double): SimPoint {
        val p = leg.step(dt)
        if (p.finished) {
            current = LatLon(p.lat, p.lon)
            heading = leg.bearing
            val carry = leg.exitSpeed
            leg = newLeg(carry)
            return p.copy(finished = false, speed = carry)
        }
        return p
    }
}

object EngineFactory {
    fun circlePoints(center: LatLon, radius: Double, clockwise: Boolean): List<LatLon> {
        val count = (2 * PI * radius / 10.0).toInt().coerceIn(24, 180)
        return (0 until count).map { i ->
            val step = i * 360.0 / count
            val b = if (clockwise) step else (360.0 - step) % 360.0
            GeoMath.destination(center, b, radius)
        }
    }

    fun create(c: SimConfig, rnd: Random): MovementEngine {
        val speed = (c.speedKmh / 3.6).coerceAtLeast(0.3)
        val center = LatLon(c.centerLat, c.centerLon)
        return when (c.mode) {
            MovementMode.STATIC -> StaticEngine(center)
            MovementMode.RANDOM -> RandomAreaEngine(
                center, c.radiusM.coerceAtLeast(5.0), speed, c.speedVariation,
                c.pauseProbability, c.pauseMinSec.toDouble(), c.pauseMaxSec.toDouble(), rnd
            )
            MovementMode.CIRCULAR -> {
                val pts = circlePoints(center, c.radiusM.coerceAtLeast(5.0), c.clockwise)
                RouteEngine(pts, List(pts.size) { 0.0 }, RouteLoop.LOOP, true, speed, c.speedVariation, rnd)
            }
            MovementMode.ROUTE, MovementMode.POINT_TO_POINT -> {
                val wps = c.pointsFor(c.mode)
                when {
                    wps.isEmpty() -> StaticEngine(center)
                    wps.size == 1 -> StaticEngine(wps[0].toLatLon())
                    else -> {
                        val pauses = if (c.mode == MovementMode.POINT_TO_POINT)
                            wps.map { c.p2pPauseSec.toDouble() }
                        else wps.map { it.pauseSec.toDouble() }
                        RouteEngine(
                            wps.map { it.toLatLon() }, pauses, c.routeLoop, c.repeat,
                            speed, c.speedVariation, rnd
                        )
                    }
                }
            }
        }
    }
}

/**
 * Optional, subtle GPS-like wander of the reported fix (about 1–2 m) plus a varying accuracy
 * value, so a still device does not report mathematically identical coordinates forever.
 */
class GpsNoise(private val enabled: Boolean, private val rnd: Random) {
    data class Fix(val lat: Double, val lon: Double, val accuracy: Double)

    private var east = 0.0
    private var north = 0.0
    private var accuracy = 4.0
    private var accTarget = 4.0
    private var accRetarget = 0.0

    fun apply(p: SimPoint, dt: Double): Fix {
        if (!enabled) return Fix(p.lat, p.lon, 3.0)
        val tau = 6.0
        val sigma = 1.0
        val k = sqrt(2.0 * dt / tau)
        east += -east * dt / tau + sigma * k * rnd.nextGaussian()
        north += -north * dt / tau + sigma * k * rnd.nextGaussian()
        accRetarget -= dt
        if (accRetarget <= 0) {
            accTarget = 3.0 + rnd.nextDouble() * 6.0
            accRetarget = 5.0 + rnd.nextDouble() * 15.0
        }
        accuracy += (accTarget - accuracy) * (1 - exp(-dt / 4.0))
        val q = GeoMath.offsetMeters(LatLon(p.lat, p.lon), east, north)
        return Fix(q.lat, q.lon, accuracy)
    }
}
