package com.darwinmaps.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.Gravity
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.OnCameraTrackingChangedListener
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

private const val PLACES = "darwin-places"
private const val ROUTE = "darwin-route"
private const val OTHER_ROUTES = "darwin-other-routes"
private const val PUCK = "darwin-puck"
private const val BLUE = "#007AFF"

/** What the camera does about the user's position. */
enum class Tracking { Off, Follow, Heading }

/**
 * The MapLibre map. It remembers what should be drawn, so that everything can be put back
 * when the style is replaced or finishes loading late.
 */
class MapController(private val context: Context) {
    val view: MapView
    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var styleUrl: String? = null
    private val images = MapImages(context.applicationContext)
    /** Camera moves asked for before the map was ready. */
    private var pending: ((MapLibreMap) -> Unit)? = null

    private var places: List<Place> = emptyList()
    private var routes: List<Route> = emptyList()
    private var selectedRoute = 0
    private var puck: ArrowPose? = null
    /** The arrow's move, and the camera's with it, to the newest position. */
    private var glide: ValueAnimator? = null
    private var shownZoom = 0.0
    private var zoomFrom = 0.0
    private var zoomTo = 0.0
    private var zoomStart = 0L
    private var zoomMillis = 1.0
    private var autoZoomBlockedUntil = 0L
    private var steeredAt = 0L
    private var easingUntil = 0L
    private var dragged = false
    /** Whether the camera stays with the arrow during navigation. */
    var following = true
        set(value) {
            field = value
            if (!value) dragged = true
        }
    /** The compass reading, while something listens to it during navigation. */
    var facing: Double? = null
        set(value) {
            field = value
            if (puck != null) render()
        }
    /** Whether the map turns with the phone even while the position has a direction. */
    var headingUp = false
    private var showUser = false

    var onPlaceTap: (Int) -> Unit = {}
    var onRouteTap: (Int) -> Unit = {}
    /** The arrow that marks the position during navigation was tapped. */
    var onPuckTap: () -> Unit = {}
    var onGesture: () -> Unit = {}
    var onLoadFailed: () -> Unit = {}
    var onLoaded: () -> Unit = {}
    var onTracking: (Tracking) -> Unit = {}
    var onHold: (LatLon) -> Unit = {}
    val compass = Compass(context)

