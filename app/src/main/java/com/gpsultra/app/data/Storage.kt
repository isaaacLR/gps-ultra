package com.gpsultra.app.data

import android.content.Context
import com.gpsultra.app.model.Favorite
import com.gpsultra.app.model.MapStyle
import com.gpsultra.app.model.SimConfig
import org.json.JSONArray
import org.json.JSONObject

class Storage(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("gps_ultra", Context.MODE_PRIVATE)

    fun loadConfig(): SimConfig {
        val raw = sp.getString(KEY_CONFIG, null) ?: return SimConfig()
        return runCatching { SimConfig.fromJson(JSONObject(raw)) }.getOrDefault(SimConfig())
    }

    fun saveConfig(c: SimConfig) {
        sp.edit().putString(KEY_CONFIG, c.toJson().toString()).apply()
    }

    fun loadFavorites(): MutableList<Favorite> {
        val raw = sp.getString(KEY_FAVORITES, null) ?: return mutableListOf()
        return runCatching {
            val a = JSONArray(raw)
            MutableList(a.length()) { Favorite.fromJson(a.getJSONObject(it)) }
        }.getOrDefault(mutableListOf())
    }

    fun saveFavorites(list: List<Favorite>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        sp.edit().putString(KEY_FAVORITES, a.toString()).apply()
    }

    var mapStyle: MapStyle
        get() = runCatching { MapStyle.valueOf(sp.getString(KEY_STYLE, MapStyle.NORMAL.name)!!) }
            .getOrDefault(MapStyle.NORMAL)
        set(value) = sp.edit().putString(KEY_STYLE, value.name).apply()

    var selectedAddress: String
        get() = sp.getString(KEY_ADDRESS, "") ?: ""
        set(value) = sp.edit().putString(KEY_ADDRESS, value).apply()

    var onboarded: Boolean
        get() = sp.getBoolean(KEY_ONBOARDED, false)
        set(value) = sp.edit().putBoolean(KEY_ONBOARDED, value).apply()

    fun saveCamera(lat: Double, lon: Double, zoom: Double) {
        sp.edit().putString(KEY_CAMERA, "$lat;$lon;$zoom").apply()
    }

    /** Returns lat, lon, zoom or null when never saved. */
    fun loadCamera(): Triple<Double, Double, Double>? {
        val parts = sp.getString(KEY_CAMERA, null)?.split(";") ?: return null
        if (parts.size != 3) return null
        val lat = parts[0].toDoubleOrNull() ?: return null
        val lon = parts[1].toDoubleOrNull() ?: return null
        val zoom = parts[2].toDoubleOrNull() ?: return null
        return Triple(lat, lon, zoom)
    }

    companion object {
        private const val KEY_CONFIG = "config"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_STYLE = "map_style"
        private const val KEY_ADDRESS = "selected_address"
        private const val KEY_ONBOARDED = "onboarded"
        private const val KEY_CAMERA = "camera"
    }
}
