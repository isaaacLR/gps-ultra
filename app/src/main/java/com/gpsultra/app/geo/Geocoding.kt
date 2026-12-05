package com.gpsultra.app.geo

import android.content.Context
import android.location.Geocoder
import com.gpsultra.app.model.LatLon
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** Place search and reverse geocoding: OpenStreetMap Nominatim, with Android's Geocoder as backup. */
object Geocoding {
    private const val UA = "GPSUltra/1.0 (Android location simulator)"
    private val LOCALE: Locale = Locale.forLanguageTag("es")
    private val COORDS = Regex("""^\s*(-?\d{1,3}(?:\.\d+)?)\s*[,;\s]\s*(-?\d{1,3}(?:\.\d+)?)\s*$""")

    data class Place(val name: String, val detail: String, val lat: Double, val lon: Double) {
        val full: String get() = if (detail.isBlank()) name else "$name, $detail"
    }

    fun parseCoordinates(text: String): LatLon? {
        val m = COORDS.find(text) ?: return null
        val lat = m.groupValues[1].toDoubleOrNull() ?: return null
        val lon = m.groupValues[2].toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return LatLon(lat, lon)
    }

    /** Blocking; call from a background thread. Throws IOException when nothing could be reached. */
    fun search(ctx: Context, query: String): List<Place> {
        var firstError: Exception? = null
        val out = ArrayList<Place>()
        try {
            out.addAll(nominatimSearch(query))
        } catch (e: Exception) {
            firstError = e
        }
        if (out.isEmpty()) {
            try {
                out.addAll(geocoderSearch(ctx, query))
            } catch (e: Exception) {
                if (firstError == null) firstError = e
            }
        }
        if (out.isEmpty() && firstError != null) throw IOException(firstError.message ?: "Sin conexión")
        return out
    }

    fun reverse(ctx: Context, lat: Double, lon: Double): String? {
        geocoderReverse(ctx, lat, lon)?.let { return it }
        return try {
            val url = URL(
                String.format(
                    Locale.US,
                    "https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=18&accept-language=es&lat=%.7f&lon=%.7f",
                    lat, lon
                )
            )
            JSONObject(httpGet(url)).optString("display_name").ifBlank { null }
        } catch (_: Exception) {
            null
        }
    }

    private fun nominatimSearch(query: String): List<Place> {
        val url = URL(
            "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=8&accept-language=es&q=" +
                    URLEncoder.encode(query, "UTF-8")
        )
        val arr = JSONArray(httpGet(url))
        val out = ArrayList<Place>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val display = o.optString("display_name")
            val name = o.optString("name").ifBlank { display.substringBefore(",") }
            val detail = if (display.startsWith(name)) display.removePrefix(name).trimStart(',', ' ') else display
            val lat = o.optString("lat").toDoubleOrNull() ?: continue
            val lon = o.optString("lon").toDoubleOrNull() ?: continue
            out.add(Place(name, detail, lat, lon))
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun geocoderSearch(ctx: Context, query: String): List<Place> {
        if (!Geocoder.isPresent()) return emptyList()
        val list = Geocoder(ctx, LOCALE).getFromLocationName(query, 6) ?: return emptyList()
        return list.map { a ->
            val line = (0..a.maxAddressLineIndex).joinToString(", ") { a.getAddressLine(it) ?: "" }
            val name = a.featureName ?: line.substringBefore(",")
            Place(name, line, a.latitude, a.longitude)
        }
    }

    @Suppress("DEPRECATION")
    private fun geocoderReverse(ctx: Context, lat: Double, lon: Double): String? = try {
        if (!Geocoder.isPresent()) null
        else Geocoder(ctx, LOCALE).getFromLocation(lat, lon, 1)?.firstOrNull()?.let { a ->
            (0..a.maxAddressLineIndex).mapNotNull { a.getAddressLine(it) }.joinToString(", ").ifBlank { null }
        }
    } catch (_: Exception) {
        null
    }

    private fun httpGet(url: URL): String {
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept-Language", "es")
        try {
            val code = c.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
