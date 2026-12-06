package com.gpsultra.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.location.Location
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.gms.location.LocationServices
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.android.material.tabs.TabLayout
import org.osmdroid.util.BoundingBox
import com.gpsultra.app.R
import com.gpsultra.app.data.Storage
import com.gpsultra.app.databinding.ActivityMainBinding
import com.gpsultra.app.databinding.DialogCoordsBinding
import com.gpsultra.app.databinding.DialogFavoriteBinding
import com.gpsultra.app.databinding.DialogFavoritesBinding
import com.gpsultra.app.databinding.DialogMapTypeBinding
import com.gpsultra.app.databinding.DialogSettingsBinding
import com.gpsultra.app.databinding.DialogWaypointBinding
import com.gpsultra.app.geo.Geocoding
import com.gpsultra.app.model.Favorite
import com.gpsultra.app.model.LatLon
import com.gpsultra.app.model.MapStyle
import com.gpsultra.app.model.MovementMode
import com.gpsultra.app.model.RouteLoop
import com.gpsultra.app.model.SimConfig
import com.gpsultra.app.model.Waypoint
import com.gpsultra.app.sim.EngineFactory
import com.gpsultra.app.sim.GeoMath
import com.gpsultra.app.sim.MockLocationProvider
import com.gpsultra.app.sim.SimulationService
import com.gpsultra.app.sim.SimulationState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.TilesOverlay
import java.util.Collections
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var storage: Storage
    private lateinit var cfg: SimConfig
    private lateinit var map: MapView

    private var mapStyle = MapStyle.DARK
    private val labelOverlays = mutableListOf<TilesOverlay>()
    private lateinit var eventsOverlay: MapEventsOverlay
    private lateinit var areaOverlay: CircleOverlay
    private lateinit var planOverlay: PathOverlay
    private lateinit var trailOverlay: PathOverlay
    private lateinit var simOverlay: SimPositionOverlay
    private lateinit var deviceOverlay: SimPositionOverlay
    private lateinit var drawOverlay: DrawOverlay
    private var selectedMarker: Marker? = null
    private val waypointMarkers = mutableListOf<Marker>()
    private val iconCache = HashMap<String, Drawable>()

    private var selectedAddress = ""
    private var resolvingAddress = false
    private var reverseJob: Job? = null
    private var searchJob: Job? = null

    private var drawing = false
    private val strokePx = mutableListOf<PointF>()
    private var followSim = false
    private var configDirty = false
    private var pendingStart = false
    private var pendingStartAfterPermission = false
    private var bindingUi = false
    private var lastUiKey: String? = null
    private var fusedWarned = false
    private val undoStack = ArrayDeque<List<Waypoint>>()

    // Settings sheet (only while open)
    private var settingsDialog: BottomSheetDialog? = null
    private var s: DialogSettingsBinding? = null
    private var wpAdapter: WaypointAdapter? = null
    private var wpTouchHelper: ItemTouchHelper? = null

    private lateinit var searchAdapter: SearchAdapter
    private var favorites = mutableListOf<Favorite>()

    // Real device location (Google-Maps-like blue dot)
    private var deviceFix: Location? = null
    private var centerOnNextFix = false
    private var deviceUpdatesOn = false
    private var lm: android.location.LocationManager? = null
    private val lmListener = android.location.LocationListener { l -> onDeviceFix(l) }
    private val locateTimeout = Runnable {
        if (centerOnNextFix) {
            centerOnNextFix = false
            val last = bestLastKnown()
            if (last != null) {
                onDeviceFix(last, force = true)
                map.controller.animateTo(GeoPoint(last.latitude, last.longitude), max(map.zoomLevelDouble, 16.5).coerceAtMost(map.maxZoomLevel), 600L)
                snack("Última ubicación conocida")
            } else snack("Sin señal GPS. Sal a un lugar abierto e inténtalo de nuevo.")
        }
    }

    private val stateListener: (SimulationState.Snapshot) -> Unit = { onSimState(it) }

    private val selected: LatLon?
        get() = if (cfg.hasCenter) LatLon(cfg.centerLat, cfg.centerLon) else null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasLocationPermission()) {
                startDeviceUpdates()
                if (pendingStartAfterPermission) {
                    pendingStartAfterPermission = false
                    tryStart()
                } else {
                    centerOnNextFix = true
                }
            } else if (pendingStartAfterPermission) {
                pendingStartAfterPermission = false
                showPermissionRationale()
            }
        }

    // ================================================================ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        storage = Storage(this)
        cfg = storage.loadConfig()
        favorites = storage.loadFavorites()
        mapStyle = storage.mapStyle
        selectedAddress = storage.selectedAddress

        setupMap()
        setupInsets()
        setupPanel()
        setupSearch()
        setupMapButtons()
        setupBackHandling()
        syncModeNav()
        updateModeUi()
        refreshQuickFavorites()
        updatePanelText()
        refreshOverlays()
        if (savedInstanceState == null) {
            b.bottomStack.translationY = dp(60f)
            b.bottomStack.alpha = 0f
            b.bottomStack.animate().translationY(0f).alpha(1f).setDuration(420)
                .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0.9f, 0.2f, 1f)).start()
        }

        if (!storage.onboarded) {
            storage.onboarded = true
            centerOnNextFix = true
            if (!hasLocationPermission()) permissionLauncher.launch(permissionsToRequest())
        }
    }

    override fun onStart() {
        super.onStart()
        SimulationState.addListener(stateListener)
    }

    override fun onStop() {
        SimulationState.removeListener(stateListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        startDeviceUpdates()
        if (pendingStart && MockLocationProvider.isMockAppAllowed(this)) {
            pendingStart = false
            tryStart()
        }
    }

    override fun onPause() {
        val c = map.mapCenter
        storage.saveCamera(c.latitude, c.longitude, map.zoomLevelDouble)
        stopDeviceUpdates()
        map.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        settingsDialog?.dismiss()
        map.onDetach()
        super.onDestroy()
    }

    // ================================================================ setup

    private fun dp(v: Float) = v * resources.displayMetrics.density
    private fun dpi(v: Float) = dp(v).roundToInt()

    private fun setupMap() {
        map = b.map
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        map.setTilesScaledToDpi(true)
        map.setMinZoomLevel(3.0)
        map.setVerticalMapRepetitionEnabled(false)

        val cam = storage.loadCamera()
        if (cam != null) {
            map.controller.setZoom(cam.third)
            map.controller.setCenter(GeoPoint(cam.first, cam.second))
        } else {
            map.controller.setZoom(3.5)
            map.controller.setCenter(GeoPoint(20.0, -40.0))
        }

        val density = resources.displayMetrics.density
        eventsOverlay = MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                onMapTap(p); return true
            }

            override fun longPressHelper(p: GeoPoint): Boolean {
                onMapLongPress(p); return true
            }
        })
        val blue = ContextCompat.getColor(this, R.color.accent)
        areaOverlay = CircleOverlay(density)
        planOverlay = PathOverlay(Color.WHITE, 3.5f * density, dashed = false)
        trailOverlay = PathOverlay(blue, 3f * density, dashed = true)
        simOverlay = SimPositionOverlay(density, Color.WHITE, Color.BLACK, Color.argb(60, 255, 255, 255))
        deviceOverlay = SimPositionOverlay(density, blue, Color.WHITE, Color.argb(50, Color.red(blue), Color.green(blue), Color.blue(blue)))
        drawOverlay = DrawOverlay(density) { ev -> handleMapTouch(ev) }

        map.overlays.add(eventsOverlay)
        map.overlays.add(areaOverlay)
        map.overlays.add(planOverlay)
        map.overlays.add(trailOverlay)
        map.overlays.add(deviceOverlay)
        map.overlays.add(simOverlay)
        map.overlays.add(drawOverlay)
        applyMapStyle(mapStyle)
    }

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            b.topBar.updatePadding(left = bars.left + dpi(12f), top = bars.top + dpi(10f), right = bars.right + dpi(12f))
            b.bottomStack.updatePadding(left = bars.left + dpi(10f), right = bars.right + dpi(10f), bottom = bars.bottom + dpi(8f))
            insets
        }
        // The tab bar floats inside our own padded stack: don't let it add system-bar padding again.
        ViewCompat.setOnApplyWindowInsetsListener(b.modeNav) { _, insets -> insets }
    }

    private fun setupPanel() {
        b.btnStartStop.setOnClickListener {
            if (SimulationState.snapshot.status != SimulationState.Status.IDLE) SimulationService.stop(this) else tryStart()
        }
        b.btnPause.setOnClickListener {
            if (SimulationState.snapshot.status == SimulationState.Status.PAUSED) SimulationService.resume(this)
            else SimulationService.pause(this)
        }
        b.btnApply.setOnClickListener { tryStart() }
        b.btnSettings.setOnClickListener { showSettingsSheet() }
        b.btnSaveFav.setOnClickListener {
            val sel = selected
            if (sel == null) snack("Primero elige un punto en el mapa") else showFavoriteDialog(null, sel, null)
        }
        b.coordsText.setOnClickListener { if (!cfg.mode.usesWaypoints) copySelected() }
        b.addressText.setOnClickListener {
            if (cfg.mode.usesWaypoints) showSettingsSheet()
            else selected?.let { map.controller.animateTo(GeoPoint(it.lat, it.lon), max(map.zoomLevelDouble, 15.0), 600L) }
        }

        b.modeNav.setOnItemSelectedListener { item ->
            if (!bindingUi) {
                val m = modeForNav(item.itemId)
                if (m != null && m != cfg.mode) changeMode(m)
            }
            true
        }
    }

    private fun setupSearch() {
        searchAdapter = SearchAdapter { onSearchResult(it) }
        b.searchResults.layoutManager = LinearLayoutManager(this)
        b.searchResults.adapter = searchAdapter
        b.searchInput.setOnEditorActionListener { _, actionId, event ->
            val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                runSearch(); true
            } else false
        }
        b.searchInput.doAfterTextChanged {
            b.searchClear.isVisible = !it.isNullOrEmpty()
            if (it.isNullOrEmpty()) hideResults()
        }
        b.searchClear.setOnClickListener {
            b.searchInput.setText("")
            hideResults()
            hideKeyboard()
        }
    }

    private fun setupMapButtons() {
        b.fabLayers.setOnClickListener { showMapTypeDialog() }
        b.fabFavorites.setOnClickListener { showFavoritesSheet() }
        b.fabDraw.setOnClickListener { setDrawing(!drawing) }
        b.fabUndo.setOnClickListener { undo() }
        b.fabMyLocation.setOnClickListener { onMyLocation() }
    }

    private fun setupBackHandling() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    drawing -> setDrawing(false)
                    b.searchResults.isVisible -> hideResults()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
    }

    // ================================================================ modes

    private fun navForMode(m: MovementMode) = when (m) {
        MovementMode.STATIC -> R.id.navStatic
        MovementMode.RANDOM -> R.id.navRandom
        MovementMode.ROUTE -> R.id.navRoute
        MovementMode.CIRCULAR -> R.id.navCircle
        MovementMode.POINT_TO_POINT -> R.id.navP2P
    }

    private fun modeForNav(id: Int): MovementMode? = when (id) {
        R.id.navStatic -> MovementMode.STATIC
        R.id.navRandom -> MovementMode.RANDOM
        R.id.navRoute -> MovementMode.ROUTE
        R.id.navCircle -> MovementMode.CIRCULAR
        R.id.navP2P -> MovementMode.POINT_TO_POINT
        else -> null
    }

    private fun syncModeNav() {
        bindingUi = true
        b.modeNav.selectedItemId = navForMode(cfg.mode)
        bindingUi = false
    }

    private fun changeMode(m: MovementMode, hint: Boolean = true) {
        if (cfg.mode == m) return
        setDrawing(false)
        cfg.mode = m
        undoStack.clear()
        saveCfg(true)
        syncModeNav()
        lastUiKey = null
        onSimState(SimulationState.snapshot)
        updateModeUi()
        refreshOverlays()
        if (hint) snack(modeHint(m))
    }

    private fun modeHint(m: MovementMode) = when (m) {
        MovementMode.STATIC -> "Fijo: toca el mapa para elegir el punto"
        MovementMode.RANDOM -> "Aleatorio: se mueve dentro del radio (⚙ para ajustarlo)"
        MovementMode.ROUTE -> "Ruta: toca el mapa para añadir puntos o ✎ para dibujar"
        MovementMode.CIRCULAR -> "Círculo: da vueltas alrededor del punto elegido"
        MovementMode.POINT_TO_POINT -> "Destinos: toca el mapa para añadir paradas"
    }

    private fun updateModeUi() {
        val m = cfg.mode
        b.fabDraw.isVisible = m.usesWaypoints
        b.fabUndo.isVisible = m.usesWaypoints
        b.fabUndo.isEnabled = undoStack.isNotEmpty()
        b.btnSaveFav.isVisible = !m.usesWaypoints
        updatePanelText()
        bindSettings()
    }

    // ================================================================ config persistence

    private fun saveCfg(affectsSimulation: Boolean) {
        storage.saveConfig(cfg)
        if (affectsSimulation && SimulationState.snapshot.status != SimulationState.Status.IDLE) {
            configDirty = true
            updateApplyButton()
        }
    }

    private fun updateApplyButton() {
        b.btnApply.isVisible = configDirty && SimulationState.snapshot.status != SimulationState.Status.IDLE
    }

    // ================================================================ settings sheet (everything in one place)

    private fun showSettingsSheet() {
        if (settingsDialog?.isShowing == true) return
        val d = BottomSheetDialog(this)
        val v = DialogSettingsBinding.inflate(layoutInflater)
        d.setContentView(v.root)
        s = v
        settingsDialog = d
        d.setOnDismissListener {
            s = null
            wpAdapter = null
            wpTouchHelper = null
            settingsDialog = null
            releaseMapFraming()
        }
        v.btnDone.setOnClickListener { d.dismiss() }

        // Movement
        SPEEDS.forEach { (label, _) -> v.speedPresets.addTab(v.speedPresets.newTab().setText(label)) }
        v.speedPresets.onSelect { i ->
            cfg.speedKmh = SPEEDS[i].second.toDouble()
            v.speedSlider.setSafe(cfg.speedKmh.toFloat())
            onSpeedChanged()
        }
        v.speedSlider.onUserChange {
            cfg.speedKmh = it.toDouble()
            syncSpeedPresets()
            onSpeedChanged()
        }

        // Area: the circle is redrawn live while dragging; the map re-frames when you let go.
        v.radiusSlider.onUserChange {
            cfg.radiusM = sliderToRadius(it)
            v.radiusValue.text = Fmt.radius(cfg.radiusM)
            saveCfg(true)
            updatePanelText()
            refreshShapes()
        }
        v.radiusSlider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) = frameForSheet()
        })
        v.switchClockwise.onToggle {
            cfg.clockwise = it
            saveCfg(true)
            refreshShapes()
        }

        // Route
        val adapter = WaypointAdapter({ currentPoints() }, { cfg.mode == MovementMode.POINT_TO_POINT },
            object : WaypointAdapter.Callbacks {
                override fun onWaypointClick(position: Int) {
                    val w = currentPoints().getOrNull(position) ?: return
                    map.controller.animateTo(GeoPoint(w.lat, w.lon))
                    showWaypointDialog(position)
                }

                override fun onWaypointDelete(position: Int) = removePoint(position)

                override fun onWaypointStartDrag(holder: RecyclerView.ViewHolder) {
                    wpTouchHelper?.startDrag(holder)
                }
            })
        wpAdapter = adapter
        v.waypointList.layoutManager = LinearLayoutManager(this)
        v.waypointList.adapter = adapter
        wpTouchHelper = ItemTouchHelper(reorderCallback({ currentPoints() }, { adapter }, { pushUndo() }, { onPointsChanged() }))
            .also { it.attachToRecyclerView(v.waypointList) }

        v.btnDraw.setOnClickListener {
            d.dismiss()
            setDrawing(true)
        }
        v.btnUndo.setOnClickListener { undo() }
        v.btnReverse.setOnClickListener { editPoints(min = 2) { it.reverse() } }
        v.btnClearPts.setOnClickListener {
            editPoints(min = 1) { it.clear() }
            snack("Puntos borrados · puedes deshacer")
        }
        LOOPS.forEach { (label, _) -> v.loopToggle.addTab(v.loopToggle.newTab().setText(label)) }
        v.loopToggle.onSelect { i ->
            cfg.routeLoop = LOOPS[i].second
            v.switchRepeat.isVisible = cfg.routeLoop != RouteLoop.ONE_WAY
            saveCfg(true)
            refreshShapes()
            updatePanelText()
            updatePointsValue()
        }
        v.switchRepeat.onToggle {
            cfg.repeat = it
            saveCfg(true)
        }
        v.p2pPauseSlider.onUserChange {
            cfg.p2pPauseSec = it.roundToInt()
            v.p2pPauseValue.text = Fmt.duration(cfg.p2pPauseSec.toDouble())
            saveCfg(true)
        }

        // Advanced
        v.advVariation.onUserChange {
            cfg.speedVariation = it / 100.0
            v.variationValue.text = "±${it.roundToInt()} %"
            saveCfg(true)
        }
        v.advPauseProb.onUserChange {
            cfg.pauseProbability = it / 100.0
            v.pauseProbValue.text = "${it.roundToInt()} %"
            saveCfg(true)
        }
        v.advPauseRange.addOnChangeListener { slider, _, fromUser ->
            if (!fromUser || slider.values.size < 2) return@addOnChangeListener
            cfg.pauseMinSec = slider.values[0].roundToInt()
            cfg.pauseMaxSec = slider.values[1].roundToInt()
            v.pauseRangeValue.text = pauseRangeText()
            saveCfg(true)
        }
        v.advInterval.onUserChange {
            cfg.updateIntervalMs = it.roundToInt()
            v.intervalValue.text = intervalText()
            saveCfg(true)
        }
        v.advNoise.onToggle {
            cfg.gpsNoise = it
            saveCfg(true)
        }
        v.btnResetAdvanced.setOnClickListener {
            val def = SimConfig()
            cfg.speedVariation = def.speedVariation
            cfg.pauseProbability = def.pauseProbability
            cfg.pauseMinSec = def.pauseMinSec
            cfg.pauseMaxSec = def.pauseMaxSec
            cfg.updateIntervalMs = def.updateIntervalMs
            cfg.gpsNoise = def.gpsNoise
            saveCfg(true)
            bindSettings()
        }

        // Location
        v.btnEditCoords.setOnClickListener { showCoordinatesDialog() }
        v.btnCopy.setOnClickListener { copySelected() }

        bindSettings()
        // Half-height and no dimming, so the map (circle, route) stays visible above it.
        d.behavior.maxHeight = (resources.displayMetrics.heightPixels * 0.56).roundToInt()
        d.behavior.skipCollapsed = true
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.show()
        v.root.post { frameForSheet() }
    }

    /** Pushes the current config into the open settings sheet (no-op when it is closed). */
    @SuppressLint("NotifyDataSetChanged")
    private fun bindSettings() {
        val v = s ?: return
        val m = cfg.mode
        bindingUi = true
        v.settingsTitle.text = "Ajustes · ${m.label}"
        v.settingsHint.text = when (m) {
            MovementMode.STATIC -> "Ubicación fija. Elige el punto en el mapa."
            MovementMode.RANDOM -> "Paseo natural dentro del radio, con curvas y pausas."
            MovementMode.ROUTE -> "Toca el mapa para añadir puntos; cerca de la línea inserta uno intermedio. Mantén pulsado un punto para moverlo."
            MovementMode.CIRCULAR -> "Vueltas alrededor del punto elegido."
            MovementMode.POINT_TO_POINT -> "Línea recta entre destinos, con parada en cada uno."
        }
        v.speedSection.isVisible = m != MovementMode.STATIC
        v.areaSection.isVisible = m == MovementMode.RANDOM || m == MovementMode.CIRCULAR
        v.switchClockwise.isVisible = m == MovementMode.CIRCULAR
        v.routeSection.isVisible = m.usesWaypoints
        v.p2pPausePanel.isVisible = m == MovementMode.POINT_TO_POINT
        v.randomPausePanel.isVisible = m == MovementMode.RANDOM

        v.speedSlider.setSafe(cfg.speedKmh.toFloat())
        v.speedValue.text = speedText()
        v.radiusSlider.setSafe(radiusToSlider(cfg.radiusM))
        v.radiusValue.text = Fmt.radius(cfg.radiusM)
        v.switchClockwise.isChecked = cfg.clockwise
        v.loopToggle.getTabAt(LOOPS.indexOfFirst { it.second == cfg.routeLoop })?.select()
        v.switchRepeat.isChecked = cfg.repeat
        v.switchRepeat.isVisible = cfg.routeLoop != RouteLoop.ONE_WAY
        v.p2pPauseSlider.setSafe(cfg.p2pPauseSec.toFloat())
        v.p2pPauseValue.text = Fmt.duration(cfg.p2pPauseSec.toDouble())

        v.advVariation.setSafe((cfg.speedVariation * 100).toFloat())
        v.variationValue.text = "±${(cfg.speedVariation * 100).roundToInt()} %"
        v.advPauseProb.setSafe((cfg.pauseProbability * 100).toFloat())
        v.pauseProbValue.text = "${(cfg.pauseProbability * 100).roundToInt()} %"
        val r = v.advPauseRange
        r.values = listOf(
            stepped(r.valueFrom, r.valueTo, r.stepSize, minOf(cfg.pauseMinSec, cfg.pauseMaxSec).toFloat()),
            stepped(r.valueFrom, r.valueTo, r.stepSize, maxOf(cfg.pauseMinSec, cfg.pauseMaxSec).toFloat())
        )
        v.pauseRangeValue.text = pauseRangeText()
        v.advInterval.setSafe(cfg.updateIntervalMs.toFloat())
        v.intervalValue.text = intervalText()
        v.advNoise.isChecked = cfg.gpsNoise
        syncSpeedPresets()
        bindingUi = false

        wpAdapter?.notifyDataSetChanged()
        v.waypointEmpty.isVisible = currentPoints().isEmpty()
        v.btnUndo.isEnabled = undoStack.isNotEmpty()
        updatePointsValue()
    }

    // ---- tiny listener helpers (keep the settings code short)

    private fun Slider.onUserChange(block: (Float) -> Unit) =
        addOnChangeListener { _, value, fromUser -> if (fromUser) block(value) }

    private fun android.widget.CompoundButton.onToggle(block: (Boolean) -> Unit) =
        setOnCheckedChangeListener { _, checked -> if (!bindingUi) block(checked) }

    private fun TabLayout.onSelect(block: (Int) -> Unit) =
        addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (!bindingUi) block(tab.position)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

    private fun onSpeedChanged() {
        s?.speedValue?.text = speedText()
        saveCfg(true)
        updatePanelText()
        updatePointsValue()
    }

    private fun speedText() = "${cfg.speedKmh.roundToInt()} km/h"

    private fun pauseRangeText() =
        "${Fmt.duration(cfg.pauseMinSec.toDouble())} – ${Fmt.duration(cfg.pauseMaxSec.toDouble())}"

    private fun intervalText() = String.format(Locale.US, "%.2f s", cfg.updateIntervalMs / 1000.0)

    /** The segment always shows the speed's category; the slider fine-tunes inside it. */
    private fun syncSpeedPresets() {
        val v = s ?: return
        val kmh = cfg.speedKmh
        val i = when {
            kmh <= 7 -> 0
            kmh <= 14 -> 1
            kmh <= 30 -> 2
            else -> 3
        }
        if (v.speedPresets.selectedTabPosition != i) {
            val was = bindingUi
            bindingUi = true
            v.speedPresets.getTabAt(i)?.select()
            bindingUi = was
        }
    }

    private fun updatePointsValue() {
        s?.pointsValue?.text = routeSummary() ?: "0"
    }

    private fun sliderToRadius(v: Float): Double {
        val r = 20.0 * 1000.0.pow(v / 100.0)
        return when {
            r < 100 -> (r / 5).roundToInt() * 5.0
            r < 1000 -> (r / 10).roundToInt() * 10.0
            else -> (r / 50).roundToInt() * 50.0
        }
    }

    private fun radiusToSlider(r: Double): Float =
        (100.0 * ln(r.coerceIn(20.0, 20000.0) / 20.0) / ln(1000.0)).toFloat()

    private fun stepped(from: Float, to: Float, step: Float, v: Float): Float {
        val x = if (step > 0f) ((v - from) / step).roundToInt() * step + from else v
        return x.coerceIn(from, to)
    }

    private fun Slider.setSafe(v: Float) {
        value = stepped(valueFrom, valueTo, stepSize, v)
    }

    // ================================================================ framing the map above sheets

    /**
     * Fits what is being edited (radius circle, route) into the part of the map that is still
     * visible between the search bar and the open sheet, by shifting the map's centre up.
     */
    private fun frameForSheet() {
        val sheet = settingsDialog?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return
        val loc = IntArray(2)
        sheet.getLocationOnScreen(loc)
        val visibleTop = b.topBar.bottom + dpi(8f)
        val visibleBottom = loc[1] - dpi(8f)
        if (visibleBottom - visibleTop < dpi(120f)) return
        val bbox = editingBounds() ?: return
        val pad = dpi(28f)
        val zoom = MapView.getTileSystem().getBoundingBoxZoom(bbox, map.width - 2 * pad, visibleBottom - visibleTop - 2 * pad)
            .let { if (it == Double.MIN_VALUE) 16.0 else it }
            .coerceIn(map.minZoomLevel, map.maxZoomLevel)
            .coerceAtMost(17.5)
        map.setMapCenterOffset(0, (visibleTop + visibleBottom) / 2 - map.height / 2)
        map.controller.animateTo(bbox.centerWithDateLine, zoom, 450L)
    }

    private fun releaseMapFraming() {
        if (map.mapCenterOffsetY == 0) return
        // Keep the visible picture still while removing the offset.
        val c = map.projection.fromPixels(map.width / 2, map.height / 2)
        map.setMapCenterOffset(0, 0)
        map.controller.setCenter(c)
    }

    private fun editingBounds(): BoundingBox? {
        val pts: List<LatLon> = when (cfg.mode) {
            MovementMode.RANDOM, MovementMode.CIRCULAR -> selected?.let { c ->
                listOf(0.0, 90.0, 180.0, 270.0).map { GeoMath.destination(c, it, cfg.radiusM * 1.08) }
            } ?: emptyList()
            MovementMode.ROUTE, MovementMode.POINT_TO_POINT -> currentPoints().map { it.toLatLon() }
            MovementMode.STATIC -> selected?.let { listOf(it) } ?: emptyList()
        }
        if (pts.isEmpty()) return null
        return BoundingBox(pts.maxOf { it.lat }, pts.maxOf { it.lon }, pts.minOf { it.lat }, pts.minOf { it.lon })
    }

    // ================================================================ panel text

    private fun routeSummary(): String? {
        val pts = currentPoints().map { it.toLatLon() }
        if (pts.isEmpty()) return null
        var len = GeoMath.pathLength(pts)
        when (cfg.routeLoop) {
            RouteLoop.ROUND_TRIP -> len *= 2
            RouteLoop.LOOP -> if (pts.size > 2) len += GeoMath.distance(pts.last(), pts.first())
            RouteLoop.ONE_WAY -> Unit
        }
        val secs = len / (cfg.speedKmh / 3.6).coerceAtLeast(0.1)
        return "${pts.size} · ${Fmt.distance(len)} · ${Fmt.duration(secs)}"
    }

    /** The two panel lines adapt to the mode: in route modes they summarise the route. */
    private fun updatePanelText() {
        if (cfg.mode.usesWaypoints) {
            val pts = currentPoints()
            val noun = if (cfg.mode == MovementMode.POINT_TO_POINT) "destinos" else "puntos"
            if (pts.isEmpty()) {
                b.addressText.text = "Toca el mapa para añadir $noun"
                b.coordsText.text = "Mínimo 2 · ✎ para dibujar a mano"
            } else {
                b.addressText.text = "${pts.size} $noun en la ruta"
                b.coordsText.text = (routeSummary()?.substringAfter(" · ") ?: "") + " · " + speedText()
            }
            return
        }
        val sel = selected
        if (sel == null) {
            b.addressText.text = "Toca el mapa para elegir un punto"
            b.coordsText.text = "o busca un lugar arriba"
        } else {
            b.addressText.text = selectedAddress.ifBlank { if (resolvingAddress) "Buscando dirección…" else "Punto personalizado" }
            val extra = when (cfg.mode) {
                MovementMode.RANDOM -> " · r ${Fmt.radius(cfg.radiusM)}"
                MovementMode.CIRCULAR -> " · r ${Fmt.radius(cfg.radiusM)} · ${speedText()}"
                else -> ""
            }
            b.coordsText.text = Fmt.coords(sel.lat, sel.lon) + extra
        }
    }

    // ================================================================ map interaction

    private fun onMapTap(p: GeoPoint) {
        hideKeyboard()
        if (b.searchResults.isVisible) {
            hideResults(); return
        }
        if (cfg.mode.usesWaypoints) addOrInsertWaypoint(p)
        else selectLocation(LatLon(p.latitude, p.longitude), moveCamera = false, address = null)
    }

    private fun onMapLongPress(p: GeoPoint) {
        if (cfg.mode.usesWaypoints) {
            addOrInsertWaypoint(p)
            return
        }
        selectLocation(LatLon(p.latitude, p.longitude), moveCamera = false, address = null)
    }

    private fun selectLocation(ll: LatLon, moveCamera: Boolean, address: String?) {
        cfg.hasCenter = true
        cfg.centerLat = ll.lat
        cfg.centerLon = ll.lon
        saveCfg(cfg.mode.usesCenter)
        reverseJob?.cancel()
        resolvingAddress = false
        if (address != null) {
            selectedAddress = address
            storage.selectedAddress = address
        } else {
            selectedAddress = ""
            storage.selectedAddress = ""
            reverseGeocode(ll)
        }
        updatePanelText()
        refreshOverlays()
        if (moveCamera) map.controller.animateTo(GeoPoint(ll.lat, ll.lon), max(map.zoomLevelDouble, 16.0).coerceAtMost(map.maxZoomLevel), 800L)
    }

    private fun reverseGeocode(ll: LatLon) {
        resolvingAddress = true
        reverseJob = lifecycleScope.launch {
            delay(300)
            val a = withContext(Dispatchers.IO) { Geocoding.reverse(applicationContext, ll.lat, ll.lon) }
            if (selected == ll) {
                resolvingAddress = false
                selectedAddress = a ?: ""
                storage.selectedAddress = selectedAddress
                updatePanelText()
            }
        }
    }

    private fun copySelected() {
        val sel = selected ?: return snack("No hay un punto elegido")
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Coordenadas", Fmt.coords(sel.lat, sel.lon)))
        snack("Coordenadas copiadas")
    }

    private fun currentPoints(): MutableList<Waypoint> = cfg.pointsFor(cfg.mode)

    private fun addOrInsertWaypoint(p: GeoPoint) {
        val idx = findInsertIndex(p)
        val w = Waypoint(p.latitude, p.longitude, 0)
        editPoints { if (idx >= 0) it.add(idx, w) else it.add(w) }
    }

    private fun findInsertIndex(p: GeoPoint): Int {
        val list = currentPoints()
        if (list.size < 2) return -1
        val pj = map.projection
        val tap = pj.toPixels(p, null)
        var best = -1
        var bestD = dp(22f)
        for (i in 0 until list.size - 1) {
            val a = pj.toPixels(GeoPoint(list[i].lat, list[i].lon), null)
            val c = pj.toPixels(GeoPoint(list[i + 1].lat, list[i + 1].lon), null)
            val d = segmentDistance(tap.x.toFloat(), tap.y.toFloat(), a.x.toFloat(), a.y.toFloat(), c.x.toFloat(), c.y.toFloat())
            if (d < bestD) {
                bestD = d; best = i + 1
            }
        }
        return best
    }

    private fun segmentDistance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        if (len2 < 1e-3f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    /** Applies an undoable edit to the current route points. */
    private fun editPoints(min: Int = 0, edit: (MutableList<Waypoint>) -> Unit) {
        if (currentPoints().size < min) return
        pushUndo()
        edit(currentPoints())
        onPointsChanged()
    }

    private fun removePoint(index: Int) {
        if (index in currentPoints().indices) editPoints { it.removeAt(index) }
    }

    private fun pushUndo() {
        undoStack.addLast(currentPoints().map { it.copy() })
        while (undoStack.size > 60) undoStack.removeFirst()
        b.fabUndo.isEnabled = true
        s?.btnUndo?.isEnabled = true
    }

    private fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return snack("Nada que deshacer")
        val list = currentPoints()
        list.clear()
        list.addAll(prev)
        onPointsChanged()
    }

    private fun onPointsChanged() {
        saveCfg(true)
        b.fabUndo.isEnabled = undoStack.isNotEmpty()
        bindSettings()
        updatePanelText()
        refreshOverlays()
    }

    // ================================================================ drawing

    private fun setDrawing(on: Boolean) {
        if (drawing == on) return
        drawing = on
        strokePx.clear()
        drawOverlay.stroke = emptyList()
        b.fabDraw.backgroundTintList = ColorStateList.valueOf(if (on) Color.WHITE else Color.TRANSPARENT)
        b.fabDraw.iconTint = ColorStateList.valueOf(if (on) Color.BLACK else Color.WHITE)
        if (on) snack("Dibuja con el dedo · pulsa ✎ para terminar")
        map.invalidate()
    }

    private fun handleMapTouch(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            followSim = false
            hideKeyboard()
        }
        if (!drawing || ev.pointerCount > 1) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                strokePx.clear()
                strokePx.add(PointF(ev.x, ev.y))
            }
            MotionEvent.ACTION_MOVE -> {
                val last = strokePx.lastOrNull()
                if (last == null || hypot(ev.x - last.x, ev.y - last.y) > dp(4f)) strokePx.add(PointF(ev.x, ev.y))
            }
            MotionEvent.ACTION_UP -> {
                strokePx.add(PointF(ev.x, ev.y))
                commitStroke()
            }
            MotionEvent.ACTION_CANCEL -> strokePx.clear()
        }
        drawOverlay.stroke = ArrayList(strokePx)
        map.invalidate()
        return true
    }

    private fun commitStroke() {
        val simplified = simplify(strokePx, dp(7f))
        strokePx.clear()
        if (simplified.isEmpty()) return
        pushUndo()
        val list = currentPoints()
        val pj = map.projection
        simplified.forEach { p ->
            val g = pj.fromPixels(p.x.roundToInt(), p.y.roundToInt())
            val last = list.lastOrNull()
            if (last == null || GeoMath.distance(last.lat, last.lon, g.latitude, g.longitude) > 1.0) {
                list.add(Waypoint(g.latitude, g.longitude, 0))
            }
        }
        onPointsChanged()
    }

    /** Douglas–Peucker simplification in screen space. */
    private fun simplify(pts: List<PointF>, tol: Float): List<PointF> {
        if (pts.size < 3) return pts.toList()
        val keep = BooleanArray(pts.size)
        keep[0] = true
        keep[pts.size - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack.addLast(0 to pts.size - 1)
        while (stack.isNotEmpty()) {
            val (st, e) = stack.removeLast()
            var maxD = 0f
            var idx = -1
            for (i in st + 1 until e) {
                val d = segmentDistance(pts[i].x, pts[i].y, pts[st].x, pts[st].y, pts[e].x, pts[e].y)
                if (d > maxD) {
                    maxD = d; idx = i
                }
            }
            if (idx >= 0 && maxD > tol) {
                keep[idx] = true
                stack.addLast(st to idx)
                stack.addLast(idx to e)
            }
        }
        return pts.filterIndexed { i, _ -> keep[i] }
    }

    // ================================================================ overlays

    /** Cheap redraw of the area circle / planned path only (used while dragging sliders). */
    private fun refreshShapes() {
        val sel = selected
        areaOverlay.center = if (cfg.mode == MovementMode.RANDOM) sel else null
        areaOverlay.radiusM = cfg.radiusM

        planOverlay.points = when (cfg.mode) {
            MovementMode.CIRCULAR -> sel?.let {
                val c = EngineFactory.circlePoints(it, cfg.radiusM, cfg.clockwise)
                c + c.first()
            } ?: emptyList()
            MovementMode.ROUTE, MovementMode.POINT_TO_POINT -> {
                val pts = currentPoints().map { it.toLatLon() }
                if (cfg.routeLoop == RouteLoop.LOOP && pts.size > 2) pts + pts.first() else pts
            }
            else -> emptyList()
        }
        map.invalidate()
    }

    private fun refreshOverlays() {
        refreshShapes()
        val sel = selected
        map.overlays.remove(deviceOverlay)
        map.overlays.remove(simOverlay)
        map.overlays.remove(drawOverlay)
        waypointMarkers.forEach { map.overlays.remove(it) }
        waypointMarkers.clear()
        selectedMarker?.let { map.overlays.remove(it) }

        if (cfg.mode.usesWaypoints) {
            val list = currentPoints()
            list.forEachIndexed { i, w -> waypointMarkers.add(makeWaypointMarker(i, w, list.size)) }
            map.overlays.addAll(waypointMarkers)
        }
        if (sel != null && !cfg.mode.usesWaypoints) {
            val m = selectedMarker ?: makeSelectedMarker().also { selectedMarker = it }
            m.position = GeoPoint(sel.lat, sel.lon)
            map.overlays.add(m)
        }
        map.overlays.add(deviceOverlay)
        map.overlays.add(simOverlay)
        map.overlays.add(drawOverlay)
        map.invalidate()
    }

    private fun makeSelectedMarker(): Marker {
        val m = Marker(map)
        m.icon = ContextCompat.getDrawable(this, R.drawable.ic_pin)
        m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        m.isDraggable = true
        m.setOnMarkerClickListener { _, _ -> showSettingsSheet(); true }
        m.setOnMarkerDragListener(object : Marker.OnMarkerDragListener {
            override fun onMarkerDrag(marker: Marker) {}
            override fun onMarkerDragStart(marker: Marker) {}
            override fun onMarkerDragEnd(marker: Marker) {
                val p = marker.position
                selectLocation(LatLon(p.latitude, p.longitude), moveCamera = false, address = null)
            }
        })
        return m
    }

    private fun makeWaypointMarker(i: Int, w: Waypoint, n: Int): Marker {
        val m = Marker(map)
        m.position = GeoPoint(w.lat, w.lon)
        m.icon = numberIcon(i + 1, i == 0, i == n - 1 && n > 1, cfg.mode == MovementMode.ROUTE && w.pauseSec > 0)
        m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        m.isDraggable = true
        m.setOnMarkerClickListener { _, _ -> showWaypointDialog(i); true }
        m.setOnMarkerDragListener(object : Marker.OnMarkerDragListener {
            override fun onMarkerDrag(marker: Marker) {}
            override fun onMarkerDragStart(marker: Marker) {
                pushUndo()
            }

            override fun onMarkerDragEnd(marker: Marker) {
                val list = currentPoints()
                if (i in list.indices) {
                    list[i].lat = marker.position.latitude
                    list[i].lon = marker.position.longitude
                }
                onPointsChanged()
            }
        })
        return m
    }

    /** Circular monochrome waypoint badges: start = white, end = black, middle = dark grey. */
    private fun numberIcon(n: Int, start: Boolean, end: Boolean, hasPause: Boolean): Drawable {
        val key = "$n-$start-$end-$hasPause"
        iconCache[key]?.let { return it }
        val size = dpi(28f)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = size / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = if (start) Color.BLACK else Color.WHITE
        c.drawCircle(r, r, r, paint)
        paint.color = when {
            start -> Color.WHITE
            end -> Color.BLACK
            else -> Color.rgb(38, 38, 38)
        }
        c.drawCircle(r, r, r - dp(2f), paint)
        if (hasPause) {
            paint.color = ContextCompat.getColor(this, R.color.warning)
            c.drawCircle(size - dp(5f), dp(5f), dp(4.5f), paint)
        }
        paint.color = if (start) Color.BLACK else Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.inter_semibold) ?: Typeface.DEFAULT_BOLD
        paint.textSize = dp(if (n < 100) 12f else 9.5f)
        val y = r - (paint.descent() + paint.ascent()) / 2
        c.drawText(n.toString(), r, y, paint)
        val d = BitmapDrawable(resources, bmp)
        iconCache[key] = d
        return d
    }

    private fun showWaypointDialog(index: Int) {
        val list = currentPoints()
        if (index !in list.indices) return
        val w = list[index]
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(if (cfg.mode == MovementMode.POINT_TO_POINT) "Destino ${index + 1}" else "Punto ${index + 1}")
            .setNeutralButton("Eliminar") { _, _ -> removePoint(index) }
            .setNegativeButton("Cerrar", null)
        if (cfg.mode == MovementMode.ROUTE) {
            val v = DialogWaypointBinding.inflate(layoutInflater)
            v.wpCoordsInfo.text = Fmt.coords(w.lat, w.lon)
            v.wpPauseInput.setText(w.pauseSec.toString())
            builder.setView(v.root).setPositiveButton("Guardar") { _, _ ->
                val secs = v.wpPauseInput.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(0, 24 * 3600) ?: 0
                if (secs != w.pauseSec) {
                    pushUndo()
                    w.pauseSec = secs
                    onPointsChanged()
                }
            }
        } else {
            builder.setMessage(Fmt.coords(w.lat, w.lon) + "\n\nMantén pulsado el punto en el mapa para moverlo.")
        }
        builder.show()
    }

    // ================================================================ search

    private fun runSearch() {
        val q = b.searchInput.text?.toString()?.trim().orEmpty()
        if (q.isEmpty()) return
        hideKeyboard()
        Geocoding.parseCoordinates(q)?.let { ll ->
            hideResults()
            if (cfg.mode.usesWaypoints) changeMode(MovementMode.STATIC, hint = false)
            selectLocation(ll, moveCamera = true, address = null)
            return
        }
        searchJob?.cancel()
        b.searchProgress.isVisible = true
        searchJob = lifecycleScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { Geocoding.search(applicationContext, q) } }
            b.searchProgress.isVisible = false
            val list = result.getOrNull()
            when {
                list == null -> snack("Sin conexión para buscar")
                list.isEmpty() -> {
                    hideResults(); snack("Sin resultados")
                }
                else -> {
                    searchAdapter.submit(list)
                    b.searchResults.isVisible = true
                }
            }
        }
    }

    private fun onSearchResult(p: Geocoding.Place) {
        hideResults()
        b.searchInput.setText(p.name)
        b.searchInput.clearFocus()
        hideKeyboard()
        if (cfg.mode.usesWaypoints) {
            // In route modes a search result becomes the next point of the route.
            editPoints { it.add(Waypoint(p.lat, p.lon, 0)) }
            map.controller.animateTo(GeoPoint(p.lat, p.lon), max(map.zoomLevelDouble, 15.0), 800L)
            snack("Añadido a la ruta: ${p.name}")
        } else {
            selectLocation(LatLon(p.lat, p.lon), moveCamera = true, address = p.full)
        }
    }

    private fun hideResults() {
        b.searchResults.isVisible = false
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(b.searchInput.windowToken, 0)
    }

    // ================================================================ favourites

    private fun refreshQuickFavorites() {
        val g = b.quickFavGroup
        g.removeAllViews()
        favorites.take(15).forEachIndexed { i, f ->
            val btn = TextView(this)
            btn.text = f.name
            btn.setBackgroundResource(R.drawable.glass_capsule)
            btn.setTextColor(Color.WHITE)
            btn.textSize = 13f
            btn.gravity = Gravity.CENTER
            btn.setPadding(dpi(16f), 0, dpi(16f), 0)
            btn.isClickable = true
            btn.stateListAnimator = android.animation.AnimatorInflater.loadStateListAnimator(this, R.animator.press)
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dpi(36f))
            if (i > 0) lp.marginStart = dpi(6f)
            btn.layoutParams = lp
            btn.setOnClickListener { openFavorite(f) }
            btn.setOnLongClickListener { simulateFavorite(f); true }
            g.addView(btn)
        }
        b.quickFavScroll.isVisible = favorites.isNotEmpty()
    }

    private fun openFavorite(f: Favorite) {
        if (cfg.mode.usesWaypoints) changeMode(MovementMode.STATIC, hint = false)
        selectLocation(LatLon(f.lat, f.lon), moveCamera = true, address = f.address.ifBlank { f.name })
    }

    private fun simulateFavorite(f: Favorite) {
        openFavorite(f)
        tryStart()
    }

    private fun showFavoritesSheet() {
        val dialog = BottomSheetDialog(this)
        val v = DialogFavoritesBinding.inflate(layoutInflater)
        dialog.setContentView(v.root)
        lateinit var adapter: FavoriteAdapter
        lateinit var helper: ItemTouchHelper

        @SuppressLint("NotifyDataSetChanged")
        fun refresh() {
            adapter.notifyDataSetChanged()
            v.favEmpty.isVisible = favorites.isEmpty()
            v.favHint.isVisible = favorites.isNotEmpty()
            refreshQuickFavorites()
        }

        adapter = FavoriteAdapter(favorites, object : FavoriteAdapter.Callbacks {
            override fun onOpen(f: Favorite) {
                dialog.dismiss(); openFavorite(f)
            }

            override fun onSimulate(f: Favorite) {
                dialog.dismiss(); simulateFavorite(f)
            }

            override fun onMore(f: Favorite, anchor: View) {
                val pm = PopupMenu(this@MainActivity, anchor)
                pm.menu.add(0, 1, 0, "Editar")
                pm.menu.add(0, 2, 1, "Copiar coordenadas")
                pm.menu.add(0, 3, 2, "Eliminar")
                pm.setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        1 -> showFavoriteDialog(f, null) { refresh() }
                        2 -> {
                            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Coordenadas", Fmt.coords(f.lat, f.lon)))
                            snack("Coordenadas copiadas")
                        }
                        3 -> MaterialAlertDialogBuilder(this@MainActivity)
                            .setTitle("¿Eliminar \"${f.name}\"?")
                            .setPositiveButton("Eliminar") { _, _ ->
                                favorites.remove(f)
                                storage.saveFavorites(favorites)
                                refresh()
                            }
                            .setNegativeButton("Cancelar", null)
                            .show()
                    }
                    true
                }
                pm.show()
            }

            override fun onStartDrag(holder: RecyclerView.ViewHolder) {
                helper.startDrag(holder)
            }
        })
        v.favList.layoutManager = LinearLayoutManager(this)
        v.favList.adapter = adapter
        helper = ItemTouchHelper(reorderCallback(
            list = { favorites },
            adapter = { adapter },
            onStart = {},
            onDone = {
                storage.saveFavorites(favorites)
                refreshQuickFavorites()
            }
        ))
        helper.attachToRecyclerView(v.favList)

        v.btnFavSort.setOnClickListener { anchor ->
            val pm = PopupMenu(this, anchor)
            pm.menu.add(0, 1, 0, "Nombre (A–Z)")
            pm.menu.add(0, 2, 1, "Recientes")
            pm.menu.add(0, 3, 2, "Más cercanos")
            pm.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> favorites.sortBy { it.name.lowercase() }
                    2 -> favorites.sortByDescending { it.createdAt }
                    3 -> {
                        val ref = selected ?: LatLon(map.mapCenter.latitude, map.mapCenter.longitude)
                        favorites.sortBy { GeoMath.distance(ref.lat, ref.lon, it.lat, it.lon) }
                    }
                }
                storage.saveFavorites(favorites)
                refresh()
                true
            }
            pm.show()
        }
        v.btnFavAdd.setOnClickListener {
            val sel = selected
            if (sel == null) snack("Primero elige un punto en el mapa")
            else showFavoriteDialog(null, sel) { refresh() }
        }
        refresh()
        dialog.behavior.peekHeight = (resources.displayMetrics.heightPixels * 0.6).roundToInt()
        dialog.show()
    }

    private fun showFavoriteDialog(existing: Favorite?, at: LatLon?, onDone: (() -> Unit)?) {
        val v = DialogFavoriteBinding.inflate(layoutInflater)
        val lat = existing?.lat ?: at?.lat ?: return
        val lon = existing?.lon ?: at?.lon ?: return
        val suggested = existing?.name ?: selectedAddress.substringBefore(",").trim().take(40)
        v.favNameInput.setText(suggested)
        v.favLatInput.setText(Fmt.coord(lat))
        v.favLonInput.setText(Fmt.coord(lon))
        MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) "Guardar lugar" else "Editar lugar")
            .setView(v.root)
            .setPositiveButton("Guardar") { _, _ ->
                val name = v.favNameInput.text?.toString()?.trim().orEmpty().ifEmpty { "Lugar guardado" }
                val la = v.favLatInput.text?.toString()?.replace(',', '.')?.trim()?.toDoubleOrNull()
                val lo = v.favLonInput.text?.toString()?.replace(',', '.')?.trim()?.toDoubleOrNull()
                if (la == null || lo == null || la !in -90.0..90.0 || lo !in -180.0..180.0) {
                    snack("Coordenadas no válidas")
                    return@setPositiveButton
                }
                if (existing == null) {
                    val sameAsSelection = at != null && GeoMath.distance(at.lat, at.lon, la, lo) < 1.0
                    favorites.add(
                        0, Favorite(
                            id = System.currentTimeMillis(), name = name, lat = la, lon = lo,
                            address = if (sameAsSelection) selectedAddress else "",
                            createdAt = System.currentTimeMillis()
                        )
                    )
                    snack("Guardado: $name")
                } else {
                    if (GeoMath.distance(existing.lat, existing.lon, la, lo) > 1.0) existing.address = ""
                    existing.name = name
                    existing.lat = la
                    existing.lon = lo
                }
                storage.saveFavorites(favorites)
                refreshQuickFavorites()
                onDone?.invoke()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun <T> reorderCallback(
        list: () -> MutableList<T>,
        adapter: () -> RecyclerView.Adapter<*>,
        onStart: () -> Unit,
        onDone: () -> Unit
    ) = object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        private var moved = false

        override fun isLongPressDragEnabled() = false

        override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            val from = vh.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            val l = list()
            if (from < 0 || to < 0 || from >= l.size || to >= l.size) return false
            Collections.swap(l, from, to)
            adapter().notifyItemMoved(from, to)
            moved = true
            return true
        }

        override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}

        override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(vh, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) onStart()
        }

        @SuppressLint("NotifyDataSetChanged")
        override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
            super.clearView(rv, vh)
            if (moved) {
                moved = false
                adapter().notifyDataSetChanged()
                onDone()
            }
        }
    }

    // ================================================================ dialogs

    private fun showCoordinatesDialog() {
        val v = DialogCoordsBinding.inflate(layoutInflater)
        val ref = selected ?: LatLon(map.mapCenter.latitude, map.mapCenter.longitude)
        v.coordLat.setText(Fmt.coord(ref.lat))
        v.coordLon.setText(Fmt.coord(ref.lon))
        MaterialAlertDialogBuilder(this)
            .setTitle("Coordenadas")
            .setView(v.root)
            .setPositiveButton("Ir") { _, _ ->
                val latText = v.coordLat.text?.toString()?.trim().orEmpty()
                val lonText = v.coordLon.text?.toString()?.trim().orEmpty()
                val ll = Geocoding.parseCoordinates(latText)
                    ?: Geocoding.parseCoordinates("${latText.replace(',', '.')}, ${lonText.replace(',', '.')}")
                if (ll == null) snack("Coordenadas no válidas")
                else {
                    settingsDialog?.dismiss()
                    if (cfg.mode.usesWaypoints) changeMode(MovementMode.STATIC, hint = false)
                    selectLocation(ll, moveCamera = true, address = null)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showMapTypeDialog() {
        val d = BottomSheetDialog(this)
        val v = DialogMapTypeBinding.inflate(layoutInflater)
        d.setContentView(v.root)
        val cards: Map<MapStyle, MaterialCardView> = mapOf(
            MapStyle.DARK to v.optDark,
            MapStyle.NORMAL to v.optNormal,
            MapStyle.SATELLITE to v.optSatellite,
            MapStyle.TERRAIN to v.optTerrain,
            MapStyle.HYBRID to v.optHybrid,
            MapStyle.OSM to v.optOsm
        )
        val line = ContextCompat.getColor(this, R.color.glass_edge)
        cards.forEach { (style, card) ->
            val sel = style == mapStyle
            card.strokeWidth = if (sel) dpi(2f) else dpi(1f)
            card.setStrokeColor(if (sel) Color.WHITE else line)
            card.setOnClickListener {
                mapStyle = style
                storage.mapStyle = style
                applyMapStyle(style)
                d.dismiss()
            }
        }
        d.show()
    }

    private fun applyMapStyle(style: MapStyle) {
        labelOverlays.forEach {
            map.overlays.remove(it)
            it.onDetach(map)
        }
        labelOverlays.clear()
        val src = MapStyles.base(style)
        map.setTileSource(src)
        // Each tile service has its own deepest zoom; beyond it the map would stay blank.
        val maxZoom = src.maximumZoomLevel + 0.9
        map.setMaxZoomLevel(maxZoom)
        if (map.zoomLevelDouble > maxZoom) map.controller.setZoom(maxZoom)
        MapStyles.labelSources(style).forEachIndexed { i, src ->
            val ov = MapStyles.labelsOverlay(this, src, map)
            labelOverlays.add(ov)
            map.overlays.add(i, ov)
        }
        map.invalidate()
    }

    private fun showMockSetupDialog() {
        val devEnabled = Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        val msg = if (devEnabled) {
            "1. Abre Opciones de desarrollador.\n" +
                    "2. \"Seleccionar app de ubicación simulada\".\n" +
                    "3. Elige GPS Ultra y vuelve.\n\nArrancará sola al volver."
        } else {
            "1. Ajustes › Acerca del teléfono.\n" +
                    "2. Toca 7 veces \"Número de compilación\".\n" +
                    "3. Opciones de desarrollador › \"Seleccionar app de ubicación simulada\" › GPS Ultra."
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Activa la ubicación simulada")
            .setMessage(msg)
            .setPositiveButton("Abrir ajustes") { _, _ ->
                pendingStart = true
                openSettings(if (devEnabled) Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS else Settings.ACTION_DEVICE_INFO_SETTINGS)
            }
            .setNeutralButton("Intentar igual") { _, _ -> doStart() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showFusedWarning() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Aviso de compatibilidad")
            .setMessage(
                "Google Play Services no aceptó la ubicación simulada: algunas apps (como Google Maps) " +
                        "podrían seguir viendo tu ubicación real.\n\nAdemás, las apps pueden detectar ubicaciones simuladas y algunas las rechazan."
            )
            .setPositiveButton("Entendido", null)
            .show()
    }

    private fun openSettings(action: String) {
        try {
            startActivity(Intent(action))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Exception) {
            }
        }
    }

    private fun showPermissionRationale() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Permiso de ubicación")
            .setMessage("Android lo exige para mantener la simulación activa en segundo plano.")
            .setPositiveButton("Abrir ajustes") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ================================================================ device location (blue dot)

    @SuppressLint("MissingPermission")
    private fun startDeviceUpdates() {
        if (deviceUpdatesOn || !hasLocationPermission()) return
        if (SimulationState.snapshot.status == SimulationState.Status.IDLE) clearStaleMock()
        deviceUpdatesOn = true
        // Android's own providers: GPS, network and (Android 12+) fused. No Play Services needed.
        val m = lm ?: (getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager).also { lm = it }
        for (p in liveProviders()) {
            try {
                if (m.isProviderEnabled(p)) m.requestLocationUpdates(p, 1000L, 0f, lmListener, Looper.getMainLooper())
            } catch (_: Exception) {
            }
        }
        if (deviceFix == null) bestLastKnown()?.let { onDeviceFix(it) }
    }

    private fun stopDeviceUpdates() {
        if (!deviceUpdatesOn) return
        try { lm?.removeUpdates(lmListener) } catch (_: Exception) { }
        deviceUpdatesOn = false
    }

    /** If the app was killed mid-simulation, Android may still be in mock mode: switch it off. */
    @SuppressLint("MissingPermission")
    private fun clearStaleMock() {
        if (!MockLocationProvider.isMockAppAllowed(this)) return
        try { LocationServices.getFusedLocationProviderClient(this).setMockMode(false) } catch (_: Exception) { }
        val m = getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        val names = mutableListOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= 31) names.add(android.location.LocationManager.FUSED_PROVIDER)
        for (p in names) try { m.removeTestProvider(p) } catch (_: Exception) { }
    }

    private fun liveProviders(): List<String> {
        val l = mutableListOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= 31) l.add(android.location.LocationManager.FUSED_PROVIDER)
        return l
    }

    @SuppressLint("MissingPermission")
    private fun bestLastKnown(): Location? {
        val m = getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        return listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER, android.location.LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { p -> runCatching { m.getLastKnownLocation(p) }.getOrNull() }
            .filter { !isMockFix(it) }
            .maxByOrNull { it.time }
    }

    private fun isMockFix(l: Location): Boolean =
        if (Build.VERSION.SDK_INT >= 31) l.isMock else @Suppress("DEPRECATION") l.isFromMockProvider

    private fun onDeviceFix(l: Location, force: Boolean = false) {
        // While simulating, Android hands back our own simulated fixes: never show those as "real".
        if (!force && (isMockFix(l) || SimulationState.snapshot.status != SimulationState.Status.IDLE)) {
            if (SimulationState.snapshot.status != SimulationState.Status.IDLE) deviceOverlay.position = null
            map.invalidate()
            return
        }
        // Keep the most accurate recent fix (GPS and network both report).
        val prev = deviceFix
        if (!force && prev != null && l.time - prev.time < 3000 && l.accuracy > prev.accuracy * 1.5f) return
        deviceFix = l
        deviceOverlay.position = LatLon(l.latitude, l.longitude)
        deviceOverlay.accuracyM = if (l.hasAccuracy()) l.accuracy else 0f
        if (centerOnNextFix) {
            centerOnNextFix = false
            b.root.removeCallbacks(locateTimeout)
            map.controller.animateTo(GeoPoint(l.latitude, l.longitude), max(map.zoomLevelDouble, 16.5).coerceAtMost(map.maxZoomLevel), 700L)
        }
        map.invalidate()
    }

    private fun onMyLocation() {
        val st = SimulationState.snapshot
        if (st.status != SimulationState.Status.IDLE && st.hasPosition) {
            followSim = true
            map.controller.animateTo(GeoPoint(st.lat, st.lon), max(map.zoomLevelDouble, 16.0).coerceAtMost(map.maxZoomLevel), 600L)
            snack("Siguiendo la posición simulada")
            return
        }
        if (!hasLocationPermission()) {
            centerOnNextFix = true
            permissionLauncher.launch(permissionsToRequest())
            return
        }
        val m = getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        if (!androidx.core.location.LocationManagerCompat.isLocationEnabled(m)) {
            snack("Activa la ubicación del teléfono")
            openSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            return
        }
        stopDeviceUpdates()
        startDeviceUpdates()
        val fix = deviceFix
        if (fix != null && System.currentTimeMillis() - fix.time < 30_000) {
            map.controller.animateTo(GeoPoint(fix.latitude, fix.longitude), max(map.zoomLevelDouble, 16.5).coerceAtMost(map.maxZoomLevel), 600L)
        } else {
            centerOnNextFix = true
            bestLastKnown()?.let { last ->
                // Jump to the last known spot right away; the live fix refines it.
                deviceOverlay.position = LatLon(last.latitude, last.longitude)
                deviceOverlay.accuracyM = last.accuracy
                map.controller.animateTo(GeoPoint(last.latitude, last.longitude), max(map.zoomLevelDouble, 15.5).coerceAtMost(map.maxZoomLevel), 600L)
            }
            b.root.removeCallbacks(locateTimeout)
            b.root.postDelayed(locateTimeout, 12_000)
        }
    }

    // ================================================================ simulation control

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun permissionsToRequest(): Array<String> {
        val l = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS)
        return l.toTypedArray()
    }

    private fun validationError(): String? = when {
        cfg.mode.usesCenter && !cfg.hasCenter -> "Primero toca el mapa para elegir un punto"
        cfg.mode.usesWaypoints && currentPoints().size < 2 -> "Añade al menos 2 puntos tocando el mapa"
        else -> null
    }

    private fun tryStart() {
        setDrawing(false)
        validationError()?.let { return snack(it) }
        if (!hasLocationPermission()) {
            pendingStartAfterPermission = true
            permissionLauncher.launch(permissionsToRequest())
            return
        }
        if (!MockLocationProvider.isMockAppAllowed(this)) {
            showMockSetupDialog()
            return
        }
        doStart()
    }

    private fun doStart() {
        storage.saveConfig(cfg)
        storage.selectedAddress = selectedAddress
        configDirty = false
        SimulationService.start(this)
        updateApplyButton()
        deviceOverlay.position = null
        if (cfg.mode != MovementMode.STATIC) followSim = true
    }

    private fun onSimState(st: SimulationState.Snapshot) {
        st.error?.let { err ->
            SimulationState.clearError()
            if (err.type == SimulationState.ErrorType.MOCK_NOT_ALLOWED) showMockSetupDialog()
            else MaterialAlertDialogBuilder(this).setTitle("No se pudo iniciar").setMessage(err.message)
                .setPositiveButton("Aceptar", null).show()
        }

        val running = st.status != SimulationState.Status.IDLE
        val uiKey = "${st.status}|${st.mode}|${cfg.mode}"
        if (uiKey != lastUiKey) {
            lastUiKey = uiKey
            val dotColor = when (st.status) {
                SimulationState.Status.IDLE -> R.color.idle
                SimulationState.Status.RUNNING -> R.color.success
                SimulationState.Status.PAUSED -> R.color.warning
                SimulationState.Status.FINISHED -> R.color.text
            }
            b.statusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, dotColor))
            setPulsing(st.status == SimulationState.Status.RUNNING)
            b.statusTitle.text = when (st.status) {
                SimulationState.Status.IDLE -> "Detenido · ${cfg.mode.label}"
                SimulationState.Status.RUNNING -> "Simulando · ${st.mode.label}"
                SimulationState.Status.PAUSED -> "En pausa · ${st.mode.label}"
                SimulationState.Status.FINISHED -> "Ruta completada"
            }
            b.btnStartStop.text = if (running) "Detener" else "Iniciar"
            b.btnStartStop.setIconResource(if (running) R.drawable.ic_stop else R.drawable.ic_play)
            val canPause = running && st.mode != MovementMode.STATIC && st.status != SimulationState.Status.FINISHED
            b.btnPause.isVisible = canPause
            b.btnPause.setIconResource(if (st.status == SimulationState.Status.PAUSED) R.drawable.ic_play else R.drawable.ic_pause)
            b.btnPause.contentDescription = if (st.status == SimulationState.Status.PAUSED) "Reanudar" else "Pausar"
            if (!running) {
                fusedWarned = false
                startDeviceUpdates()
            }
        }
        val meta = when {
            !running -> ""
            st.status == SimulationState.Status.FINISHED -> Fmt.distance(st.distanceM)
            st.mode == MovementMode.STATIC -> "Activo"
            st.pausedAtPoint -> "Pausa · ${Fmt.distance(st.distanceM)}"
            else -> "${Fmt.speed(st.speedMps)} · ${Fmt.distance(st.distanceM)}"
        }
        setIfChanged(b.statusMeta, meta)
        if (running && st.fusedOk == false && !fusedWarned) {
            fusedWarned = true
            showFusedWarning()
        }

        if (!running) configDirty = false
        updateApplyButton()

        if (running && st.hasPosition) {
            simOverlay.position = LatLon(st.lat, st.lon)
            simOverlay.bearing = st.bearing.toFloat()
            simOverlay.moving = st.speedMps > 0.2
            trailOverlay.points = SimulationState.trail
            deviceOverlay.position = null
            if (followSim) map.controller.animateTo(GeoPoint(st.lat, st.lon))
        } else {
            simOverlay.position = null
            trailOverlay.points = emptyList()
            if (!running) followSim = false
        }
        map.invalidate()
    }

    private var pulse: android.animation.ObjectAnimator? = null

    /** Gentle breathing of the status dot while simulating (alpha only: GPU-cheap). */
    private fun setPulsing(on: Boolean) {
        if (on && pulse == null) {
            pulse = android.animation.ObjectAnimator.ofFloat(b.statusDot, View.ALPHA, 1f, 0.3f).apply {
                duration = 900
                repeatMode = android.animation.ValueAnimator.REVERSE
                repeatCount = android.animation.ValueAnimator.INFINITE
                start()
            }
        } else if (!on) {
            pulse?.cancel()
            pulse = null
            b.statusDot.alpha = 1f
        }
    }

    private fun setIfChanged(tv: TextView, text: String) {
        if (tv.text?.toString() != text) tv.text = text
    }

    private val hideHint = Runnable {
        b.hintPill.animate().alpha(0f).setDuration(220).withEndAction { b.hintPill.visibility = View.GONE }.start()
    }

    /** Discreet message under the search bar: semi-transparent, closes itself or on tap. */
    private fun snack(msg: String) {
        val p = b.hintPill
        p.removeCallbacks(hideHint)
        p.text = msg
        p.setOnClickListener { hideHint.run() }
        if (p.visibility != View.VISIBLE) {
            p.alpha = 0f
            p.visibility = View.VISIBLE
        }
        p.animate().alpha(1f).setDuration(180).start()
        p.postDelayed(hideHint, 2200)
    }

    companion object {
        private val SPEEDS = listOf("Caminar" to 5, "Correr" to 10, "Bici" to 18, "Auto" to 50)
        private val LOOPS = listOf("Ida" to RouteLoop.ONE_WAY, "Ida y vuelta" to RouteLoop.ROUND_TRIP, "Circuito" to RouteLoop.LOOP)
    }
}
