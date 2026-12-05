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
import org.osmdroid.tileprovider.tilesource.XYTileSource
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

    private val carto = XYTileSource(
        "CartoVoyager", 0, 20, 256, ".png",
        arrayOf(
            "https://a.basemaps.cartocdn.com/rastertiles/voyager/",
            "https://b.basemaps.cartocdn.com/rastertiles/voyager/",
            "https://c.basemaps.cartocdn.com/rastertiles/voyager/"
        ),
        "© OpenStreetMap contributors © CARTO"
    )
    private val satellite = ZyxTileSource("EsriWorldImagery", 0, 19, ESRI + "World_Imagery/MapServer/tile/", "© Esri")
    private val topo = XYTileSource(
        "OpenTopoMapGU", 0, 17, 256, ".png",
        arrayOf(
            "https://a.tile.opentopomap.org/",
            "https://b.tile.opentopomap.org/",
            "https://c.tile.opentopomap.org/"
        ),
        "© OpenTopoMap (CC-BY-SA)"
    )
    private val roads = ZyxTileSource("EsriTransport", 0, 19, ESRI + "Reference/World_Transportation/MapServer/tile/", "© Esri")
    private val places = ZyxTileSource("EsriPlaces", 0, 19, ESRI + "Reference/World_Boundaries_and_Places/MapServer/tile/", "© Esri")

    fun base(style: MapStyle): ITileSource = when (style) {
        MapStyle.NORMAL -> carto
        MapStyle.SATELLITE, MapStyle.HYBRID -> satellite
        MapStyle.TERRAIN -> topo
        MapStyle.OSM -> TileSourceFactory.MAPNIK
    }

    fun labelSources(style: MapStyle): List<ITileSource> =
        if (style == MapStyle.HYBRID) listOf(roads, places) else emptyList()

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
class PathOverlay(color: Int, private val widthPx: Float, dashed: Boolean) : Overlay() {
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
        this.color = Color.argb(200, 255, 255, 255)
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

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(40, 37, 99, 235) }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Color.argb(220, 37, 99, 235)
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

/** The simulated position: a blue dot with heading arrow while moving. */
class SimPositionOverlay(private val density: Float) : Overlay() {
    var position: LatLon? = null
    var bearing = 0f
    var moving = false

    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(55, 37, 99, 235) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(37, 99, 235) }
    private val pt = Point()
    private val gp = GeoPoint(0.0, 0.0)
    private val arrow = Path()

    override fun draw(c: Canvas, pj: Projection) {
        val p = position ?: return
        gp.setCoords(p.lat, p.lon)
        pj.toPixels(gp, pt)
        val x = pt.x.toFloat()
        val y = pt.y.toFloat()
        val d = density
        c.drawCircle(x, y, 24f * d, halo)
        if (moving) {
            c.save()
            c.rotate(bearing, x, y)
            arrow.reset()
            arrow.moveTo(x, y - 22f * d)
            arrow.lineTo(x - 8f * d, y - 10f * d)
            arrow.lineTo(x + 8f * d, y - 10f * d)
            arrow.close()
            c.drawPath(arrow, ring)
            c.scale(0.72f, 0.72f, x, y - 14f * d)
            c.drawPath(arrow, dot)
            c.restore()
        }
        c.drawCircle(x, y, 10.5f * d, ring)
        c.drawCircle(x, y, 7.5f * d, dot)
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
