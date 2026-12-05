package com.gpsultra.app.model

import org.json.JSONArray
import org.json.JSONObject

enum class MovementMode(val label: String) {
    STATIC("Estático"),
    RANDOM("Aleatorio"),
    ROUTE("Ruta personalizada"),
    CIRCULAR("Circular"),
    POINT_TO_POINT("Punto a punto");

    val usesCenter: Boolean get() = this == STATIC || this == RANDOM || this == CIRCULAR
    val usesWaypoints: Boolean get() = this == ROUTE || this == POINT_TO_POINT
}

enum class RouteLoop { ONE_WAY, ROUND_TRIP, LOOP }

enum class MapStyle(val label: String) {
    NORMAL("Normal"),
    SATELLITE("Satélite"),
    TERRAIN("Terreno"),
    HYBRID("Híbrido"),
    OSM("OpenStreetMap")
}

data class LatLon(val lat: Double, val lon: Double)

data class Waypoint(var lat: Double, var lon: Double, var pauseSec: Int = 0) {
    fun toLatLon() = LatLon(lat, lon)

    fun toJson(): JSONObject = JSONObject().put("lat", lat).put("lon", lon).put("pause", pauseSec)

    companion object {
        fun fromJson(o: JSONObject) = Waypoint(o.getDouble("lat"), o.getDouble("lon"), o.optInt("pause", 0))
    }
}

data class Favorite(
    val id: Long,
    var name: String,
    var lat: Double,
    var lon: Double,
    var address: String,
    val createdAt: Long
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("lat", lat).put("lon", lon)
        .put("address", address).put("createdAt", createdAt)

    companion object {
        fun fromJson(o: JSONObject) = Favorite(
            id = o.optLong("id", System.nanoTime()),
            name = o.optString("name", "Ubicación"),
            lat = o.getDouble("lat"),
            lon = o.getDouble("lon"),
            address = o.optString("address", ""),
            createdAt = o.optLong("createdAt", 0L)
        )
    }
}

/** Full user configuration of the simulation. Persisted as JSON. */
class SimConfig {
    var mode = MovementMode.STATIC
    var hasCenter = false
    var centerLat = 0.0
    var centerLon = 0.0
    var radiusM = 300.0
    var speedKmh = 5.0
    var speedVariation = 0.2
    var pauseProbability = 0.35
    var pauseMinSec = 5
    var pauseMaxSec = 40
    var updateIntervalMs = 1000
    var gpsNoise = true
    var routeLoop = RouteLoop.ONE_WAY
    var repeat = false
    var p2pPauseSec = 15
    var clockwise = true
    val routePoints = mutableListOf<Waypoint>()
    val p2pPoints = mutableListOf<Waypoint>()

    fun pointsFor(m: MovementMode): MutableList<Waypoint> =
        if (m == MovementMode.POINT_TO_POINT) p2pPoints else routePoints

    fun toJson(): JSONObject = JSONObject().apply {
        put("mode", mode.name)
        put("hasCenter", hasCenter)
        put("centerLat", centerLat)
        put("centerLon", centerLon)
        put("radiusM", radiusM)
        put("speedKmh", speedKmh)
        put("speedVariation", speedVariation)
        put("pauseProbability", pauseProbability)
        put("pauseMinSec", pauseMinSec)
        put("pauseMaxSec", pauseMaxSec)
        put("updateIntervalMs", updateIntervalMs)
        put("gpsNoise", gpsNoise)
        put("routeLoop", routeLoop.name)
        put("repeat", repeat)
        put("p2pPauseSec", p2pPauseSec)
        put("clockwise", clockwise)
        put("routePoints", JSONArray().also { a -> routePoints.forEach { a.put(it.toJson()) } })
        put("p2pPoints", JSONArray().also { a -> p2pPoints.forEach { a.put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject): SimConfig = SimConfig().apply {
            mode = runCatching { MovementMode.valueOf(o.optString("mode")) }.getOrDefault(MovementMode.STATIC)
            hasCenter = o.optBoolean("hasCenter", false)
            centerLat = o.optDouble("centerLat", 0.0)
            centerLon = o.optDouble("centerLon", 0.0)
            radiusM = o.optDouble("radiusM", 300.0)
            speedKmh = o.optDouble("speedKmh", 5.0)
            speedVariation = o.optDouble("speedVariation", 0.2)
            pauseProbability = o.optDouble("pauseProbability", 0.35)
            pauseMinSec = o.optInt("pauseMinSec", 5)
            pauseMaxSec = o.optInt("pauseMaxSec", 40)
            updateIntervalMs = o.optInt("updateIntervalMs", 1000)
            gpsNoise = o.optBoolean("gpsNoise", true)
            routeLoop = runCatching { RouteLoop.valueOf(o.optString("routeLoop")) }.getOrDefault(RouteLoop.ONE_WAY)
            repeat = o.optBoolean("repeat", false)
            p2pPauseSec = o.optInt("p2pPauseSec", 15)
            clockwise = o.optBoolean("clockwise", true)
            o.optJSONArray("routePoints")?.let { a ->
                for (i in 0 until a.length()) routePoints.add(Waypoint.fromJson(a.getJSONObject(i)))
            }
            o.optJSONArray("p2pPoints")?.let { a ->
                for (i in 0 until a.length()) p2pPoints.add(Waypoint.fromJson(a.getJSONObject(i)))
            }
        }
    }
}
