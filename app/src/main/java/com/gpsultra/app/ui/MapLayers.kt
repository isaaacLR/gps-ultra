package com.gpsultra.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.PointF
import android.view.MotionEvent
import com.gpsultra.app.model.LatLon
import com.gpsultra.app.model.MapStyle
import com.gpsultra.app.sim.GeoMath
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.views.MapView
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.TilesOverlay
import kotlin.math.hypot

/** Tile servers that need the zoom/row/column ({z}/{y}/{x}) URL layout used by ArcGIS. */
class ZyxTileSource(name: String, minZoom: Int, maxZoom: Int, base: String, copyright: String) :
    OnlineTileSourceBase(name, minZoom, maxZoom, 256, "", arrayOf(base), copyright) {
    override fun getTileURLString(pMapTileIndex: Long): String =
        baseUrl + MapTileIndex.getZoom(pMapTileIndex) + "/" +
                MapTileIndex.getY(pMapTileIndex) + "/" + MapTileIndex.getX(pMapTileIndex)
}

object MapStyles {
    private const val ESRI = "https://server.arcgisonline.com/ArcGIS/rest/services/"

    private val dark = ZyxTileSource("EsriDarkGray", 0, 16, ESRI + "Canvas/World_Dark_Gray_Base/MapServer/tile/", "© Esri")
    private val darkLabels = ZyxTileSource("EsriDarkGrayRef", 0, 16, ESRI + "Canvas/World_Dark_Gray_Reference/MapServer/tile/", "© Esri")
    private val streets = ZyxTileSource("EsriWorldStreet", 0, 19, ESRI + "World_Street_Map/MapServer/tile/", "© Esri")
    private val satellite = ZyxTileSource("EsriWorldImagery", 0, 19, ESRI + "World_Imagery/MapServer/tile/", "© Esri")
    private val topo = ZyxTileSource("EsriWorldTopo", 0, 19, ESRI + "World_Topo_Map/MapServer/tile/", "© Esri")
    private val roads = ZyxTileSource("EsriTransport", 0, 19, ESRI + "Reference/World_Transportation/MapServer/tile/", "© Esri")
    private val places = ZyxTileSource("EsriPlaces", 0, 19, ESRI + "Reference/World_Boundaries_and_Places/MapServer/tile/", "© Esri")

    fun base(style: MapStyle): ITileSource = when (style) {
        MapStyle.DARK -> dark
        MapStyle.NORMAL -> streets
        MapStyle.SATELLITE, MapStyle.HYBRID -> satellite
        MapStyle.TERRAIN -> topo
        MapStyle.OSM -> TileSourceFactory.MAPNIK
    }

    fun labelSources(style: MapStyle): List<ITileSource> = when (style) {
        MapStyle.HYBRID -> listOf(roads, places)
        MapStyle.DARK -> listOf(darkLabels)
        else -> emptyList()
    }

    fun labelsOverlay(ctx: Context, src: ITileSource, map: MapView): TilesOverlay {
        val provider = MapTileProviderBasic(ctx.applicationContext, src)
        provider.tileRequestCompleteHandlers.add(map.tileRequestCompleteHandler)
        val ov = TilesOverlay(provider, ctx.applicationContext)
        ov.setLoadingBackgroundColor(Color.TRANSPARENT)
        ov.setLoadingLineColor(Color.TRANSPARENT)
        return ov
    }
}

/** Draws a geographic polyline without intercepting taps. */
class PathOverlay(color: Int, private val widthPx: Float, dashed: Boolean, casingColor: Int = Color.argb(200, 0, 0, 0)) : Overlay() {
    var points: List<LatLon> = emptyList()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = widthPx
        this.color = color
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        if (dashed) pathEffect = DashPathEffect(floatArrayOf(widthPx * 2.2f, widthPx * 1.6f), 0f)
    }
    private val casing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = widthPx + widthPx * 0.9f
        this.color = casingColor
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val pt = Point()
    private val gp = GeoPoint(0.0, 0.0)

    override fun draw(c: Canvas, pj: Projection) {
        if (points.size < 2) return
        path.reset()
        points.forEachIndexed { i, ll ->
            gp.setCoords(ll.lat, ll.lon)
            pj.toPixels(gp, pt)
            if (i == 0) path.moveTo(pt.x.toFloat(), pt.y.toFloat()) else path.lineTo(pt.x.toFloat(), pt.y.toFloat())
        }
        c.drawPath(path, casing)
        c.drawPath(path, paint)
    }
}

