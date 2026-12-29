package com.darwinmaps.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.SystemClock
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.darwinmaps.app.apple.AppleTiles
import com.darwinmaps.app.map.TileNames
import com.darwinmaps.app.apple.network
import com.darwinmaps.app.map.Camera
import com.darwinmaps.app.map.Flight
import com.darwinmaps.app.map.MapSurface
import com.darwinmaps.app.map.Marker
import com.darwinmaps.app.map.Mercator
import com.darwinmaps.app.map.Picture
import com.darwinmaps.app.map.Trail
import com.darwinmaps.app.map.fitting
import com.darwinmaps.app.map.rgba
import com.darwinmaps.app.map.toPicture
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the camera does about the user's position. */
enum class Tracking { Off, Follow, Heading }

/** What is on the map and where it is seen from. */
class MapController(private val context: Context) {
    private val density = context.resources.displayMetrics.density
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val language = Locale.getDefault().toLanguageTag()
    val view = MapSurface(context, AppleTiles(network, context.filesDir.resolve("apple"), TileNames::style), scope, language, ::image,
        OfflineLibrary.of(context).offline)
    /** Camera moves asked for before the size of the map was known. */
    private var pending: (() -> Unit)? = null
    private var flight: ValueAnimator? = null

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
            // Only leaving the arrow counts: being told again must not undo what overview() set.
            if (field && !value) dragged = true
            field = value
        }
    /** The compass reading, while something listens to it during navigation. */
    var facing: Double? = null
        set(value) {
            field = value
            // While the arrow moves, each of its frames takes this along.
            if (puck != null && glide?.isRunning != true) render()
        }
    /** Whether the map turns with the phone even while the position has a direction. */
    var headingUp = false

    /** Degrees from north that point up the screen. */
    var bearing by mutableDoubleStateOf(0.0)
        private set
    /** Whether the map is seen from the side. */
    var tilted by mutableStateOf(false)
        private set
    /** The middle of the map, to a few metres, or null while it is too far out to mean a street. */
    var street by mutableStateOf<LatLon?>(null)
        private set

    /** The part of the screen that nothing covers, as pixels in from each side. */
    private var left = 0
    private var top = 0
    private var bottom = 0
    fun leave(left: Int, top: Int, bottom: Int) {
        val before = middle
        this.left = left
        this.top = top
        this.bottom = bottom
        if (middle != before) lean()
    }

    private var leaning: ValueAnimator? = null

    /** Keeps the user in the middle of what is left of the map, once the sheet over it has moved. */
    private fun lean() {
        leaning?.cancel()
        // The flight's end calls this again.
        if (tracking == Tracking.Off || puck != null || flight?.isRunning == true) return
        val from = view.camera.lower
        val to = anchor(tracking)
        if (abs(to - from) < 1) return
        leaning = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 350
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { view.camera = view.camera.copy(lower = from + (to - from) * (it.animatedValue as Float)) }
            start()
        }
    }

    /** How far below the middle of the screen the middle of that part is. */
    private val middle get() = (top - bottom) / 2.0

    /** Where the user is kept: in the middle, but low down while the map turns with the phone, to show more ahead. */
    private fun anchor(tracking: Tracking) =
        if (tracking != Tracking.Heading) middle else top + (view.height - top - bottom) * 0.72 - view.height / 2.0

    private val preferences = context.getSharedPreferences("map", Context.MODE_PRIVATE)
    /** Whether the user would rather look straight down while the map follows them. */
    private var flat = preferences.getBoolean("flat", false)

    var onPlaceTap: (Int) -> Unit = {}
    var onRouteTap: (Int) -> Unit = {}
    /** One of the places Apple's map shows was tapped. */
    var onLabelTap: (String, LatLon, String) -> Unit = { _, _, _ -> }
    /** The arrow that marks the position during navigation was tapped. */
    var onPuckTap: () -> Unit = {}
    var onGesture: () -> Unit = {}
    var onLoadFailed: () -> Unit = {}
    /** Whether this phone has what the map is drawn with. */
    val works get() = view.works
    var onLoaded: () -> Unit = {}
    var onTracking: (Tracking) -> Unit = {}
    var onHold: (LatLon) -> Unit = {}
    val compass = Compass(context)
    private var arrivedAt = 0L

    private var tracking = Tracking.Off
        set(value) {
            if (field == value) return
            field = value
            onTracking(value)
        }

    init {
        // Where MapLibre, which drew the map before, kept its tiles.
        context.filesDir.listFiles { file -> file.name.startsWith("mbgl-offline.db") }?.forEach { it.delete() }
        view.onCamera = {
            bearing = it.bearing
            tilted = it.tilt > 1
            // Rounded, so that a fix that trembles does not count as moving.
            street = if (it.zoom < 14) null
            else LatLon(Math.rint(it.lat * 10_000) / 10_000, Math.rint(it.lon * 10_000) / 10_000)
        }
        view.onGesture = {
            if (puck == null) tracking = Tracking.Off
            flight?.cancel()
            leaning?.cancel()
            onGesture()
        }
        view.onTap = ::tap
        view.onHold = { x, y -> onHold(ground(x, y)) }
        view.onZoomIn = { x, y -> zoomAt(x, y, 1.0) }
        view.onZoomOut = { x, y -> zoomAt(x, y, -1.0) }
        // Nearly north up is meant to be north up.
        view.onStill = {
            val off = PositionController.shortestTurn(0.0, view.camera.bearing)
            if (puck == null && abs(off) in 0.01..12.0) fly(view.camera.copy(bearing = 0.0), 250)
        }
        view.onSized = {
            pending?.invoke()
            pending = null
        }
        view.onArrived = {
            arrivedAt = SystemClock.elapsedRealtime()
            onLoaded()
        }
        // One tile failing among many is no reason to complain.
        view.onFailed = { if (SystemClock.elapsedRealtime() - arrivedAt > 3_000) onLoadFailed() }
    }

    fun start() {
        if (showUser) listen()
    }

    fun stop() = unlisten()

    fun close() {
        unlisten()
        tracking = Tracking.Off
        flight?.cancel()
        leaning?.cancel()
        glide?.cancel()
        scope.cancel()
        view.close()
    }

    fun look(dark: Boolean, type: MapType, labels: Boolean) {
        view.style(dark, type == MapType.Satellite, labels, type == MapType.Driving)
    }

    /** Asks again for what failed to load. */
    fun reload() = view.retry()

    // MARK: What is drawn

    /** Tells the drawing thread what there is to draw now. */
    private fun draw() {
        val markers = ArrayList<Marker>()
        user?.takeIf { showUser }?.let { at ->
            val x = Mercator.x(at.lon)
            val y = Mercator.y(at.lat)
            userHeading?.let { markers += Marker(x, y, "beam", bearing = it) }
            markers += Marker(x, y, "user")
        }
        for (place in places.sortedBy { it == chosen }) {
            markers += Marker(Mercator.x(place.location.lon), Mercator.y(place.location.lat),
                "${if (place == chosen) "big" else "pin"}|${place.icon.takeIf { it in icons }.orEmpty()}", foot = true)
        }
        if (puck == null) markers += callouts
        puck?.let {
            markers += Marker(Mercator.x(it.lng), Mercator.y(it.lat), "arrow", bearing = if (following) heading(it) else it.bearing)
        }
        view.markers(markers)
    }

    /** Apple's icons for the pins, as they arrive. The drawing thread reads them. */
    private val icons: MutableMap<String, Bitmap> = java.util.concurrent.ConcurrentHashMap()
    private var chosen: Place? = null

    fun showPlaces(list: List<Place>, chosen: Place?) {
        places = list
        this.chosen = chosen
        draw()
        for (name in list.map { it.icon }.distinct()) {
            if (name.isEmpty() || name in icons) continue
            scope.launch(Dispatchers.Main) {
                val picture = if (Photos.isPhoto(name)) withContext(Dispatchers.IO) { Photos.load(context, name) }
                else view.icon(name, false)
                picture?.let {
                    icons[name] = it
                    draw()
                }
            }
        }
    }

    /** Bubbles that say how long each route takes. */
    private var callouts: List<Marker> = emptyList()

    /** Puts each bubble where its route is furthest from the others, so that they don't meet. */
    private fun callouts(routes: List<Route>, selected: Int) = routes.mapIndexed { i, route ->
        fun point(of: Route, part: Int) = of.pointAt(of.points.last().offset * part / 20)
        val others = routes.filterIndexed { j, _ -> j != i }.flatMap { r -> (0..20).map { point(r, it) } }
        val at = if (others.isEmpty()) point(route, 10) else (4..16).map { point(route, it) }
            .maxBy { p -> others.minOf { distanceMeters(p, it) } }
        val note = if (i == 0 && routes.size > 1) "Suggested" else ""
        Marker(Mercator.x(at.lon), Mercator.y(at.lat),
            "route|${if (i == selected) 1 else 0}|${formatDuration(route.seconds)}|$note", foot = true) to (i == selected)
    }.sortedBy { it.second }.map { it.first }

    fun showRoutes(list: List<Route>, selected: Int) {
        routes = list
        selectedRoute = selected
        fun trails(route: Route, chosen: Boolean) = (0 until route.points.lastIndex step PIECE).map { first ->
            val piece = route.points.subList(first, minOf(first + PIECE, route.points.lastIndex) + 1)
            val x = Mercator.x(piece[0].lng)
            val y = Mercator.y(piece[0].lat)
            val points = FloatArray(piece.size * 2)
            piece.forEachIndexed { i, p ->
                points[2 * i] = (Mercator.x(p.lng) - x).toFloat()
                points[2 * i + 1] = (Mercator.y(p.lat) - y).toFloat()
            }
            if (chosen) Trail(x, y, points, rgba(0x1a7dff), 7f, rgba(0x0a55c8), 1.5f)
            else Trail(x, y, points, rgba(0x8cbcfa), 6f, rgba(0x5a94e6), 1.5f)
        }
        // The chosen one goes on top.
        view.trails(list.flatMapIndexed { i, route -> if (i == selected) emptyList() else trails(route, false) } +
            list.getOrNull(selected)?.let { trails(it, true) }.orEmpty())
        callouts = callouts(list, selected)
        draw()
    }

    /** Whether a place is on the screen, or just off it. */
    private fun seen(at: LatLon): Boolean {
        val camera = view.camera
        val point = FloatArray(3)
        val x = Mercator.x(at.lon)
        camera.project(x + Math.rint(camera.x - x), Mercator.y(at.lat), point)
        val edge = 60 * density
        return point[0] > -edge && point[0] < camera.width + edge && point[1] > -edge && point[1] < camera.height + edge
    }

    private fun ground(x: Float, y: Float): LatLon {
        val (wx, wy) = view.camera.unproject(x.toDouble(), y.toDouble())
        return LatLon(Mercator.lat(wy), Mercator.lon(wx))
    }

    private fun tap(x: Float, y: Float) {
        val camera = view.camera
        val at = FloatArray(3)
        fun away(lat: Double, lon: Double, up: Float): Float {
            val wx = Mercator.x(lon)
            camera.project(wx + Math.rint(camera.x - wx), Mercator.y(lat), at)
            return hypot(at[0] - x, at[1] - up * density - y) / density
        }
        puck?.let { if (away(it.lat, it.lng, 0f) < 30) return onPuckTap() }
        places.withIndex().map { it.index to away(it.value.location.lat, it.value.location.lon, 24f) }
            .filter { it.second < 26 }.minByOrNull { it.second }?.let { return onPlaceTap(it.first) }
        // The bubbles are in the order they were drawn in, the chosen one last.
        val order = routes.indices.filter { it != selectedRoute } + selectedRoute
        if (puck == null) callouts.withIndex().firstOrNull { (_, it) ->
            away(Mercator.lat(it.y), Mercator.lon(it.x), 26f) < 30
        }?.let { return onRouteTap(order[it.index]) }
        routes.withIndex().filter { it.index != selectedRoute }
            .firstOrNull { (_, route) -> route.points.any { away(it.lat, it.lng, 0f) < 16 } }
            ?.let { return onRouteTap(it.index) }
        view.placeAt(x, y)?.let { onLabelTap(it.name, LatLon(Mercator.lat(it.y), Mercator.lon(it.x)), it.icon) }
    }

    // MARK: The user

    private var showUser = false
    private var listening = false
    private var user: LatLon? = null
    private var userFix: Location? = null
    private var userGlide: ValueAnimator? = null
    private var userHeading: Double? = null
    private val onHeading: (Float) -> Unit = heading@{ heading ->
        val before = userHeading
        val turning = tracking == Tracking.Heading
        if (before == null || turning || abs(PositionController.shortestTurn(before, heading.toDouble())) > 2) {
            userHeading = heading.toDouble()
            // While the dot moves, each of its frames turns the map as well.
            if (turning && userGlide?.isRunning == true) return@heading
            if (turning && flight?.isRunning != true) view.camera = view.camera.copy(bearing = heading.toDouble())
            // Drawing the whole map over for a dot nobody sees would only take time from everything else.
            if (user?.let(::seen) == true) draw()
        }
    }
    private val onLocation = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val old = userFix
            if (old != null && !betterFix(
                    location.accuracy, location.elapsedRealtimeNanos, location.speed,
                    old.accuracy, old.elapsedRealtimeNanos, old.speed)) return
            userFix = location
            moveUser(LatLon(location.latitude, location.longitude))
        }

        // Needed on Android 10 and older, where these have no default.
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Unused")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    /** The blue dot at the phone's position. Turn on only with location permission. */
    fun showUserLocation(show: Boolean) {
        showUser = show
        if (show) listen() else {
            unlisten()
            tracking = Tracking.Off
        }
        draw()
    }

    @SuppressLint("MissingPermission")
    private fun listen() {
        if (listening) return
        val manager = context.getSystemService(LocationManager::class.java) ?: return
        listening = true
        compass.add(onHeading)
        // "fused" is there from Android 12. GPS needs the precise permission.
        for (provider in listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) {
            if (provider !in manager.allProviders) continue
            try {
                manager.getLastKnownLocation(provider)?.let(onLocation::onLocationChanged)
                manager.requestLocationUpdates(provider, 1000L, 0f, onLocation)
            } catch (e: SecurityException) {
                continue
            }
        }
    }

    private fun unlisten() {
        if (!listening) return
        listening = false
        compass.remove(onHeading)
        userGlide?.cancel()
        context.getSystemService(LocationManager::class.java)?.removeUpdates(onLocation)
    }

    private fun moveUser(to: LatLon) {
        val from = user
        fun put(at: LatLon) {
            user = at
            if (tracking != Tracking.Off && flight?.isRunning != true) {
                val camera = view.camera
                view.camera = camera.copy(x = Mercator.x(at.lon), y = Mercator.y(at.lat),
                    bearing = userHeading?.takeIf { tracking == Tracking.Heading } ?: camera.bearing)
            }
            draw()
        }
        userGlide?.cancel()
        if (from == null || distanceMeters(from, to) !in 0.5..500.0) return put(to)
        userGlide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900
            interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedFraction
                put(LatLon(from.lat + (to.lat - from.lat) * t, from.lon + (to.lon - from.lon) * t))
            }
            start()
        }
    }

    /**
     * The location button: centre on the user, then also turn the map the way the phone faces,
     * then back to north up.
     */
    fun cycleTracking() {
        val at = user ?: return
        val next = if (tracking == Tracking.Follow) Tracking.Heading else Tracking.Follow
        val camera = view.camera
        val heading = next == Tracking.Heading
        // Before the flight, or its end would take the user back to the middle.
        tracking = next
        fly(camera.copy(
            x = Mercator.x(at.lon), y = Mercator.y(at.lat), zoom = maxOf(camera.zoom, 16.0), lower = anchor(next),
            bearing = if (heading) userHeading ?: 0.0 else 0.0,
            tilt = if (heading && !flat) FOLLOWING_TILT else 0.0), 600)
    }

    /** The phone's position, if the map is showing it. */
    fun userLocation(): LatLon? = user?.takeIf { showUser }

    // MARK: The camera

    /** The middle of the screen. */
    fun center(): LatLon? = view.camera.let { LatLon(it.lat, it.lon) }

    fun zoom() = view.camera.zoom

    /** "latitude,longitude,zoom", for opening here next time. */
    fun camera(): String? = view.camera.let { "${it.lat},${it.lon},${it.zoom}" }

    fun restore(camera: String?) {
        val n = camera?.split(',')?.mapNotNull { it.toDoubleOrNull() }.orEmpty()
        if (n.size == 3) whenSized {
            view.camera = view.camera.copy(x = Mercator.x(n[1]), y = Mercator.y(n[0]), zoom = n[2])
        }
    }

    private fun fly(to: Camera, millis: Long? = null) {
        flight?.cancel()
        leaning?.cancel()
        val path = Flight(view.camera, to)
        flight = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = millis ?: path.millis
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { view.camera = path.at((it.animatedValue as Float).toDouble()) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (flight === animation) {
                        flight = null
                        lean()
                    }
                }
            })
            start()
        }
    }

    private fun zoomAt(x: Float, y: Float, by: Double) {
        val camera = view.camera
        val at = camera.unproject(x.toDouble(), y.toDouble())
        // While following, zooming keeps the user in the middle.
        val to = camera.copy(zoom = camera.zoom + by).valid()
        fly(if (tracking == Tracking.Off) to.holding(at, x.toDouble(), y.toDouble()) else to, 250)
    }

    fun northUp() {
        if (tracking == Tracking.Heading) tracking = Tracking.Follow
        fly(view.camera.copy(bearing = 0.0, lower = anchor(tracking)), 300)
    }

    /** Looks at the map from the side, or from above again. */
    fun toggleTilt() {
        val camera = view.camera
        val side = camera.tilt <= 1
        // While the map follows, the choice is remembered.
        if (puck != null || tracking == Tracking.Heading) {
            flat = !side
            preferences.edit().putBoolean("flat", flat).apply()
        }
        if (puck != null) {
            if (following) recentre() else fly(camera.copy(tilt = if (side) FOLLOWING_TILT else 0.0), 500)
        } else {
            fly(camera.copy(tilt = if (side) FOLLOWING_TILT else 0.0, zoom = maxOf(camera.zoom, 15.0)), 500)
        }
    }

    fun goTo(location: LatLon, zoom: Double = 15.0) = whenSized {
        tracking = Tracking.Off
        fly(view.camera.copy(x = Mercator.x(location.lon), y = Mercator.y(location.lat), zoom = zoom, lower = middle))
    }

    /** Fits the points into the part of the screen that nothing covers. */
    fun fit(points: List<LatLon>) {
        val distinct = points.distinct()
        if (distinct.isEmpty()) return
        if (distinct.size == 1) return goTo(distinct[0])
        val side = (48 * density).toInt()
        whenSized {
            tracking = Tracking.Off
            // Measured from the first point, so that a box over the date line stays small.
            val first = Mercator.x(distinct[0].lon)
            val xs = distinct.map { p -> Mercator.x(p.lon).let { it - Math.rint(it - first) } }
            val ys = distinct.map { Mercator.y(it.lat) }
            fly(view.camera.fitting(xs.min(), ys.min(), xs.max(), ys.max(), left + side, top + side, side, bottom + side))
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
            draw()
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
        draw()
        if (!following || SystemClock.elapsedRealtime() < easingUntil) return
        if (zoomStart > 0) {
            val done = ((SystemClock.elapsedRealtime() - zoomStart) / zoomMillis).coerceIn(0.0, 1.0)
            shownZoom = zoomFrom + (zoomTo - zoomFrom) * done
            if (done == 1.0) zoomStart = 0
        }
        val camera = navigationCamera() ?: return
        view.camera = camera
    }

    /** Takes the camera smoothly back to the arrow. */
    fun recentre() {
        // Coming back after the map was moved keeps the zoom that was chosen, for a while.
        if (dragged && puck != null) {
            shownZoom = view.camera.zoom
            zoomTo = shownZoom
            zoomStart = 0
            autoZoomBlockedUntil =
                SystemClock.elapsedRealtime() + PositionController.BLOCK_AUTO_ZOOM_MS
            dragged = false
        }
        val camera = navigationCamera() ?: return
        tracking = Tracking.Off
        easingUntil = SystemClock.elapsedRealtime() + 600
        fly(camera, 600)
    }

    /**
     * The way of travel. The compass takes over when asked to, or when the position has had
     * no direction for three seconds, as when standing on foot.
     */
    private fun heading(at: ArrowPose): Double = facing?.takeIf {
        headingUp || SystemClock.elapsedRealtime() - steeredAt > 3000
    } ?: at.bearing

    /** Keeps the position low on screen, facing the direction of travel. */
    private fun navigationCamera(): Camera? {
        val at = puck ?: return null
        return view.camera.copy(
            x = Mercator.x(at.lng), y = Mercator.y(at.lat), zoom = shownZoom, bearing = heading(at),
            tilt = if (flat) 0.0 else PositionController.tilt(shownZoom, density), lower = view.height * 0.2)
    }

    /** Shows the whole of what is ahead, leaving the zoom to come back to as it was. */
    fun overview(ahead: List<LatLon>) {
        following = false
        // Not moved by hand, so the zoom seen now is not one that was chosen.
        dragged = false
        fit(ahead)
    }

    fun stopFollowing() {
        glide?.cancel()
        glide = null
        puck = null
        following = true
        dragged = false
        draw()
        fly(view.camera.copy(bearing = 0.0, tilt = 0.0, lower = middle), 400)
    }

    private fun whenSized(action: () -> Unit) {
        if (view.width > 0) action() else pending = action
    }

    // MARK: Pictures

    /** Draws what markers look like. Called by the drawing thread, once for each. */
    private fun image(name: String): Picture = when (name.substringBefore('|')) {
        "route" -> name.split('|').let { bubble(it[2], it[3], it[1] == "1") }
        "big" -> balloon(name.substringAfter('|'), 1.5f)
        "pin" -> balloon(name.substringAfter('|'), 1f)
        "user" -> sketch(28, 28) { canvas, paint ->
            paint.setShadowLayer(3f, 0f, 0.5f, 0x66000000)
            paint.color = Color.WHITE
            canvas.drawCircle(14f, 14f, 10.5f, paint)
            paint.clearShadowLayer()
            paint.color = BLUE or OPAQUE
            canvas.drawCircle(14f, 14f, 7.5f, paint)
        }
        "beam" -> sketch(80, 80) { canvas, paint ->
            paint.shader = android.graphics.RadialGradient(40f, 40f, 40f,
                BLUE or (0xb0 shl 24), BLUE, android.graphics.Shader.TileMode.CLAMP)
            canvas.drawArc(0f, 0f, 80f, 80f, -120f, 60f, true, paint)
        }
        // The position during navigation: a white arrow on a blue disc with a white rim.
        else -> sketch(50, 50) { canvas, paint ->
            paint.setShadowLayer(3f, 0f, 1f, 0x55000000)
            paint.color = Color.WHITE
            canvas.drawCircle(25f, 25f, 22f, paint)
            paint.clearShadowLayer()
            paint.color = BLUE or OPAQUE
            canvas.drawCircle(25f, 25f, 19f, paint)
            paint.color = Color.WHITE
            paint.style = Paint.Style.FILL_AND_STROKE
            paint.strokeWidth = 2.5f
            paint.strokeJoin = Paint.Join.ROUND
            canvas.drawPath(Path().apply {
                moveTo(25f, 13f)
                lineTo(34f, 34f)
                lineTo(25f, 29f)
                lineTo(16f, 34f)
                close()
            }, paint)
        }
    }

    /** A round marker with a white rim, standing on a dot: Apple's icon, or a pin. */
    private fun balloon(icon: String, times: Float) = sketch((40 * times).toInt(), (50 * times).toInt()) { canvas, paint ->
        canvas.scale(times, times)
        paint.setShadowLayer(2.5f, 0f, 1f, 0x55000000)
        paint.color = Color.WHITE
        canvas.drawPath(Path().apply { moveTo(14f, 33f); lineTo(20f, 41f); lineTo(26f, 33f); close() }, paint)
        canvas.drawCircle(20f, 20f, 17f, paint)
        paint.clearShadowLayer()
        val picture = icons[icon]
        if (picture != null) {
            paint.isFilterBitmap = true
            canvas.save()
            canvas.clipPath(Path().apply { addCircle(20f, 20f, 15.4f, Path.Direction.CW) })
            canvas.drawBitmap(picture, null, android.graphics.RectF(4.6f, 4.6f, 35.4f, 35.4f), paint)
            canvas.restore()
        } else {
            paint.color = 0xffff6a6c.toInt()
            canvas.drawCircle(20f, 20f, 15.4f, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(20f, 16f, 4.6f, paint)
            canvas.drawRoundRect(18.9f, 18f, 21.1f, 28.5f, 1.1f, 1.1f, paint)
        }
        paint.color = if (picture == null) 0xffff6a6c.toInt() else 0xff8e8e93.toInt()
        canvas.drawCircle(20f, 46.5f, 2.2f, paint)
    }

    /** A bubble whose tail points at a route. */
    private fun bubble(time: String, note: String, chosen: Boolean): Picture {
        val inter = context.resources.getFont(R.font.inter)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = inter
            fontVariationSettings = "'wght' 650"
            textSize = 15f
        }
        val wide = maxOf(pen.measureText(time), if (note.isEmpty()) 0f else pen.measureText(note) * 0.87f) + 24
        val tall = if (note.isEmpty()) 32f else 46f
        return sketch(wide.toInt() + 8, tall.toInt() + 14) { canvas, paint ->
            paint.setShadowLayer(3f, 0f, 1f, 0x44000000)
            paint.color = if (chosen) BLUE or OPAQUE else Color.WHITE
            val x = (wide + 8) / 2
            canvas.drawPath(Path().apply {
                addRoundRect(4f, 3f, 4 + wide, 3 + tall, 11f, 11f, Path.Direction.CW)
                val tail = Path().apply { moveTo(x - 7, 2 + tall); lineTo(x, 10 + tall); lineTo(x + 7, 2 + tall); close() }
                op(tail, Path.Op.UNION)
            }, paint)
            pen.color = if (chosen) Color.WHITE else BLUE or OPAQUE
            canvas.drawText(time, 16f, 24f, pen)
            if (note.isNotEmpty()) {
                pen.fontVariationSettings = "'wght' 450"
                pen.textSize = 13f
                canvas.drawText(note, 16f, 41f, pen)
            }
        }
    }

    /** A picture of a size in dp. */
    private fun sketch(width: Int, height: Int, paint: (Canvas, Paint) -> Unit): Picture {
        val bitmap = Bitmap.createBitmap(
            (width * density).toInt(), (height * density).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(density, density)
        paint(canvas, Paint(Paint.ANTI_ALIAS_FLAG))
        return bitmap.toPicture()
    }

    private companion object {
        const val BLUE = 0x007aff
        /** Degrees from straight down that the map is seen from, from the side. */
        const val FOLLOWING_TILT = 50.0
        const val OPAQUE = 0xff shl 24
        /** Points of a route drawn together, near enough to each other for precise floats. */
        const val PIECE = 400
    }
}
