package com.gpsultra.app.sim

import android.os.Handler
import android.os.Looper
import com.gpsultra.app.model.LatLon
import com.gpsultra.app.model.MovementMode

/** Process-wide observable state of the running simulation (service → UI). */
object SimulationState {
    enum class Status { IDLE, RUNNING, PAUSED, FINISHED }
    enum class ErrorType { MOCK_NOT_ALLOWED, START_FAILED }

    data class SimError(val type: ErrorType, val message: String)

    data class Snapshot(
        val status: Status = Status.IDLE,
        val mode: MovementMode = MovementMode.STATIC,
        val hasPosition: Boolean = false,
        val lat: Double = 0.0,
        val lon: Double = 0.0,
        val speedMps: Double = 0.0,
        val bearing: Double = 0.0,
        val distanceM: Double = 0.0,
        val pausedAtPoint: Boolean = false,
        val fusedOk: Boolean? = null,
        val error: SimError? = null
    )

    @Volatile
    var snapshot = Snapshot()
        private set

    private val trailPoints = ArrayList<LatLon>()

    /** Live, read-only view of the travelled path. Main thread only. */
    val trail: List<LatLon> get() = trailPoints
    private val listeners = LinkedHashSet<(Snapshot) -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun addListener(l: (Snapshot) -> Unit) {
        listeners.add(l)
        l(snapshot)
    }

    fun removeListener(l: (Snapshot) -> Unit) {
        listeners.remove(l)
    }

    private fun emit(s: Snapshot) {
        snapshot = s
        if (Looper.myLooper() == Looper.getMainLooper()) dispatch() else main.post { dispatch() }
    }

    private fun dispatch() {
        val s = snapshot
        listeners.toList().forEach { it(s) }
    }

    fun onStarted(mode: MovementMode) {
        trailPoints.clear()
        emit(Snapshot(status = Status.RUNNING, mode = mode))
    }

    fun onPosition(status: Status, mode: MovementMode, p: SimPoint, distance: Double) {
        val last = trailPoints.lastOrNull()
        if (last == null || GeoMath.distance(last.lat, last.lon, p.lat, p.lon) >= 2.0) {
            trailPoints.add(LatLon(p.lat, p.lon))
            if (trailPoints.size > 4000) trailPoints.subList(0, 1000).clear()
        }
        emit(
            snapshot.copy(
                status = status, mode = mode, hasPosition = true, lat = p.lat, lon = p.lon,
                speedMps = p.speed, bearing = p.bearing, distanceM = distance,
                pausedAtPoint = p.pausedAtPoint
            )
        )
    }

    fun onFused(ok: Boolean) {
        if (snapshot.status != Status.IDLE) emit(snapshot.copy(fusedOk = ok))
    }

    fun onStopped() {
        trailPoints.clear()
        emit(Snapshot())
    }

    fun onError(e: SimError) {
        trailPoints.clear()
        emit(Snapshot(error = e))
    }

    fun clearError() {
        if (snapshot.error != null) snapshot = snapshot.copy(error = null)
    }
}
