package com.gpsultra.app.sim

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.gpsultra.app.data.Storage
import com.gpsultra.app.model.MovementMode
import com.gpsultra.app.model.SimConfig
import com.gpsultra.app.ui.Fmt
import java.util.Random

/**
 * Foreground service that keeps feeding simulated fixes while the app is in the background.
 * Runs its loop on the main looper (work per tick is tiny) and holds a partial wake lock only
 * while a simulation is active.
 */
class SimulationService : Service() {

    companion object {
        const val ACTION_START = "com.gpsultra.app.action.START"
        const val ACTION_STOP = "com.gpsultra.app.action.STOP"
        const val ACTION_PAUSE = "com.gpsultra.app.action.PAUSE"
        const val ACTION_RESUME = "com.gpsultra.app.action.RESUME"
        private const val NOTIF_ID = 42

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, SimulationService::class.java).setAction(ACTION_START))
        }

        fun stop(ctx: Context) = send(ctx, ACTION_STOP)
        fun pause(ctx: Context) = send(ctx, ACTION_PAUSE)
        fun resume(ctx: Context) = send(ctx, ACTION_RESUME)

        private fun send(ctx: Context, action: String) {
            try {
                ctx.startService(Intent(ctx, SimulationService::class.java).setAction(action))
            } catch (_: Exception) {
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var mock: MockLocationProvider
    private val rnd = Random()

    private var engine: MovementEngine? = null
    private var noise: GpsNoise? = null
    private var cfg: SimConfig = SimConfig()
    private var address = ""
    private var running = false
    private var paused = false
    private var finished = false
    private var lastTick = 0L
    private var intervalMs = 1000L
    private var last: SimPoint? = null
    private var distance = 0.0
    private var lastNotif = 0L
    private var wakeLock: PowerManager.WakeLock? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            tick()
            if (running) handler.postDelayed(this, intervalMs)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        mock = MockLocationProvider(this)
        mock.onFusedStatus = { ok -> SimulationState.onFused(ok) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSimulation()
                return START_NOT_STICKY
            }
            ACTION_PAUSE, ACTION_RESUME -> {
                if (!running) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                paused = intent.action == ACTION_PAUSE
                lastTick = SystemClock.elapsedRealtime()
                tick()
                updateNotification(force = true)
            }
            else -> startSimulation()
        }
        return START_STICKY
    }

    private fun startSimulation() {
        val storage = Storage(this)
        cfg = storage.loadConfig()
        address = storage.selectedAddress
        if (!startInForeground()) {
            SimulationState.onError(
                SimulationState.SimError(
                    SimulationState.ErrorType.START_FAILED,
                    "Android no permitió iniciar el servicio en segundo plano. Abre la app y vuelve a intentarlo."
                )
            )
            stopSelf()
            return
        }
        try {
            mock.enable()
        } catch (e: SecurityException) {
            fail(
                SimulationState.ErrorType.MOCK_NOT_ALLOWED,
                "GPS Ultra no está seleccionada como aplicación de ubicación simulada."
            )
            return
        } catch (e: Exception) {
            fail(SimulationState.ErrorType.START_FAILED, "No se pudo activar la simulación: ${e.message}")
            return
        }

        engine = EngineFactory.create(cfg, rnd)
        noise = GpsNoise(cfg.gpsNoise, rnd)
        intervalMs = cfg.updateIntervalMs.toLong().coerceIn(250L, 10_000L)
        paused = false
        finished = false
        distance = 0.0
        last = null
        running = true
        SimulationState.onStarted(cfg.mode)
        acquireWakeLock()
        lastTick = SystemClock.elapsedRealtime()
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
        updateNotification(force = true)
    }

    private fun tick() {
        val e = engine ?: return
        val now = SystemClock.elapsedRealtime()
        val dt = ((now - lastTick) / 1000.0).coerceIn(0.0, 5.0)
        lastTick = now
        val prev = last
        val p = if (paused && prev != null) prev.copy(speed = 0.0) else e.step(dt)
        if (prev != null && !paused) distance += GeoMath.distance(prev.lat, prev.lon, p.lat, p.lon)
        last = p

        val fix = noise?.apply(p, dt) ?: GpsNoise.Fix(p.lat, p.lon, 3.0)
        try {
            mock.push(fix.lat, fix.lon, p.speed.toFloat(), p.bearing.toFloat(), fix.accuracy.toFloat())
        } catch (se: SecurityException) {
            fail(
                SimulationState.ErrorType.MOCK_NOT_ALLOWED,
                "Android retiró el permiso de ubicación simulada (¿se cambió la app de ubicación simulada?)."
            )
            return
        }

        if (p.finished && !finished) {
            finished = true
            updateNotification(force = true)
        }
        val status = when {
            paused -> SimulationState.Status.PAUSED
            finished -> SimulationState.Status.FINISHED
            else -> SimulationState.Status.RUNNING
        }
        SimulationState.onPosition(status, cfg.mode, p, distance)
        updateNotification(force = false)
    }

    private fun notificationText(): Pair<String, String> {
        val title = "GPS Ultra · ${cfg.mode.label}"
        val p = last
        val where = address.ifBlank {
            if (p != null) Fmt.coords(p.lat, p.lon) else Fmt.coords(cfg.centerLat, cfg.centerLon)
        }
        val text = when {
            paused -> "En pausa"
            finished -> "Recorrido completado · manteniendo la última posición"
            cfg.mode == MovementMode.STATIC -> where
            p != null -> "${Fmt.speed(p.speed)} · recorrido ${Fmt.distance(distance)}"
            else -> "Iniciando…"
        }
        return title to text
    }

    private fun startInForeground(): Boolean = try {
        val (title, text) = notificationText()
        val n = Notifications.build(this, title, text, paused, cfg.mode != MovementMode.STATIC)
        ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        true
    } catch (e: Exception) {
        false
    }

    private fun updateNotification(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotif < 5000) return
        lastNotif = now
        val (title, text) = notificationText()
        val n = Notifications.build(this, title, text, paused, cfg.mode != MovementMode.STATIC && !finished)
        try {
            getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, n)
        } catch (_: Exception) {
        }
    }

    private fun fail(type: SimulationState.ErrorType, msg: String) {
        running = false
        handler.removeCallbacks(tickRunnable)
        mock.disable()
        releaseWakeLock()
        engine = null
        SimulationState.onError(SimulationState.SimError(type, msg))
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopSimulation() {
        val wasRunning = running
        running = false
        handler.removeCallbacks(tickRunnable)
        mock.disable()
        releaseWakeLock()
        engine = null
        if (wasRunning || SimulationState.snapshot.status != SimulationState.Status.IDLE) SimulationState.onStopped()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GPSUltra:simulation").apply {
            setReferenceCounted(false)
            acquire(12 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        if (running) {
            running = false
            mock.disable()
            SimulationState.onStopped()
        }
        releaseWakeLock()
        super.onDestroy()
    }
}
