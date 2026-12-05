package com.gpsultra.app.sim

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.Context
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices

/**
 * Publishes simulated fixes through Android's official test-provider API
 * (requires the app to be chosen as "mock location app" in Developer options),
 * and through Google Play services' fused provider mock mode when available.
 */
class MockLocationProvider(private val ctx: Context) {
    private val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val fused: FusedLocationProviderClient? =
        runCatching { LocationServices.getFusedLocationProviderClient(ctx) }.getOrNull()
    private val providers = mutableListOf<String>()
    private var fusedActive = false

    var onFusedStatus: ((Boolean) -> Unit)? = null

    /** Registers the test providers. Throws SecurityException when the app is not the mock app. */
    @SuppressLint("MissingPermission")
    fun enable() {
        disable()
        val candidates = mutableListOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= 31) candidates.add(LocationManager.FUSED_PROVIDER)
        var security: SecurityException? = null
        for (p in candidates) {
            try {
                try { lm.removeTestProvider(p) } catch (_: Exception) { }
                addProvider(p)
                lm.setTestProviderEnabled(p, true)
                providers.add(p)
            } catch (e: SecurityException) {
                security = e
            } catch (_: Exception) {
                // Some OEMs refuse specific providers (e.g. "fused"); keep the others.
            }
        }
        if (providers.isEmpty()) throw security ?: SecurityException("No se pudo registrar ningún proveedor simulado")

        val client = fused
        if (client != null) {
            try {
                client.setMockMode(true)
                    .addOnSuccessListener { fusedActive = true; onFusedStatus?.invoke(true) }
                    .addOnFailureListener { fusedActive = false; onFusedStatus?.invoke(false) }
            } catch (_: Exception) {
                fusedActive = false
                onFusedStatus?.invoke(false)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun addProvider(name: String) {
        lm.addTestProvider(
            name,
            name == LocationManager.NETWORK_PROVIDER,
            name == LocationManager.GPS_PROVIDER,
            false,
            false,
            true,
            true,
            true,
            Criteria.POWER_LOW,
            Criteria.ACCURACY_FINE
        )
    }

    @SuppressLint("MissingPermission")
    fun push(lat: Double, lon: Double, speed: Float, bearing: Float, accuracy: Float) {
        var security: SecurityException? = null
        for (p in providers) {
            try {
                lm.setTestProviderLocation(p, build(p, lat, lon, speed, bearing, accuracy))
            } catch (e: SecurityException) {
                security = e
            } catch (_: Exception) {
            }
        }
        if (security != null && providers.isNotEmpty()) throw security
        val client = fused
        if (fusedActive && client != null) {
            try {
                client.setMockLocation(build("fused", lat, lon, speed, bearing, accuracy))
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun disable() {
        for (p in providers) {
            try { lm.setTestProviderEnabled(p, false) } catch (_: Exception) { }
            try { lm.removeTestProvider(p) } catch (_: Exception) { }
        }
        providers.clear()
        val client = fused
        if (fusedActive && client != null) {
            try { client.setMockMode(false) } catch (_: Exception) { }
        }
        fusedActive = false
    }

    private fun build(provider: String, lat: Double, lon: Double, sp: Float, br: Float, acc: Float): Location {
        val l = Location(provider)
        l.latitude = lat
        l.longitude = lon
        l.accuracy = acc
        l.speed = sp
        l.bearing = br
        l.time = System.currentTimeMillis()
        l.elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        l.bearingAccuracyDegrees = 8f
        l.speedAccuracyMetersPerSecond = 0.4f
        return l
    }

    companion object {
        /** True when this app is selected as the mock location app in Developer options. */
        fun isMockAppAllowed(ctx: Context): Boolean {
            return try {
                val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
                val mode = if (Build.VERSION.SDK_INT >= 29) {
                    ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), ctx.packageName)
                } else {
                    @Suppress("DEPRECATION")
                    ops.checkOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), ctx.packageName)
                }
                mode == AppOpsManager.MODE_ALLOWED
            } catch (_: Exception) {
                false
            }
        }
    }
}