    init {
        MapLibre.getInstance(context)
        val app = context.applicationContext
        HttpRequestUtil.setOkHttpClient(mapHttpClient { EmbeddedServer.connect(app).get(it) })
        // Room for satellite pictures, which soon fill the usual 50 MB.
        OfflineManager.getInstance(app).setMaximumAmbientCacheSize(250L * 1024 * 1024, null)
        view = MapView(context)
        view.onCreate(null)
        view.addOnDidFailLoadingMapListener { onLoadFailed() }
        view.addOnStyleImageMissingListener { name ->
            if (name.startsWith("poi/") || name.startsWith("shield/")) {
                val tint = if (styleUrl?.endsWith("light.json") == true) "light" else "dark"
                val asking = styleUrl
                // Nothing is added to a style that has been replaced since.
                images.add(name, { style.takeIf { asking == styleUrl && !view.isDestroyed } }, tint)
            }
        }
        view.getMapAsync { ready ->
            map = ready
            // There are no tiles to draw further out.
            ready.setMinZoomPreference(1.0)
            val density = context.resources.displayMetrics.density
            // The map stops when the fingers do, with no coasting after a drag, pinch or turn.
            ready.uiSettings.setAllVelocityAnimationsEnabled(false)
            ready.uiSettings.setLogoEnabled(false)
            // The screen draws its own label, which opens the data credits.
            ready.uiSettings.setAttributionEnabled(false)
            ready.uiSettings.setCompassGravity(Gravity.TOP or Gravity.END)
            ready.uiSettings.setCompassMargins(
                0, (110 * density).toInt(), (12 * density).toInt(), 0)
            ready.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) onGesture()
            }
            ready.addOnMapClickListener { tap(ready, it) }
            ready.addOnMapLongClickListener {
                onHold(LatLon(it.latitude, it.longitude))
                true
            }
            ready.locationComponent.addOnCameraTrackingChangedListener(
                object : OnCameraTrackingChangedListener {
                    override fun onCameraTrackingDismissed() = onTracking(Tracking.Off)
                    override fun onCameraTrackingChanged(currentMode: Int) = onTracking(
                        when (currentMode) {
                            CameraMode.TRACKING -> Tracking.Follow
                            CameraMode.TRACKING_COMPASS -> Tracking.Heading
                            else -> Tracking.Off
                        })
                })
            styleUrl?.let(::load)
            pending?.invoke(ready)
            pending = null
        }
    }

    fun setStyle(url: String) {
        if (url == styleUrl) return
        styleUrl = url
        load(url)
    }

    /** Loads the current style again, e.g. after it failed. */
    fun reload() {
        styleUrl?.let(::load)
    }

    private fun load(url: String) {
        val map = map ?: return
        style = null
        map.setStyle(Style.Builder().fromUri(url)) { loaded ->
            style = loaded
            onLoaded()
            addLayers(loaded)
            drawPlaces()
            drawRoutes()
            drawPuck()
            drawUser()
        }
    }

    /**
     * The location button: centre on the user, then also turn the map the way the phone faces,
     * then back to north up.
     */
    fun cycleTracking() {
        val map = map ?: return
        val component = map.locationComponent
        if (!component.isLocationComponentActivated) return
        val mode = if (component.cameraMode == CameraMode.TRACKING) CameraMode.TRACKING_COMPASS
        else CameraMode.TRACKING
        component.setCameraMode(
            mode, 600L, maxOf(map.cameraPosition.zoom, 16.0), null, null, null)
    }

    private fun stopTracking() {
        val component = map?.locationComponent ?: return
        if (component.isLocationComponentActivated) component.setCameraMode(CameraMode.NONE)
    }

    private fun addLayers(style: Style) {
        listOf(OTHER_ROUTES, ROUTE, PLACES, PUCK).forEach { style.addSource(GeoJsonSource(it)) }
        fun line(id: String, source: String, color: String, width: Float) = LineLayer(id, source)
            .withProperties(
                PropertyFactory.lineColor(color),
                PropertyFactory.lineWidth(width),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
        style.addLayer(line(OTHER_ROUTES, OTHER_ROUTES, "#8E8E93", 6f))
        style.addLayer(line("$ROUTE-casing", ROUTE, "#FFFFFF", 10f))
        style.addLayer(line(ROUTE, ROUTE, BLUE, 7f))
        style.addLayer(
            CircleLayer(PLACES, PLACES).withProperties(
                PropertyFactory.circleColor("#D32326"),
                PropertyFactory.circleRadius(8f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
                PropertyFactory.circleStrokeWidth(3f),
            )
        )
        style.addImage(PUCK, arrow())
        style.addLayer(
            SymbolLayer(PUCK, PUCK).withProperties(
                PropertyFactory.iconImage(PUCK),
                PropertyFactory.iconRotate(Expression.get("bearing")),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            )
        )
    }

    private fun tap(map: MapLibreMap, at: LatLng): Boolean {
        val point = map.projection.toScreenLocation(at)
        val reach = 16 * context.resources.displayMetrics.density
        val area = RectF(point.x - reach, point.y - reach, point.x + reach, point.y + reach)
        fun hit(layer: String) = map.queryRenderedFeatures(area, layer)
            .firstOrNull()?.getNumberProperty("index")?.toInt()
        if (map.queryRenderedFeatures(area, PUCK).isNotEmpty()) {
            onPuckTap()
            return true
        }
        hit(PLACES)?.let { onPlaceTap(it); return true }
        hit(OTHER_ROUTES)?.let { onRouteTap(it); return true }
        return false
    }

    fun showPlaces(list: List<Place>) {
        places = list
        drawPlaces()
    }

    fun showRoutes(list: List<Route>, selected: Int) {
        routes = list
        selectedRoute = selected
        drawRoutes()
    }

    private fun drawPlaces() = set(PLACES, places.mapIndexed { index, place ->
        feature(point(place.location.lat, place.location.lon), "index" to index)
    })

    private fun drawRoutes() {
        fun line(index: Int, route: Route) = feature(
            JSONObject().put("type", "LineString").put(
                "coordinates",
                JSONArray(route.points.map { JSONArray().put(it.lng).put(it.lat) }),
            ),
            "index" to index,
        )
        val all = routes.mapIndexed { index, route -> index to route }
        val (chosen, others) = all.partition { it.first == selectedRoute }
        set(ROUTE, chosen.map { line(it.first, it.second) })
        set(OTHER_ROUTES, others.map { line(it.first, it.second) })
    }

    private fun drawPuck() = set(PUCK, listOfNotNull(puck?.let {
        feature(point(it.lat, it.lng), "bearing" to if (following) heading(it) else it.bearing)
    }))

    private fun point(lat: Double, lng: Double) =
        JSONObject().put("type", "Point").put("coordinates", JSONArray().put(lng).put(lat))

    private fun feature(geometry: JSONObject, property: Pair<String, Any>) =
        JSONObject().put("type", "Feature").put("geometry", geometry)
            .put("properties", JSONObject().put(property.first, property.second))

    private fun set(source: String, features: List<JSONObject>) {
        style?.getSourceAs<GeoJsonSource>(source)?.setGeoJson(
            JSONObject().put("type", "FeatureCollection").put("features", JSONArray(features))
                .toString())
    }

    /** The blue dot at the phone's position. Turn on only with location permission. */
    fun showUserLocation(show: Boolean) {
        showUser = show
        drawUser()
    }

    @SuppressLint("MissingPermission")
    private fun drawUser() {
        val component = map?.locationComponent ?: return
        val style = style ?: return
        if (showUser) {
            component.activateLocationComponent(
                LocationComponentActivationOptions.builder(context, style)
                    // Compass keeps the heading smooth itself. MapLibre easing every reading
                    // over half a second made the map trail far behind the phone.
                    .locationComponentOptions(
                        LocationComponentOptions.builder(context)
                            .compassAnimationEnabled(false).build())
                    .useDefaultLocationEngine(true).build())
            component.setLocationComponentEnabled(true)
            component.setCompassEngine(compass)
            component.setRenderMode(RenderMode.COMPASS)
        } else if (component.isLocationComponentActivated) {
            component.setLocationComponentEnabled(false)
        }
    }

    /** The middle of the screen. */
    fun center(): LatLon? {
        val position = map?.cameraPosition ?: return null
        val target = position.target ?: return null
        return LatLon(target.latitude, target.longitude)
    }

    /** The phone's position, if the map is showing it. */
    @SuppressLint("MissingPermission")
    fun userLocation(): LatLon? {
        val component = map?.locationComponent ?: return null
        if (!component.isLocationComponentActivated) return null
        return component.lastKnownLocation?.let { LatLon(it.latitude, it.longitude) }
    }

    fun zoom() = map?.cameraPosition?.zoom ?: 0.0

    /** "latitude,longitude,zoom", for opening here next time. */
    fun camera(): String? {
        val position = map?.cameraPosition ?: return null
        val target = position.target ?: return null
        return "${target.latitude},${target.longitude},${position.zoom}"
    }

    fun restore(camera: String?) {
        val n = camera?.split(',')?.mapNotNull { it.toDoubleOrNull() }.orEmpty()
        if (n.size == 3) whenReady {
            it.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(n[0], n[1]), n[2]))
        }
    }

    fun goTo(location: LatLon, zoom: Double = 15.0) = whenReady {
        stopTracking()
        it.animateCamera(
            CameraUpdateFactory.newLatLngZoom(LatLng(location.lat, location.lon), zoom))
    }

    /** Fits the points into the part of the screen left free by [top] and [bottom] pixels. */
    fun fit(points: List<LatLon>, top: Int, bottom: Int) {
        val distinct = points.distinct()
        if (distinct.isEmpty()) return
        if (distinct.size == 1) return goTo(distinct[0])
        val bounds = LatLngBounds.Builder()
            .includes(distinct.map { LatLng(it.lat, it.lon) }).build()
        val side = (48 * context.resources.displayMetrics.density).toInt()
        whenReady {
            stopTracking()
            it.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, side, top, side, bottom))
        }
    }

    /**
     * Shows a new position. The arrow and the camera move to it together, and when driving
     * or cycling the zoom follows the speed.
     */
    fun navigate(fix: Guidance, mode: String) {
        val target = ArrowPose(fix.lat, fix.lng, fix.bearing)
        val now = SystemClock.elapsedRealtime()
        if (fix.steering) steeredAt = now
        val walking = mode == "walking"
        val from = puck
        if (from == null) {
            puck = target
            shownZoom = if (walking) PositionController.WALKING_ZOOM
            else PositionController.DRIVING_ZOOM
            zoomTo = shownZoom
            zoomStart = 0
            autoZoomBlockedUntil = now + PositionController.BLOCK_AUTO_ZOOM_MS
            dragged = false
            drawPuck()
            if (following) recentre()
            return
        }
        if (!walking && following && fix.speed > 0 && now >= autoZoomBlockedUntil) {
            val zoom = PositionController.autoZoom(fix.speed, fix.lat)
            if (abs(zoom - zoomTo) > 0.01) {
                zoomFrom = shownZoom
                zoomTo = zoom
                zoomStart = now
                zoomMillis = PositionController.zoomSeconds(shownZoom, zoom) * 1000
            }
        }
        val density = context.resources.displayMetrics.density
        val pixels = distanceOnEarth(from.lat, from.lng, target.lat, target.lng) /
            PositionController.metersPerDp(shownZoom, target.lat) * density
        val seconds = PositionController.arrowSeconds(
            pixels, minOf(view.width, view.height).coerceAtLeast(1).toDouble(),
            target.bearing - from.bearing)
        glide?.cancel()
        if (seconds == 0.0) {
            puck = target
            render()
            return
        }
        glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (seconds * 1000).toLong()
            interpolator = LinearInterpolator()
            addUpdateListener {
                puck = PositionController.between(from, target, it.animatedFraction.toDouble())
                render()
            }
            start()
        }
    }

    /** One frame of navigation. */
    private fun render() {
        drawPuck()
        if (!following || SystemClock.elapsedRealtime() < easingUntil) return
        if (zoomStart > 0) {
            val done = ((SystemClock.elapsedRealtime() - zoomStart) / zoomMillis).coerceIn(0.0, 1.0)
            shownZoom = zoomFrom + (zoomTo - zoomFrom) * done
            if (done == 1.0) zoomStart = 0
        }
        val camera = navigationCamera() ?: return
        map?.moveCamera(CameraUpdateFactory.newCameraPosition(camera))
    }

    /** Takes the camera smoothly back to the arrow. */
    fun recentre() {
        // Coming back after the map was moved keeps the zoom that was chosen, for a while.
        if (dragged && puck != null) {
            map?.let { shownZoom = it.cameraPosition.zoom }
            zoomTo = shownZoom
            zoomStart = 0
            autoZoomBlockedUntil =
                SystemClock.elapsedRealtime() + PositionController.BLOCK_AUTO_ZOOM_MS
            dragged = false
        }
        val camera = navigationCamera() ?: return
        stopTracking()
        easingUntil = SystemClock.elapsedRealtime() + 600
        map?.easeCamera(CameraUpdateFactory.newCameraPosition(camera), 600)
    }

    /**
     * The way of travel. The compass takes over when asked to, or when the position has had
     * no direction for three seconds, as when standing on foot.
     */
    private fun heading(at: ArrowPose): Double = facing?.takeIf {
        headingUp || SystemClock.elapsedRealtime() - steeredAt > 3000
    } ?: at.bearing

    /** Keeps the position low on screen, facing the direction of travel. */
    private fun navigationCamera(): CameraPosition? {
        val at = puck ?: return null
        return CameraPosition.Builder()
            .target(LatLng(at.lat, at.lng))
            .bearing(heading(at))
            .zoom(shownZoom)
            .tilt(PositionController.tilt(shownZoom, context.resources.displayMetrics.density))
            .padding(0.0, view.height * 0.4, 0.0, 0.0)
            .build()
    }

    fun stopFollowing() {
        glide?.cancel()
        glide = null
        puck = null
        following = true
        dragged = false
        drawPuck()
        val map = map ?: return
        val flat = CameraPosition.Builder(map.cameraPosition)
            .bearing(0.0).tilt(0.0).padding(0.0, 0.0, 0.0, 0.0).build()
        map.moveCamera(CameraUpdateFactory.newCameraPosition(flat))
    }

    private fun whenReady(action: (MapLibreMap) -> Unit) {
        map?.let(action) ?: run { pending = action }
    }

    private fun arrow(): Bitmap {
        val density = context.resources.displayMetrics.density
        val size = (44 * density).toInt()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(size / 44f, size / 44f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = android.graphics.Color.WHITE
        canvas.drawCircle(22f, 22f, 20f, paint)
        paint.color = android.graphics.Color.parseColor(BLUE)
        val path = Path().apply {
            moveTo(22f, 9f)
            lineTo(32f, 33f)
            lineTo(22f, 27f)
            lineTo(12f, 33f)
            close()
        }
        canvas.drawPath(path, paint)
        return bitmap
    }
}