/** Draws the movement area for random mode. */
class CircleOverlay(density: Float) : Overlay() {
    var center: LatLon? = null
    var radiusM = 0.0

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(34, 255, 255, 255) }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.argb(230, 255, 255, 255)
        pathEffect = DashPathEffect(floatArrayOf(8f * density, 6f * density), 0f)
    }
    private val a = Point()
    private val b = Point()

    override fun draw(c: Canvas, pj: Projection) {
        val ctr = center ?: return
        if (radiusM <= 0) return
        pj.toPixels(GeoPoint(ctr.lat, ctr.lon), a)
        val edge = GeoMath.destination(ctr, 90.0, radiusM)
        pj.toPixels(GeoPoint(edge.lat, edge.lon), b)
        val r = hypot((b.x - a.x).toFloat(), (b.y - a.y).toFloat())
        c.drawCircle(a.x.toFloat(), a.y.toFloat(), r, fill)
        c.drawCircle(a.x.toFloat(), a.y.toFloat(), r, stroke)
    }
}

/**
 * A position dot. Used twice: the simulated position (white, with heading arrow) and the
 * device's real position (Google-style blue dot with accuracy circle).
 */
class SimPositionOverlay(private val density: Float, dotColor: Int, ringColor: Int, haloColor: Int) : Overlay() {
    var position: LatLon? = null
    var bearing = 0f
    var moving = false
    var accuracyM = 0f

    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = haloColor }
    private val accFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(40, Color.red(dotColor), Color.green(dotColor), Color.blue(dotColor)) }
    private val accStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.argb(110, Color.red(dotColor), Color.green(dotColor), Color.blue(dotColor))
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ringColor }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dotColor }
    private val pt = Point()
    private val edge = Point()
    private val gp = GeoPoint(0.0, 0.0)
    private val arrow = Path()

    override fun draw(c: Canvas, pj: Projection) {
        val p = position ?: return
        gp.setCoords(p.lat, p.lon)
        pj.toPixels(gp, pt)
        val x = pt.x.toFloat()
        val y = pt.y.toFloat()
        val d = density
        if (accuracyM > 0f) {
            val e = GeoMath.destination(p, 90.0, accuracyM.toDouble())
            pj.toPixels(GeoPoint(e.lat, e.lon), edge)
            val r = hypot((edge.x - pt.x).toFloat(), (edge.y - pt.y).toFloat())
            if (r > 12f * d) {
                c.drawCircle(x, y, r, accFill)
                c.drawCircle(x, y, r, accStroke)
            }
        } else {
            c.drawCircle(x, y, 22f * d, halo)
        }
        if (moving) {
            c.save()
            c.rotate(bearing, x, y)
            arrow.reset()
            arrow.moveTo(x, y - 21f * d)
            arrow.lineTo(x - 7.5f * d, y - 10f * d)
            arrow.lineTo(x + 7.5f * d, y - 10f * d)
            arrow.close()
            c.drawPath(arrow, dot)
            c.restore()
        }
        c.drawCircle(x, y, 9.5f * d, ring)
        c.drawCircle(x, y, 7f * d, dot)
    }
}

/** Captures finger strokes for freehand route drawing and previews them. */
class DrawOverlay(density: Float, private val onTouch: (MotionEvent) -> Boolean) : Overlay() {
    var stroke: List<PointF> = emptyList()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f * density
        color = Color.rgb(234, 88, 12)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    override fun draw(c: Canvas, pj: Projection) {
        if (stroke.size < 2) return
        path.reset()
        stroke.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
        c.drawPath(path, paint)
    }

    override fun onTouchEvent(event: MotionEvent, mapView: MapView): Boolean = onTouch(event)
}
