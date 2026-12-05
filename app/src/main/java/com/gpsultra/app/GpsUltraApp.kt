package com.gpsultra.app

import android.app.Application
import android.content.Context
import com.gpsultra.app.sim.Notifications
import org.osmdroid.config.Configuration
import java.io.File

class GpsUltraApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val conf = Configuration.getInstance()
        conf.load(this, getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
        conf.userAgentValue = "GPSUltra/${BuildConfig.VERSION_NAME} (Android; $packageName)"
        val base = File(filesDir, "osmdroid").apply { mkdirs() }
        val cache = File(cacheDir, "osmdroid-tiles").apply { mkdirs() }
        conf.osmdroidBasePath = base
        conf.osmdroidTileCache = cache
        conf.tileFileSystemCacheMaxBytes = 250L * 1024 * 1024
        conf.tileFileSystemCacheTrimBytes = 200L * 1024 * 1024
        Notifications.createChannel(this)
    }
}
