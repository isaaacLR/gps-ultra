package com.gpsultra.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.PopupMenu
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
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.gpsultra.app.R
import com.gpsultra.app.data.Storage
import com.gpsultra.app.databinding.ActivityMainBinding
import com.gpsultra.app.databinding.DialogAdvancedBinding
import com.gpsultra.app.databinding.DialogCoordsBinding
import com.gpsultra.app.databinding.DialogFavoriteBinding
import com.gpsultra.app.databinding.DialogFavoritesBinding
import com.gpsultra.app.databinding.DialogMapTypeBinding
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
    private lateinit var sheetBehavior: BottomSheetBehavior<View>

    private var mapStyle = MapStyle.NORMAL
    private val labelOverlays = mutableListOf<TilesOverlay>()
    private lateinit var eventsOverlay: MapEventsOverlay
    private lateinit var areaOverlay: CircleOverlay
    private lateinit var planOverlay: PathOverlay
    private lateinit var trailOverlay: PathOverlay
    private lateinit var simOverlay: SimPositionOverlay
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
    private var bottomInset = 0
    private val undoStack = ArrayDeque<List<Waypoint>>()

    private lateinit var wpAdapter: WaypointAdapter
    private lateinit var wpTouchHelper: ItemTouchHelper
    private lateinit var searchAdapter: SearchAdapter
    private var favorites = mutableListOf<Favorite>()

    private val stateListener: (SimulationState.Snapshot) -> Unit = { onSimState(it) }

    private val selected: LatLon?
        get() = if (cfg.hasCenter) LatLon(cfg.centerLat, cfg.centerLon) else null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasLocationPermission()) {
                if (pendingStartAfterPermission) {
                    pendingStartAfterPermission = false
                    tryStart()
                } else {
                    centerOnDevice(quiet = true)
                }
            } else if (pendingStartAfterPermission) {
                pendingStartAfterPermission = false
                showPermissionRationale()
            }
        }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        storage = Storage(this)
        cfg = storage.loadConfig()
        favorites = storage.loadFavorites()
        mapStyle = storage.mapStyle
        selectedAddress = storage.selectedAddress

        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }

        setupMap()
        setupSheet()
        setupInsets()
        setupSearch()
        setupFabs()
        setupBackHandling()
        bindConfigToUi()
        refreshQuickFavorites()
        updateSelectionUi()
        refreshOverlays()

        if (!storage.onboarded) {
            storage.onboarded = true
            if (!hasLocationPermission()) permissionLauncher.launch(permissionsToRequest())
            else centerOnDevice(quiet = true)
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
        if (pendingStart && MockLocationProvider.isMockAppAllowed(this)) {
            pendingStart = false
            tryStart()
        }
    }

    override fun onPause() {
        val c = map.mapCenter
        storage.saveCamera(c.latitude, c.longitude, map.zoomLevelDouble)
        map.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        map.onDetach()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ setup

    private fun dp(v: Float) = v * resources.displayMetrics.density
    private fun dpi(v: Float) = dp(v).roundToInt()

    private fun setupMap() {
        map = b.map
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        map.setTilesScaledToDpi(true)
        map.setMinZoomLevel(3.0)
        map.setMaxZoomLevel(21.0)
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
                onMapTap(p)
                return true
            }

            override fun longPressHelper(p: GeoPoint): Boolean {
                onMapLongPress(p)
                return true
            }
        })
        areaOverlay = CircleOverlay(density)
        planOverlay = PathOverlay(Color.rgb(37, 99, 235), 5f * density, dashed = false)
        trailOverlay = PathOverlay(Color.rgb(14, 159, 142), 4f * density, dashed = true)
        simOverlay = SimPositionOverlay(density)
        drawOverlay = DrawOverlay(density) { ev -> handleDrawTouch(ev) }

        map.overlays.add(eventsOverlay)
        map.overlays.add(areaOverlay)
        map.overlays.add(planOverlay)
        map.overlays.add(trailOverlay)
        map.overlays.add(simOverlay)
        map.overlays.add(drawOverlay)
        applyMapStyle(mapStyle)
    }

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            b.topBar.updatePadding(
                left = bars.left + dpi(12f),
                top = bars.top + dpi(10f),
                right = bars.right + dpi(12f)
            )
            b.sheetContent.updatePadding(bottom = bars.bottom + dpi(16f))
            bottomInset = bars.bottom
            sheetBehavior.peekHeight = dpi(PEEK_DP) + bars.bottom
            insets
        }
    }

    private fun setupSheet() {
        sheetBehavior = BottomSheetBehavior.from(b.sheet)
        sheetBehavior.peekHeight = dpi(PEEK_DP)
        sheetBehavior.isHideable = false
        sheetBehavior.state = BottomSheetBehavior.STATE_COLLAPSED

        b.btnStartStop.setOnClickListener {
            if (SimulationState.snapshot.status != SimulationState.Status.IDLE) SimulationService.stop(this) else tryStart()
        }
        b.btnPause.setOnClickListener {
            if (SimulationState.snapshot.status == SimulationState.Status.PAUSED) SimulationService.resume(this)
            else SimulationService.pause(this)
        }
        b.btnApply.setOnClickListener { tryStart() }

        b.btnSaveFav.setOnClickListener {
            val s = selected
            if (s == null) snack("Primero selecciona una ubicación en el mapa") else showFavoriteDialog(null, s, null)
        }
        b.btnEditCoords.setOnClickListener { showCoordinatesDialog() }
        b.btnCopy.setOnClickListener {
            val s = selected ?: return@setOnClickListener snack("No hay ubicación seleccionada")
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Coordenadas", Fmt.coords(s.lat, s.lon)))
            snack("Coordenadas copiadas")
        }
        b.btnAddToRoute.setOnClickListener {
            val s = selected ?: return@setOnClickListener snack("Primero selecciona una ubicación")
            pushUndo()
            currentPoints().add(Waypoint(s.lat, s.lon, defaultPause()))
            onPointsChanged()
            snack("Añadido como punto ${currentPoints().size}")
        }

        // Mode
        b.modeChips.setOnCheckedStateChangeListener { _, ids ->
            if (bindingUi) return@setOnCheckedStateChangeListener
            val m = ids.firstOrNull()?.let { modeForChip(it) } ?: return@setOnCheckedStateChangeListener
            if (m != cfg.mode) {
                setDrawing(false)
                cfg.mode = m
                undoStack.clear()
                saveCfg(true)
                updateModeUi()
                refreshWaypointList()
                refreshOverlays()
            }
        }

        // Radius
        b.radiusSlider.setLabelFormatter { v -> Fmt.radius(sliderToRadius(v)) }
        b.radiusSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            cfg.radiusM = sliderToRadius(value)
            updateRadiusLabel()
            saveCfg(true)
            refreshOverlays()
        }
        b.switchClockwise.setOnCheckedChangeListener { _, checked ->
            if (bindingUi) return@setOnCheckedChangeListener
            cfg.clockwise = checked
            saveCfg(true)
        }

        // Waypoints
        wpAdapter = WaypointAdapter({ currentPoints() }, { cfg.mode == MovementMode.POINT_TO_POINT },
            object : WaypointAdapter.Callbacks {
                override fun onWaypointClick(position: Int) {
                    val w = currentPoints().getOrNull(position) ?: return
                    map.controller.animateTo(GeoPoint(w.lat, w.lon))
                    showWaypointDialog(position)
                }

                override fun onWaypointDelete(position: Int) {
                    val list = currentPoints()
                    if (position !in list.indices) return
                    pushUndo()
                    list.removeAt(position)
                    onPointsChanged()
                }

                override fun onWaypointStartDrag(holder: RecyclerView.ViewHolder) {
                    wpTouchHelper.startDrag(holder)
                }
            })
        b.waypointList.layoutManager = LinearLayoutManager(this)
        b.waypointList.adapter = wpAdapter
        wpTouchHelper = ItemTouchHelper(reorderCallback(
            list = { currentPoints() },
            adapter = { wpAdapter },
            onStart = { pushUndo() },
            onDone = { onPointsChanged() }
        ))
        wpTouchHelper.attachToRecyclerView(b.waypointList)

        b.btnDraw.setOnClickListener { setDrawing(!drawing) }
        b.btnUndo.setOnClickListener { undo() }
        b.btnReverse.setOnClickListener {
            if (currentPoints().size < 2) return@setOnClickListener
            pushUndo()
            currentPoints().reverse()
            onPointsChanged()
        }
        b.btnClearPts.setOnClickListener {
            if (currentPoints().isEmpty()) return@setOnClickListener
            MaterialAlertDialogBuilder(this)
                .setTitle("¿Borrar todos los puntos?")
                .setMessage("Podrás recuperarlos con Deshacer.")
                .setPositiveButton("Borrar") { _, _ ->
                    pushUndo()
                    currentPoints().clear()
                    onPointsChanged()
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
        b.loopToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || bindingUi) return@addOnButtonCheckedListener
            cfg.routeLoop = when (checkedId) {
                R.id.btnRoundTrip -> RouteLoop.ROUND_TRIP
                R.id.btnLoop -> RouteLoop.LOOP
                else -> RouteLoop.ONE_WAY
            }
            b.switchRepeat.isVisible = cfg.routeLoop != RouteLoop.ONE_WAY
            saveCfg(true)
            updateWaypointHeader()
            refreshOverlays()
        }
        b.switchRepeat.setOnCheckedChangeListener { _, checked ->
            if (bindingUi) return@setOnCheckedChangeListener
            cfg.repeat = checked
            saveCfg(true)
        }
        b.p2pPauseSlider.setLabelFormatter { v -> Fmt.duration(v.toDouble()) }
        b.p2pPauseSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            cfg.p2pPauseSec = value.roundToInt()
            updateP2pLabel()
            saveCfg(true)
        }

        // Speed
        b.speedChips.setOnCheckedStateChangeListener { _, ids ->
            if (bindingUi) return@setOnCheckedStateChangeListener
            val v = ids.firstOrNull()?.let { SPEED_PRESETS[it] } ?: return@setOnCheckedStateChangeListener
            cfg.speedKmh = v.toDouble()
            b.speedSlider.setSafe(v.toFloat())
            updateSpeedLabel()
            updateWaypointHeader()
            saveCfg(true)
        }
        b.speedSlider.setLabelFormatter { v -> "${v.roundToInt()} km/h" }
        b.speedSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            cfg.speedKmh = value.toDouble()
            syncSpeedChips()
            updateSpeedLabel()
            updateWaypointHeader()
            saveCfg(true)
        }

        b.btnAdvanced.setOnClickListener { showAdvancedDialog() }
        b.btnHelp.setOnClickListener { showHelpDialog() }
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
        b.searchGo.setOnClickListener { runSearch() }
    }

    private fun setupFabs() {
        b.fabLayers.setOnClickListener { showMapTypeDialog() }
        b.fabFavorites.setOnClickListener { showFavoritesSheet() }
        b.fabDraw.setOnClickListener { setDrawing(!drawing) }
        b.fabMyLocation.setOnClickListener { onMyLocation() }
    }

    private fun setupBackHandling() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    drawing -> setDrawing(false)
                    b.searchResults.isVisible -> hideResults()
                    sheetBehavior.state == BottomSheetBehavior.STATE_EXPANDED ->
                        sheetBehavior.state = BottomSheetBehavior.STATE_COLLAPSED
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
    }

    // ------------------------------------------------------------------ config <-> UI

    private fun chipForMode(m: MovementMode) = when (m) {
        MovementMode.STATIC -> R.id.chipStatic
        MovementMode.RANDOM -> R.id.chipRandom
        MovementMode.ROUTE -> R.id.chipRoute
        MovementMode.CIRCULAR -> R.id.chipCircular
        MovementMode.POINT_TO_POINT -> R.id.chipP2P
    }

    private fun modeForChip(id: Int): MovementMode? = when (id) {
        R.id.chipStatic -> MovementMode.STATIC
        R.id.chipRandom -> MovementMode.RANDOM
        R.id.chipRoute -> MovementMode.ROUTE
        R.id.chipCircular -> MovementMode.CIRCULAR
        R.id.chipP2P -> MovementMode.POINT_TO_POINT
        else -> null
    }

    private fun bindConfigToUi() {
        bindingUi = true
        b.modeChips.check(chipForMode(cfg.mode))
        b.radiusSlider.setSafe(radiusToSlider(cfg.radiusM))
        b.switchClockwise.isChecked = cfg.clockwise
        b.loopToggle.check(
            when (cfg.routeLoop) {
                RouteLoop.ONE_WAY -> R.id.btnOneWay
                RouteLoop.ROUND_TRIP -> R.id.btnRoundTrip
                RouteLoop.LOOP -> R.id.btnLoop
            }
        )
        b.switchRepeat.isChecked = cfg.repeat
        b.switchRepeat.isVisible = cfg.routeLoop != RouteLoop.ONE_WAY
        b.p2pPauseSlider.setSafe(cfg.p2pPauseSec.toFloat())
        b.speedSlider.setSafe(cfg.speedKmh.toFloat())
        syncSpeedChips()
        bindingUi = false
        updateRadiusLabel()
        updateP2pLabel()
        updateSpeedLabel()
        updateModeUi()
        refreshWaypointList()
    }

    private fun updateModeUi() {
        val m = cfg.mode
        b.radiusPanel.isVisible = m == MovementMode.RANDOM || m == MovementMode.CIRCULAR
        b.switchClockwise.isVisible = m == MovementMode.CIRCULAR
        b.waypointPanel.isVisible = m.usesWaypoints
        b.p2pPausePanel.isVisible = m == MovementMode.POINT_TO_POINT
        b.speedPanel.isVisible = m != MovementMode.STATIC
        b.btnAddToRoute.isVisible = m.usesWaypoints
        b.fabDraw.isVisible = m.usesWaypoints
        b.modeHint.text = when (m) {
            MovementMode.STATIC -> "Permanece fijo en la ubicación seleccionada. Toca el mapa para elegir otro punto."
            MovementMode.RANDOM -> "Se desplaza de forma natural dentro del radio: curvas suaves, cambios de ritmo y pausas ocasionales. El centro es la ubicación seleccionada."
            MovementMode.ROUTE -> "Toca el mapa para añadir puntos (toca cerca de la línea para insertar uno intermedio) o pulsa Dibujar. Mantén presionado un punto para moverlo. Mantén presionado el mapa para seleccionar una ubicación."
            MovementMode.CIRCULAR -> "Recorre un circuito circular alrededor de la ubicación seleccionada."
            MovementMode.POINT_TO_POINT -> "Toca el mapa para añadir destinos. Se desplaza en línea recta de uno a otro y se detiene en cada destino."
        }
    }

    private fun updateRadiusLabel() {
        b.radiusLabel.text = "Radio: ${Fmt.radius(cfg.radiusM)}"
    }

    private fun updateP2pLabel() {
        b.p2pPauseLabel.text = "Pausa en cada destino: ${Fmt.duration(cfg.p2pPauseSec.toDouble())}"
    }

    private fun updateSpeedLabel() {
        val kmh = cfg.speedKmh.roundToInt()
        val kind = when {
            kmh <= 6 -> "caminando"
            kmh <= 12 -> "corriendo"
            kmh <= 25 -> "en bicicleta"
            else -> "en vehículo"
        }
        b.speedLabel.text = "Velocidad: $kmh km/h ($kind)"
    }

    private fun syncSpeedChips() {
        val was = bindingUi
        bindingUi = true
        val id = SPEED_PRESETS.entries.firstOrNull { it.value == cfg.speedKmh.roundToInt() }?.key
        if (id != null) b.speedChips.check(id) else b.speedChips.clearCheck()
        bindingUi = was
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

    private fun Slider.setSafe(v: Float) {
        val stepped = if (stepSize > 0f) ((v - valueFrom) / stepSize).roundToInt() * stepSize + valueFrom else v
        value = stepped.coerceIn(valueFrom, valueTo)
    }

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

    // ------------------------------------------------------------------ map interaction

    private fun onMapTap(p: GeoPoint) {
        hideKeyboard()
        if (b.searchResults.isVisible) {
            hideResults(); return
        }
        if (cfg.mode.usesWaypoints) addOrInsertWaypoint(p)
        else selectLocation(LatLon(p.latitude, p.longitude), moveCamera = false, address = null)
    }

    private fun onMapLongPress(p: GeoPoint) {
        selectLocation(LatLon(p.latitude, p.longitude), moveCamera = false, address = null)
        if (cfg.mode.usesWaypoints) snack("Ubicación seleccionada. Usa \"Añadir a ruta\" para incluirla.")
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
        updateSelectionUi()
        refreshOverlays()
        if (moveCamera) map.controller.animateTo(GeoPoint(ll.lat, ll.lon), max(map.zoomLevelDouble, 16.0), 800L)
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
                updateSelectionUi()
            }
        }
        updateSelectionUi()
    }

    private fun updateSelectionUi() {
        val s = selected
        if (s == null) {
            b.addressText.text = "Ninguna ubicación seleccionada"
            b.coordsText.text = "Toca el mapa o busca un lugar"
        } else {
            b.addressText.text = selectedAddress.ifBlank {
                if (resolvingAddress) "Buscando dirección…" else "Punto sin dirección (coordenadas)"
            }
            b.coordsText.text = Fmt.coords(s.lat, s.lon)
        }
    }

    private fun currentPoints(): MutableList<Waypoint> = cfg.pointsFor(cfg.mode)

    private fun defaultPause() = 0

    private fun addOrInsertWaypoint(p: GeoPoint) {
        val list = currentPoints()
        val idx = findInsertIndex(p)
        pushUndo()
        val w = Waypoint(p.latitude, p.longitude, defaultPause())
        if (idx >= 0) list.add(idx, w) else list.add(w)
        onPointsChanged()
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

    private fun pushUndo() {
        undoStack.addLast(currentPoints().map { it.copy() })
        while (undoStack.size > 60) undoStack.removeFirst()
        b.btnUndo.isEnabled = true
    }

    private fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        val list = currentPoints()
        list.clear()
        list.addAll(prev)
        onPointsChanged()
    }

    private fun onPointsChanged() {
        saveCfg(true)
        refreshWaypointList()
        refreshOverlays()
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun refreshWaypointList() {
        wpAdapter.notifyDataSetChanged()
        b.waypointEmpty.isVisible = currentPoints().isEmpty()
        b.btnUndo.isEnabled = undoStack.isNotEmpty()
        updateWaypointHeader()
    }

    private fun updateWaypointHeader() {
        val pts = currentPoints().map { it.toLatLon() }
        if (pts.isEmpty()) {
            b.waypointHeader.text = if (cfg.mode == MovementMode.POINT_TO_POINT) "Destinos" else "Puntos de la ruta"
            return
        }
        var len = GeoMath.pathLength(pts)
        when (cfg.routeLoop) {
            RouteLoop.ROUND_TRIP -> len *= 2
            RouteLoop.LOOP -> if (pts.size > 2) len += GeoMath.distance(pts.last(), pts.first())
            RouteLoop.ONE_WAY -> Unit
        }
        val secs = len / (cfg.speedKmh / 3.6).coerceAtLeast(0.1)
        val noun = if (cfg.mode == MovementMode.POINT_TO_POINT) "destinos" else "puntos"
        b.waypointHeader.text = "${pts.size} $noun · ${Fmt.distance(len)} · ≈${Fmt.duration(secs)}"
    }

    // ------------------------------------------------------------------ drawing

    private fun setDrawing(on: Boolean) {
        if (drawing == on) return
        drawing = on
        strokePx.clear()
        drawOverlay.stroke = emptyList()
        val tint = if (on) ContextCompat.getColor(this, R.color.primary) else ContextCompat.getColor(this, R.color.surface)
        b.fabDraw.backgroundTintList = ColorStateList.valueOf(tint)
        b.fabDraw.imageTintList = ColorStateList.valueOf(if (on) Color.WHITE else ContextCompat.getColor(this, R.color.on_surface_muted))
        b.btnDraw.text = if (on) "Terminar dibujo" else "Dibujar"
        if (on) {
            sheetBehavior.state = BottomSheetBehavior.STATE_COLLAPSED
            snack("Modo dibujo: arrastra el dedo sobre el mapa. Pulsa ✎ otra vez para terminar.")
        }
        map.invalidate()
    }

    private fun handleDrawTouch(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            if (followSim) followSim = false
            hideKeyboard()
        }
        if (!drawing) return false
        if (ev.pointerCount > 1) return false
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
                list.add(Waypoint(g.latitude, g.longitude, defaultPause()))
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
            val (s, e) = stack.removeLast()
            var maxD = 0f
            var idx = -1
            for (i in s + 1 until e) {
                val d = segmentDistance(pts[i].x, pts[i].y, pts[s].x, pts[s].y, pts[e].x, pts[e].y)
                if (d > maxD) {
                    maxD = d; idx = i
                }
            }
            if (idx >= 0 && maxD > tol) {
                keep[idx] = true
                stack.addLast(s to idx)
                stack.addLast(idx to e)
            }
        }
        return pts.filterIndexed { i, _ -> keep[i] }
    }

    // ------------------------------------------------------------------ overlays

    private fun refreshOverlays() {
        val s = selected
        areaOverlay.center = if (cfg.mode == MovementMode.RANDOM) s else null
        areaOverlay.radiusM = cfg.radiusM

        planOverlay.points = when (cfg.mode) {
            MovementMode.CIRCULAR -> s?.let {
                val c = EngineFactory.circlePoints(it, cfg.radiusM, cfg.clockwise)
                c + c.first()
            } ?: emptyList()
            MovementMode.ROUTE, MovementMode.POINT_TO_POINT -> {
                val pts = currentPoints().map { it.toLatLon() }
                if (cfg.routeLoop == RouteLoop.LOOP && pts.size > 2) pts + pts.first() else pts
            }
            else -> emptyList()
        }

        // Rebuild markers keeping the z-order: markers, then simulated position, then draw layer.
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
        if (s != null) {
            val m = selectedMarker ?: makeSelectedMarker().also { selectedMarker = it }
            m.position = GeoPoint(s.lat, s.lon)
            map.overlays.add(m)
        }
        map.overlays.add(simOverlay)
        map.overlays.add(drawOverlay)
        map.invalidate()
    }

    private fun makeSelectedMarker(): Marker {
        val m = Marker(map)
        m.icon = ContextCompat.getDrawable(this, R.drawable.ic_pin)
        m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        m.isDraggable = true
        m.setOnMarkerClickListener { _, _ ->
            sheetBehavior.state = BottomSheetBehavior.STATE_EXPANDED
            true
        }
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
        m.icon = numberIcon(i + 1, WaypointAdapter.roleColor(i, n), !cfg.mode.let { it == MovementMode.POINT_TO_POINT } && w.pauseSec > 0)
        m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        m.isDraggable = true
        m.setOnMarkerClickListener { _, _ ->
            showWaypointDialog(i)
            true
        }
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

    private fun numberIcon(n: Int, color: Int, hasPause: Boolean): Drawable {
        val key = "$n-$color-$hasPause"
        iconCache[key]?.let { return it }
        val size = dpi(30f)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = size / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.WHITE
        c.drawCircle(r, r, r, paint)
        paint.color = color
        c.drawCircle(r, r, r - dp(2.5f), paint)
        if (hasPause) {
            paint.color = Color.rgb(245, 158, 11)
            c.drawCircle(size - dp(5f), dp(5f), dp(4.5f), paint)
        }
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = dp(if (n < 100) 12.5f else 10f)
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
            .setNeutralButton("Eliminar") { _, _ ->
                if (index in list.indices) {
                    pushUndo()
                    list.removeAt(index)
                    onPointsChanged()
                }
            }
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
            builder.setMessage(
                Fmt.coords(w.lat, w.lon) +
                        "\n\nLa pausa en cada destino se ajusta en el panel. Mantén presionado el punto en el mapa para moverlo."
            )
        }
        builder.show()
    }

    // ------------------------------------------------------------------ search

    private fun runSearch() {
        val q = b.searchInput.text?.toString()?.trim().orEmpty()
        if (q.isEmpty()) return
        hideKeyboard()
        Geocoding.parseCoordinates(q)?.let { ll ->
            hideResults()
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
                list == null -> snack("No se pudo buscar. Revisa tu conexión a internet.")
                list.isEmpty() -> {
                    hideResults(); snack("Sin resultados para \"$q\"")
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
        selectLocation(LatLon(p.lat, p.lon), moveCamera = true, address = p.full)
    }

    private fun hideResults() {
        b.searchResults.isVisible = false
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(b.searchInput.windowToken, 0)
    }

    // ------------------------------------------------------------------ favourites

    private fun refreshQuickFavorites() {
        val g = b.quickFavGroup
        g.removeAllViews()
        favorites.take(15).forEach { f ->
            val c = Chip(this)
            c.text = f.name
            c.isCheckable = false
            c.chipIcon = ContextCompat.getDrawable(this, R.drawable.ic_star)
            c.chipIconTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.star))
            c.isChipIconVisible = true
            c.chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.surface))
            c.chipStrokeWidth = 0f
            c.elevation = dp(3f)
            c.setOnClickListener { openFavorite(f) }
            c.setOnLongClickListener {
                simulateFavorite(f); true
            }
            g.addView(c)
        }
        b.quickFavScroll.isVisible = favorites.isNotEmpty()
    }

    private fun openFavorite(f: Favorite) {
        selectLocation(LatLon(f.lat, f.lon), moveCamera = true, address = f.address.ifBlank { f.name })
    }

    private fun simulateFavorite(f: Favorite) {
        openFavorite(f)
        if (!cfg.mode.usesCenter) {
            cfg.mode = MovementMode.STATIC
            saveCfg(true)
            bindConfigToUi()
            refreshOverlays()
        }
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
                dialog.dismiss()
                openFavorite(f)
            }

            override fun onSimulate(f: Favorite) {
                dialog.dismiss()
                simulateFavorite(f)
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
            pm.menu.add(0, 2, 1, "Más recientes primero")
            pm.menu.add(0, 3, 2, "Más cercanas a la selección")
            pm.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> favorites.sortBy { it.name.lowercase() }
                    2 -> favorites.sortByDescending { it.createdAt }
                    3 -> {
                        val s = selected ?: LatLon(map.mapCenter.latitude, map.mapCenter.longitude)
                        favorites.sortBy { GeoMath.distance(s.lat, s.lon, it.lat, it.lon) }
                    }
                }
                storage.saveFavorites(favorites)
                refresh()
                true
            }
            pm.show()
        }
        v.btnFavAdd.setOnClickListener {
            val s = selected
            if (s == null) snack("Primero selecciona una ubicación en el mapa")
            else showFavoriteDialog(null, s) { refresh() }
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
            .setTitle(if (existing == null) "Guardar ubicación" else "Editar ubicación")
            .setView(v.root)
            .setPositiveButton("Guardar") { _, _ ->
                val name = v.favNameInput.text?.toString()?.trim().orEmpty().ifEmpty { "Ubicación guardada" }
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
                    snack("\"$name\" guardada en favoritos")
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

    // ------------------------------------------------------------------ dialogs

    private fun showCoordinatesDialog() {
        val v = DialogCoordsBinding.inflate(layoutInflater)
        val s = selected ?: LatLon(map.mapCenter.latitude, map.mapCenter.longitude)
        v.coordLat.setText(Fmt.coord(s.lat))
        v.coordLon.setText(Fmt.coord(s.lon))
        MaterialAlertDialogBuilder(this)
            .setTitle("Introducir coordenadas")
            .setView(v.root)
            .setPositiveButton("Ir") { _, _ ->
                val latText = v.coordLat.text?.toString()?.trim().orEmpty()
                val lonText = v.coordLon.text?.toString()?.trim().orEmpty()
                val ll = Geocoding.parseCoordinates(latText)
                    ?: Geocoding.parseCoordinates("${latText.replace(',', '.')}, ${lonText.replace(',', '.')}")
                if (ll == null) snack("Coordenadas no válidas. Ejemplo: 13.692900, -89.218200")
                else selectLocation(ll, moveCamera = true, address = null)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showMapTypeDialog() {
        val d = BottomSheetDialog(this)
        val v = DialogMapTypeBinding.inflate(layoutInflater)
        d.setContentView(v.root)
        val cards: Map<MapStyle, MaterialCardView> = mapOf(
            MapStyle.NORMAL to v.optNormal,
            MapStyle.SATELLITE to v.optSatellite,
            MapStyle.TERRAIN to v.optTerrain,
            MapStyle.HYBRID to v.optHybrid,
            MapStyle.OSM to v.optOsm
        )
        val primary = ContextCompat.getColor(this, R.color.primary)
        val outline = ContextCompat.getColor(this, R.color.outline_soft)
        cards.forEach { (style, card) ->
            val sel = style == mapStyle
            card.strokeWidth = if (sel) dpi(3f) else dpi(1f)
            card.setStrokeColor(if (sel) primary else outline)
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
        map.setTileSource(MapStyles.base(style))
        MapStyles.labelSources(style).forEachIndexed { i, src ->
            val ov = MapStyles.labelsOverlay(this, src, map)
            labelOverlays.add(ov)
            map.overlays.add(i, ov)
        }
        map.invalidate()
    }

    private fun showAdvancedDialog() {
        val v = DialogAdvancedBinding.inflate(layoutInflater)
        fun labels() {
            v.advVariationLabel.text = "Variación de velocidad: ±${v.advVariation.value.roundToInt()} %"
            v.advPauseProbLabel.text = "Probabilidad de pausa (modo aleatorio): ${v.advPauseProb.value.roundToInt()} %"
            v.advPauseMinLabel.text = "Pausa mínima: ${Fmt.duration(v.advPauseMin.value.toDouble())}"
            v.advPauseMaxLabel.text = "Pausa máxima: ${Fmt.duration(v.advPauseMax.value.toDouble())}"
            v.advIntervalLabel.text = String.format(java.util.Locale.US, "Frecuencia de actualización: cada %.2f s", v.advInterval.value / 1000f)
        }
        v.advVariation.setSafe((cfg.speedVariation * 100).toFloat())
        v.advPauseProb.setSafe((cfg.pauseProbability * 100).toFloat())
        v.advPauseMin.setSafe(cfg.pauseMinSec.toFloat())
        v.advPauseMax.setSafe(cfg.pauseMaxSec.toFloat())
        v.advInterval.setSafe(cfg.updateIntervalMs.toFloat())
        v.advNoise.isChecked = cfg.gpsNoise
        labels()
        listOf(v.advVariation, v.advPauseProb, v.advPauseMin, v.advPauseMax, v.advInterval).forEach { s ->
            s.addOnChangeListener { _, _, _ -> labels() }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Ajustes avanzados")
            .setView(v.root)
            .setPositiveButton("Guardar") { _, _ ->
                cfg.speedVariation = v.advVariation.value / 100.0
                cfg.pauseProbability = v.advPauseProb.value / 100.0
                val mn = v.advPauseMin.value.roundToInt()
                val mx = v.advPauseMax.value.roundToInt()
                cfg.pauseMinSec = minOf(mn, mx)
                cfg.pauseMaxSec = maxOf(mn, mx)
                cfg.updateIntervalMs = v.advInterval.value.roundToInt()
                cfg.gpsNoise = v.advNoise.isChecked
                saveCfg(true)
                snack("Ajustes guardados")
            }
            .setNegativeButton("Cancelar", null)
            .setNeutralButton("Restablecer") { _, _ ->
                val d = SimConfig()
                cfg.speedVariation = d.speedVariation
                cfg.pauseProbability = d.pauseProbability
                cfg.pauseMinSec = d.pauseMinSec
                cfg.pauseMaxSec = d.pauseMaxSec
                cfg.updateIntervalMs = d.updateIntervalMs
                cfg.gpsNoise = d.gpsNoise
                saveCfg(true)
                snack("Ajustes restablecidos")
            }
            .show()
    }

    private fun showHelpDialog() {
        val mockOk = MockLocationProvider.isMockAppAllowed(this)
        val fused = SimulationState.snapshot.fusedOk
        val sb = StringBuilder()
        sb.append(if (mockOk) "✅ GPS Ultra está seleccionada como app de ubicación simulada.\n\n"
        else "⚠️ GPS Ultra todavía NO está seleccionada como app de ubicación simulada.\n\n")
        when (fused) {
            true -> sb.append("✅ Google Play Services acepta la ubicación simulada (apps que usan la ubicación \"fusionada\", como Google Maps, la recibirán).\n\n")
            false -> sb.append("⚠️ Google Play Services rechazó el modo simulado: algunas apps (p. ej. Google Maps) podrían seguir viendo tu ubicación real.\n\n")
            null -> Unit
        }
        sb.append("Cómo activarla:\n")
        sb.append("1. Ajustes › Acerca del teléfono › toca 7 veces \"Número de compilación\" para activar las Opciones de desarrollador.\n")
        sb.append("2. Ajustes › Sistema › Opciones de desarrollador › \"Seleccionar app de ubicación simulada\" › GPS Ultra.\n\n")
        sb.append("Compatibilidad:\n")
        sb.append("• Android marca las ubicaciones de prueba como simuladas. GPS Ultra no lo oculta: algunas apps (bancos, juegos, apps de transporte o de control de asistencia) pueden detectarlo y rechazar la ubicación o mostrar un aviso.\n")
        sb.append("• Para mejores resultados, activa la ubicación en modo de alta precisión y desactiva el Wi‑Fi o la búsqueda de redes si una app sigue mostrando tu posición real.\n")
        sb.append("• Si la simulación se detiene con la pantalla apagada, quita las restricciones de batería de GPS Ultra en Ajustes › Apps › GPS Ultra › Batería.")
        MaterialAlertDialogBuilder(this)
            .setTitle("Configuración y compatibilidad")
            .setMessage(sb.toString())
            .setPositiveButton("Opciones de desarrollador") { _, _ -> openDeveloperSettings() }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun showMockSetupDialog() {
        val devEnabled = Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        val msg = if (devEnabled) {
            "Para que GPS Ultra pueda cambiar tu ubicación:\n\n" +
                    "1. Abre las Opciones de desarrollador.\n" +
                    "2. Busca \"Seleccionar app de ubicación simulada\" (o \"App de ubicación ficticia\").\n" +
                    "3. Elige GPS Ultra y vuelve aquí.\n\nLa simulación empezará automáticamente al volver."
        } else {
            "Primero activa las Opciones de desarrollador:\n\n" +
                    "1. Ve a Ajustes › Acerca del teléfono (en algunos modelos: Información de software).\n" +
                    "2. Toca 7 veces \"Número de compilación\".\n" +
                    "3. Luego entra en Ajustes › Sistema › Opciones de desarrollador › \"Seleccionar app de ubicación simulada\" y elige GPS Ultra."
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Activa la ubicación simulada")
            .setMessage(msg)
            .setPositiveButton(if (devEnabled) "Abrir opciones" else "Abrir Ajustes") { _, _ ->
                pendingStart = true
                if (devEnabled) openDeveloperSettings() else openSettings(Settings.ACTION_DEVICE_INFO_SETTINGS)
            }
            .setNeutralButton("Intentar igual") { _, _ -> doStart() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun openDeveloperSettings() = openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)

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
            .setTitle("Permiso de ubicación necesario")
            .setMessage("Android exige que la app tenga permiso de ubicación para mantener la simulación activa en segundo plano. Concede el permiso \"Mientras la app está en uso\" o \"Precisa\".")
            .setPositiveButton("Abrir ajustes de la app") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ------------------------------------------------------------------ simulation control

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun permissionsToRequest(): Array<String> {
        val l = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS)
        return l.toTypedArray()
    }

    private fun validationError(): String? = when {
        cfg.mode.usesCenter && !cfg.hasCenter -> "Primero selecciona una ubicación tocando el mapa o con la búsqueda."
        cfg.mode.usesWaypoints && currentPoints().size < 2 ->
            if (cfg.mode == MovementMode.POINT_TO_POINT) "Añade al menos 2 destinos tocando el mapa." else "Añade al menos 2 puntos a la ruta."
        else -> null
    }

    private fun tryStart() {
        setDrawing(false)
        validationError()?.let {
            snack(it); return
        }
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
        if (cfg.mode != MovementMode.STATIC) followSim = true
    }

    @SuppressLint("MissingPermission")
    private fun centerOnDevice(quiet: Boolean): Boolean {
        if (!hasLocationPermission()) {
            permissionLauncher.launch(permissionsToRequest())
            return false
        }
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val loc = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time }
        if (loc == null) {
            if (!quiet) snack("Todavía no hay una ubicación del dispositivo disponible.")
            return false
        }
        map.controller.animateTo(GeoPoint(loc.latitude, loc.longitude), 16.0, 900L)
        return true
    }

    private fun onMyLocation() {
        val s = SimulationState.snapshot
        if (s.status != SimulationState.Status.IDLE && s.hasPosition) {
            followSim = true
            map.controller.animateTo(GeoPoint(s.lat, s.lon), max(map.zoomLevelDouble, 16.0), 700L)
            snack("Siguiendo la ubicación simulada (mueve el mapa para dejar de seguir)")
        } else if (!centerOnDevice(quiet = true)) {
            val sel = selected
            if (sel != null) map.controller.animateTo(GeoPoint(sel.lat, sel.lon), max(map.zoomLevelDouble, 15.0), 700L)
            else if (hasLocationPermission()) snack("Todavía no hay una ubicación del dispositivo disponible.")
        }
    }

    private fun onSimState(s: SimulationState.Snapshot) {
        s.error?.let { err ->
            SimulationState.clearError()
            if (err.type == SimulationState.ErrorType.MOCK_NOT_ALLOWED) showMockSetupDialog()
            else MaterialAlertDialogBuilder(this).setTitle("No se pudo iniciar").setMessage(err.message)
                .setPositiveButton("Aceptar", null).show()
        }

        val running = s.status != SimulationState.Status.IDLE
        val uiKey = "${s.status}|${s.mode}"
        if (uiKey != lastUiKey) {
            lastUiKey = uiKey
            val dotColor = when (s.status) {
                SimulationState.Status.IDLE -> R.color.idle
                SimulationState.Status.RUNNING -> R.color.success
                SimulationState.Status.PAUSED -> R.color.warning
                SimulationState.Status.FINISHED -> R.color.primary
            }
            b.statusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, dotColor))
            b.statusTitle.text = when (s.status) {
                SimulationState.Status.IDLE -> "Simulación detenida"
                SimulationState.Status.RUNNING -> "Simulando · ${s.mode.label}"
                SimulationState.Status.PAUSED -> "En pausa · ${s.mode.label}"
                SimulationState.Status.FINISHED -> "Recorrido completado"
            }
            b.btnStartStop.text = if (running) "Detener" else "Iniciar"
            b.btnStartStop.setIconResource(if (running) R.drawable.ic_stop else R.drawable.ic_play)
            b.btnStartStop.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, if (running) R.color.danger else R.color.primary)
            )
            b.btnStartStop.setTextColor(Color.WHITE)
            b.btnStartStop.iconTint = ColorStateList.valueOf(Color.WHITE)
            val canPause = running && s.mode != MovementMode.STATIC && s.status != SimulationState.Status.FINISHED
            b.btnPause.isVisible = canPause
            b.btnPause.setIconResource(if (s.status == SimulationState.Status.PAUSED) R.drawable.ic_play else R.drawable.ic_pause)
            b.btnPause.contentDescription = if (s.status == SimulationState.Status.PAUSED) "Reanudar" else "Pausar"
        }
        var sub = when {
            s.status == SimulationState.Status.IDLE -> "Elige un punto y pulsa Iniciar"
            s.status == SimulationState.Status.FINISHED -> "Manteniendo la última posición · ${Fmt.distance(s.distanceM)} recorridos"
            s.mode == MovementMode.STATIC -> "Ubicación fija activa"
            s.pausedAtPoint -> "Pausa en un punto · ${Fmt.distance(s.distanceM)} recorridos"
            else -> "${Fmt.speed(s.speedMps)} · ${Fmt.distance(s.distanceM)} recorridos"
        }
        if (running && s.fusedOk == false) sub += " · ⚠ Google Play Services no aceptó la simulación"
        setIfChanged(b.statusSubtitle, sub)

        if (!running) configDirty = false
        updateApplyButton()

        if (running && s.hasPosition) {
            simOverlay.position = LatLon(s.lat, s.lon)
            simOverlay.bearing = s.bearing.toFloat()
            simOverlay.moving = s.speedMps > 0.2
            trailOverlay.points = SimulationState.trailSnapshot()
            if (followSim) map.controller.animateTo(GeoPoint(s.lat, s.lon))
        } else {
            simOverlay.position = null
            trailOverlay.points = emptyList()
            if (!running) followSim = false
        }
        map.invalidate()
    }

    private fun setIfChanged(tv: android.widget.TextView, text: String) {
        if (tv.text?.toString() != text) tv.text = text
    }

    private fun snack(msg: String) {
        val sb = Snackbar.make(b.root, msg, Snackbar.LENGTH_LONG)
        if (sheetBehavior.state != BottomSheetBehavior.STATE_EXPANDED) sb.anchorView = b.sheet
        sb.show()
    }

    companion object {
        private const val PEEK_DP = 232f
        private val SPEED_PRESETS = mapOf(
            R.id.chipWalk to 5,
            R.id.chipRun to 10,
            R.id.chipBike to 18,
            R.id.chipCar to 50
        )
    }
}
