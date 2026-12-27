package com.darwinmaps.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.format.DateFormat
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.darwinmaps.app.lookaround.LookAroundViewer
import com.darwinmaps.app.lookaround.Panorama
import com.darwinmaps.app.lookaround.lookAround
import com.darwinmaps.app.map.Area
import java.io.IOException
import kotlin.math.cos
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

private const val MAP_FAILED = "Can't load the map"
private val SIDEBAR = 390.dp
/** How far from the middle of the map Look Around may be, in metres. */
private const val LOOK_AROUND_REACH = 100.0
/** Who Apple's map data is from. */
private const val APPLE_CREDITS = "https://gspe21-ssl.ls.apple.com/html/attribution.html"

/** What the sheet over the map is showing. */
private enum class Showing { Home, Place, Directions, Modes }

private class LastFix {
    var fix: Guidance? = null
    var reroutedAt = 0L
}

@Composable
fun MapScreen(model: MapViewModel = viewModel()) {
    val context = LocalContext.current
    val activity = LocalActivity.current as ComponentActivity
    val focus = LocalFocusManager.current
    val density = LocalDensity.current
    val dark = isSystemInDarkTheme()

    var locationAnswer by remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    var locationAllowed by remember { mutableStateOf(hasLocationPermission(context)) }
    var locationOn by remember { mutableStateOf(locationEnabled(context)) }
    val askLocation = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        locationAllowed = hasLocationPermission(context)
        locationAnswer?.invoke(locationAllowed)
        locationAnswer = null
    }
    val askNotices = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun withLocation(answer: (Boolean) -> Unit) {
        if (hasLocationPermission(context)) {
            locationAllowed = true
            answer(true)
        } else {
            locationAnswer = answer
            askLocation.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
            )
        }
    }
    /** The phone's position, asking for permission first. Null if refused or unknown. */
    fun locate(answer: (LatLon?) -> Unit) = withLocation { granted ->
        if (granted) currentLocation(context, answer) else answer(null)
    }

    val prefs = remember { context.getSharedPreferences("map", Context.MODE_PRIVATE) }
    val map = remember {
        val camera = prefs.getString("camera", null)
        if (model.mapType.isEmpty()) {
            model.mapType = prefs.getString("type", null).orEmpty()
            model.labels = prefs.getBoolean("labels", true)
        }
        MapController(activity).also { map ->
            map.restore(camera)
            // With nowhere to return to, start where the user is if we may know that.
            if (camera == null && hasLocationPermission(context)) {
                currentLocation(context) { here -> if (here != null) map.goTo(here) }
            }
        }
    }
    val moving = rememberCoroutineScope()
    val sheet = remember { SheetState(moving) }
    var tracking by remember { mutableStateOf(Tracking.Off) }
    val library = model.library

    // Counts touches on the map during navigation.
    var gestures by remember { mutableIntStateOf(0) }
    SideEffect {
        map.onPlaceTap = { index ->
            if (model.destination == null) model.places.getOrNull(index)?.let(model::select)
        }
        map.onRouteTap = { index -> if (!model.navigating) model.selectedRoute = index }
        map.onGesture = {
            if (model.navigating) {
                gestures++
                model.following = false
                // At once, so that the next frame does not pull the map out of the fingers.
                map.following = false
            }
        }
        map.onTracking = {
            tracking = it
            // Out of the way, so that there is room ahead.
            if (it == Tracking.Heading) sheet.go(Stop.Low)
        }
        map.onHold = { at ->
            if (!model.navigating && model.destination == null) {
                model.select(Coordinates.place(at, "Dropped Pin"))
            }
        }
        map.onLoadFailed = { model.error = MAP_FAILED }
        map.onLabelTap = { name, at, icon ->
            if (!model.navigating && model.destination == null) model.open(name, at, icon)
        }
        // It tries again by itself, so an earlier failure may no longer hold.
        map.onLoaded = { if (model.error == MAP_FAILED) model.error = null }
    }
    DisposableEffect(map) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> map.start()
                Lifecycle.Event.ON_RESUME -> {
                    locationOn = locationEnabled(context)
                    locationAllowed = hasLocationPermission(context)
                }
                Lifecycle.Event.ON_STOP -> {
                    map.stop()
                    val edit = prefs.edit().putString("type", model.mapType).putBoolean("labels", model.labels)
                    map.camera()?.let { edit.putString("camera", it) }
                    edit.apply()
                }
                else -> {}
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            map.close()
        }
    }

    val type = MapType.entries.firstOrNull { it.id == model.mapType } ?: MapType.Default
    LaunchedEffect(type, dark, model.labels) { map.look(dark, type, model.labels) }

    // Look Around at the middle of the map, asked for once it has come to rest.
    var scene by remember { mutableStateOf<Panorama?>(null) }
    var lookingAt by remember { mutableStateOf<Panorama?>(null) }
    LaunchedEffect(map) {
        snapshotFlow { map.street }.collectLatest { at ->
            if (at == null) {
                scene = null
                return@collectLatest
            }
            delay(700)
            scene = try {
                lookAround(at, LOOK_AROUND_REACH)
            } catch (e: IOException) {
                // Without a connection there is nothing to offer.
                null
            }
        }
    }

    val navigating = model.navigating
    val destination = model.destination
    val selected = model.selected
    val places = model.places
    val routes = model.routes
    val route = routes.getOrNull(model.selectedRoute)

    var modes by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    val showing = when {
        modes -> Showing.Modes
        destination != null -> Showing.Directions
        selected != null -> Showing.Place
        else -> Showing.Home
    }
    val window = LocalWindowInfo.current.containerSize
    // On a tablet the sheet stands at the side.
    val wide = with(density) { window.width.toDp() } >= 700.dp
    val under = maxOf(WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 6.dp, 20.dp)
    val over = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // These sheets are only as tall as what is in them.
    var fitted by remember(showing) { mutableIntStateOf(0) }
    val stops = with(density) {
        val full = window.height - (over + 10.dp).toPx()
        val low = (if (showing == Showing.Home) 70.dp else 74.dp) + under
        // No higher than what is on it, or there would be nothing but room under it.
        fun upTo(middle: Float): Map<Stop, Float> {
            val tall = if (fitted == 0 || showing == Showing.Home && (searching || places.isNotEmpty())) full
                else minOf(fitted.toFloat(), full)
            val stops = mapOf(Stop.Low to low.toPx(), Stop.Middle to middle)
            return if (tall > middle + 1) stops + (Stop.Full to tall) else stops
        }
        when (showing) {
            Showing.Home -> upTo(window.height * 0.47f)
            Showing.Place -> upTo(window.height * 0.5f)
            Showing.Directions -> mapOf(Stop.Low to low.toPx(), Stop.Middle to minOf(fitted + under.toPx() - 14.dp.toPx(), full))
            Showing.Modes -> mapOf(Stop.Middle to minOf(fitted + under.toPx() - 14.dp.toPx(), full))
        }
    }
    val fits = showing == Showing.Home || showing == Showing.Place || fitted > 0
    LaunchedEffect(showing) {
        searching = false
        focus.clearFocus()
    }
    LaunchedEffect(showing, stops, fits) { if (fits) sheet.rest(stops) }
    LaunchedEffect(showing, fits) { if (fits) sheet.go(Stop.Middle) }
    // Pulling the sheet down puts the keyboard away.
    LaunchedEffect(sheet.stop) { if (sheet.stop != Stop.Full) focus.clearFocus() }
    // Fully open, the sheet leaves no map to speak of, and it stays as it was.
    val covered = if (wide) 0 else (stops[Stop.Low].takeIf { sheet.stop == Stop.Low } ?: stops.getValue(Stop.Middle)).toInt()
    SideEffect {
        with(density) {
            if (navigating) map.leave(0, (over + 150.dp).roundToPx(), 130.dp.roundToPx())
            else map.leave(if (wide) SIDEBAR.roundToPx() else 0, over.roundToPx(), covered)
        }
    }

    LaunchedEffect(places, selected, destination, model.stops) {
        map.showPlaces(
            when {
                destination != null -> model.stops + destination
                places.isNotEmpty() -> places
                else -> listOfNotNull(selected)
            }, destination ?: selected)
    }
    LaunchedEffect(routes, model.selectedRoute) { map.showRoutes(routes, model.selectedRoute) }
    // Move the camera when there is something new to look at, but never away from navigation.
    LaunchedEffect(places) { if (places.isNotEmpty()) map.fit(places.map { it.location }) }
    LaunchedEffect(selected?.location) {
        if (selected != null) map.goTo(selected.location, if (map.zoom() >= 14) map.zoom() else 16.0)
        model.time(map.userLocation())
    }
    LaunchedEffect(routes, fits) {
        if (!navigating && fits && routes.isNotEmpty()) {
            map.fit(routes.flatMap { it.points }.map { LatLon(it.lat, it.lng) })
        }
    }
    LaunchedEffect(locationAllowed, navigating) {
        map.showUserLocation(locationAllowed && !navigating)
    }

    // Keep the screen on while navigating.
    DisposableEffect(navigating) {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (navigating) activity.window.addFlags(flag)
        onDispose { activity.window.clearFlags(flag) }
    }

    // Held outside Compose's state: nothing on screen is drawn from these.
    val last = remember { LastFix() }
    // Whether the map turns with the phone during navigation. It starts by following the road:
    // a compass swings the map about, and the phone may be mounted at any angle.
    var headingUp by remember(navigating, model.mode) { mutableStateOf(false) }
    // On foot the compass is also listened to, for the direction while standing.
    val compassWanted = navigating && (headingUp || model.mode == "walking")
    DisposableEffect(compassWanted, headingUp) {
        map.headingUp = headingUp
        val listener = { heading: Float -> map.facing = heading.toDouble() }
        if (compassWanted) map.compass.add(listener)
        onDispose {
            map.compass.remove(listener)
            map.facing = null
        }
    }
    // The arrow button, and the arrow on the map: into turning with the phone, and out again.
    // After the map was dragged away, the first press only comes back.
    var overview by remember(navigating) { mutableStateOf(false) }
    fun toggleHeading() {
        overview = false
        if (model.following) headingUp = !headingUp
        model.following = true
    }
    SideEffect { map.onPuckTap = { if (model.navigating) toggleHeading() } }
    LaunchedEffect(headingUp, model.following) {
        if (!navigating) return@LaunchedEffect
        map.following = model.following
        if (model.following) map.recentre()
    }
    // A map that was dragged away comes back by itself, counting from the last touch.
    LaunchedEffect(navigating, model.following, gestures, overview) {
        if (navigating && !model.following && !overview) {
            delay(PositionController.NOT_FOLLOW_MS)
            model.following = true
        }
    }
    // Also covers navigation ending through the back gesture.
    LaunchedEffect(navigating) {
        if (!navigating && last.fix != null) {
            last.fix = null
            map.stopFollowing()
        }
    }

    /** Does something that starts from where the phone is now, or was on the route. */
    fun fromHere(then: (LatLon) -> Unit) = currentLocation(context) { here ->
        val from = here ?: last.fix?.let { LatLon(it.lat, it.lng) }
        if (from != null && model.navigating) then(from)
    }

    var page by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<Place?>(null) }
    // What the offline maps page offers to download as it opens.
    var around by remember { mutableStateOf<Area?>(null) }
    fun edit(place: Place) {
        editing = place
        page = "edit"
    }
    fun showMap() {
        focus.clearFocus()
        searching = false
        page = ""
        sheet.go(Stop.Middle)
    }
    fun open(intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "No app can do that", Toast.LENGTH_SHORT).show()
        }
    }
    /**
     * Where to search around: what is on screen if zoomed into somewhere, else where the
     * user is. The middle of a zoomed-out map is nowhere in particular.
     */
    fun near(answer: (LatLon?) -> Unit) {
        val shown = map.center()
        if (shown != null && map.zoom() >= 11) return answer(shown)
        map.userLocation()?.let { return answer(it) }
        locate { answer(it ?: shown) }
    }
    fun search(text: String) {
        if (text.isBlank()) return
        // A point is where it is, wherever the user may be.
        if (Coordinates.read(text) != null) {
            showMap()
            return model.search(text, null)
        }
        near { at ->
            showMap()
            model.search(text, at)
        }
    }
    fun choose(place: Place) {
        showMap()
        model.select(place)
    }
    fun pick(saveAs: String) {
        model.clear()
        model.saving = saveAs
        page = ""
        searching = true
        sheet.go(Stop.Full)
    }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        it.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            ?.let(::search)
    }

    fun share(what: String, link: String) = open(Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), "Share $what"))
    fun link(place: Place) = "https://maps.apple.com/?ll=${place.location}&q=${Uri.encode(place.name)}"

    val act = object : HomeActions {
        override fun type(text: String) {
            // Never asks for permission: that would interrupt the typing.
            model.type(text, if (map.zoom() >= 11) map.center() else map.userLocation() ?: map.center())
        }
        override fun search(text: String) = search(text)
        override fun voice() = try {
            voice.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "No voice input on this phone", Toast.LENGTH_SHORT).show()
        }
        override fun category(label: String) = near { at ->
            showMap()
            if (at != null) model.category(label, at)
            else model.error = "Turn on location, or zoom in to an area"
        }
        override fun open(place: Place) = choose(place)
        override fun shortcut(which: String) {
            val known = when (which) { "home" -> library.home; "work" -> library.work; else -> null }
            if (known != null) choose(known) else pick(which)
        }
        override fun directions(place: Place) = locate {
            choose(place)
            model.directions(place, it)
        }
        override fun allPlaces() { page = "places" }
        override fun allRecents() { page = "recents" }
        override fun shareLocation() = locate { here ->
            if (here == null) model.error = "Can't find your location"
            else share("My Location", link(Place("", "My Location", "", here)))
        }
        override fun markLocation() = locate { here ->
            if (here == null) model.error = "Can't find your location"
            else choose(Coordinates.place(here)
                .also { if (!library.isFavourite(it)) library.toggleFavourite(it) })
        }
        override fun edit(place: Place) = edit(place)
        override fun offline() {
            around = null
            page = "offline"
        }
        override fun preferences() { page = "preferences" }
    }

    BackHandler(enabled = modes || searching || model.canGoBack || sheet.stop == Stop.Full) {
        when {
            modes -> modes = false
            searching -> {
                if (model.saving != null || places.isEmpty()) model.clear()
                showMap()
            }
            model.canGoBack -> model.back()
            else -> sheet.go(Stop.Middle)
        }
    }

    val behind = rememberBehind()
    SideEffect { map.view.onFrame = { behind.frame++ } }
    LaunchedEffect(map) { if (!map.works) model.error = "This phone can't draw the map: it has no Vulkan" }
    val icons = remember<IconSource> {
        { name, night ->
            val picture = if (Photos.isPhoto(name)) withContext(Dispatchers.IO) { Photos.load(context, name) }
            else map.view.icon(name, night)
            picture?.asImageBitmap()
        }
    }
    // Pictures of the ground are dark, and what lies over them is too: light glass turns muddy on them, and the
    // dark writing of the status bar is lost.
    val overPictures = type == MapType.Satellite
    // Look Around covers the whole screen with a picture too.
    val onPicture = (overPictures && page.isEmpty()) || lookingAt != null
    LaunchedEffect(onPicture, dark) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        val light = !dark && !onPicture
        bars.isAppearanceLightStatusBars = light
        bars.isAppearanceLightNavigationBars = light
    }
    CompositionLocalProvider(
        LocalBehind provides behind, LocalIcons provides icons, LocalDark provides if (overPictures) true else null,
    ) { Box(Modifier.fillMaxSize()) {
        // No keyboard padding: resizing the map under the keyboard makes it redraw.
        Box(Modifier.fillMaxSize().behindGlass(behind)) {
            AndroidView(factory = { map.view }, modifier = Modifier.fillMaxSize())
        }

        if (navigating && route != null && destination != null) {
            NavigationOverlay(
                route = route,
                to = destination,
                stops = model.stops,
                mode = model.mode,
                imperial = imperial(),
                following = model.following,
                rerouting = model.rerouting,
                headingUp = headingUp,
                onHeading = ::toggleHeading,
                tilted = map.tilted,
                onTilt = map::toggleTilt,
                spoken = library.spoken,
                onSpoken = { library.spoken = it },
                onFix = { fix ->
                    last.fix = fix
                    map.navigate(fix, model.mode)
                    fix.along?.let(model::reached)
                    val now = SystemClock.elapsedRealtime()
                    if (fix.offRoute && !model.rerouting && now - last.reroutedAt > 5_000) {
                        last.reroutedAt = now
                        currentLocation(context) { here ->
                            if (here != null && model.navigating) model.reroute(here)
                        }
                    }
                },
                onOverview = { along ->
                    overview = true
                    model.following = false
                    map.overview(route.points.filter { it.offset >= along }.map { LatLon(it.lat, it.lng) })
                },
                onAddStop = { page = "stop" },
                onRemoveStop = { stop -> fromHere { model.removeStop(stop, it) } },
                onEnd = model::endNavigation,
            )
        } else {
            // They go up and down with the sheet, and fade before it covers them.
            fun seen() = if (wide) 1f else (1 - 4 * sheet.between(Stop.Middle, Stop.Full)).coerceIn(0f, 1f)
            fun Modifier.above() = offset {
                IntOffset(0, -(if (wide) under.toPx() else sheet.height + 12.dp.toPx()).toInt())
            }
            // Where north is, the view from the side and Look Around on the left; the map and the user on the right.
            Column(
                Modifier.align(Alignment.BottomStart).above().padding(start = (if (wide) SIDEBAR else 0.dp) + 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CompassButton({ map.bearing }, map::northUp, ::seen)
                Box(
                    Modifier.glass(24.dp, ::seen).pressable(map::toggleTilt).size(48.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(if (map.tilted) "2D" else "3D", size = 19.sp, weight = FontWeight.SemiBold) }
                scene?.let { found ->
                    Box(
                        Modifier.glass(24.dp, ::seen).pressable({ lookingAt = found }).size(48.dp),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Binoculars, "Look Around", size = 27.dp) }
                }
            }
            Column(Modifier.align(Alignment.BottomEnd).above().padding(end = 20.dp).glass(24.dp, ::seen)) {
                MapButton(Icons.Globe, "Map modes", ink()) { modes = true }
                MapButton(
                    // As Apple has it: hollow, then filled while following, then upright while turning too.
                    when (tracking) {
                        Tracking.Off -> Icons.Location
                        Tracking.Follow -> Icons.Located
                        Tracking.Heading -> Icons.HeadingUp
                    },
                    "My location", ink(),
                ) {
                    withLocation { granted ->
                        if (granted) {
                            map.showUserLocation(true)
                            map.cycleTracking()
                        }
                    }
                }
            }

            val room = with(density) { window.height.toDp() } - over - 10.dp
            MapSheet(sheet, under, if (wide) SIDEBAR else Dp.Unspecified, room) {
                key(showing) {
                    @Composable
                    fun fitting(content: @Composable ColumnScope.() -> Unit) = Column(
                        Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                            .onSizeChanged { fitted = it.height },
                        content = content)
                    when (showing) {
                        Showing.Home -> HomeSheet(
                            sheet, library, model.query,
                            placeholder = when (model.saving) {
                                "home" -> "Your home address"
                                "work" -> "Your work address"
                                "favourite" -> "Add a place"
                                else -> "Search Maps"
                            },
                            searching = searching,
                            onSearching = { on ->
                                if (on) {
                                    searching = true
                                    sheet.go(Stop.Full)
                                } else {
                                    model.clear()
                                    showMap()
                                }
                            },
                            suggestions = model.suggestions, results = places, from = map.userLocation(),
                            bottom = under, act = act, onHeight = { fitted = it },
                        )
                        Showing.Place -> selected?.let { place ->
                            PlaceCard(
                                place,
                                details = model.details?.takeIf { it.id == place.id },
                                distance = map.userLocation()
                                    ?.let { formatDistance(distanceMeters(it, place.location), imperial()) },
                                mode = library.travelMode, seconds = model.seconds, bottom = under,
                                pinned = library.isFavourite(place),
                                onDirections = { locate { model.directions(place, it) } },
                                onDownload = {
                                    around = areaAround(place)
                                    page = "offline"
                                },
                                onPin = { library.toggleFavourite(place) },
                                onShare = { share(place.name, link(place)) },
                                onClose = { if (places.isEmpty()) model.clear() else model.deselect() },
                                onLink = { open(Intent(Intent.ACTION_VIEW, Uri.parse(it))) },
                                onNearby = model::openNearby,
                                onHeight = { fitted = it },
                            )
                        }
                        Showing.Directions -> destination?.let { to ->
                            fitting {
                                fun avoid(name: String, on: Boolean, set: (Boolean) -> Unit) =
                                    Choice((if (on) "✓ " else "") + "Avoid $name") {
                                        set(!on)
                                        model.changeMode(model.mode)
                                    }
                                DirectionsPanel(
                                    to, routes, model.selectedRoute, model.mode, imperial(), finding = model.loading,
                                    clock = { DateFormat.getTimeFormat(context)
                                        .format(java.util.Date(System.currentTimeMillis() + it * 1000L)) },
                                    options = if (model.mode != "driving") emptyList() else listOf(
                                        avoid("Tolls", library.avoidTolls) { library.avoidTolls = it },
                                        avoid("Highways", library.avoidHighways) { library.avoidHighways = it }),
                                    onMode = model::changeMode,
                                    onSelect = { model.selectedRoute = it },
                                    onStart = {
                                        withLocation { hasAny ->
                                            if (hasAny && context.checkSelfPermission(
                                                    Manifest.permission.ACCESS_FINE_LOCATION) ==
                                                PackageManager.PERMISSION_GRANTED
                                            ) model.startNavigation()
                                            else Toast.makeText(
                                                context, "Navigation needs precise location", Toast.LENGTH_LONG).show()
                                        }
                                    },
                                    onSteps = { page = "steps" },
                                    onShare = {
                                        share("Directions", "https://maps.apple.com/?daddr=${to.location}&q=${Uri.encode(to.name)}")
                                    },
                                    onClose = model::closeDirections,
                                )
                            }
                        }
                        Showing.Modes -> fitting {
                            MapModes(
                                type, { model.mapType = it.id }, model.labels, { model.labels = it },
                                onCredits = { open(Intent(Intent.ACTION_VIEW, Uri.parse(APPLE_CREDITS))) },
                            ) { modes = false }
                        }
                    }
                }
            }
            if (showing == Showing.Place && selected != null) Box(
                Modifier.align(Alignment.BottomStart)
                    .then(if (wide) Modifier.width(SIDEBAR) else Modifier.fillMaxWidth())
                    .graphicsLayer {
                        val up = sheet.between(Stop.Low, Stop.Middle)
                        alpha = up
                        translationY = (1 - up) * size.height
                    }.padding(bottom = under),
                contentAlignment = Alignment.Center,
            ) {
                PlaceBar(
                    library.isFavourite(selected), { library.toggleFavourite(selected) },
                    add = listOfNotNull(
                        if (library.isFavourite(selected)) null
                        else Choice("Add to Places", Icons.Star) { library.toggleFavourite(selected) },
                        Choice("Set as Home", Icons.Home) { library.saveHome(selected) },
                        Choice("Set as Work", Icons.Work) { library.saveWork(selected) },
                    ),
                    choices = listOf(
                        Choice("Edit", Icons.Edit) { edit(selected) },
                        Choice("Share", Icons.Share) { share(selected.name, link(selected)) },
                    ))
            }
        }

        Column(
            Modifier.fillMaxWidth().statusBarsPadding().padding(top = if (navigating) 190.dp else 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedVisibility(
                !navigating && (!locationAllowed || !locationOn) && sheet.stop != Stop.Full,
                enter = appear, exit = vanish,
            ) {
                Row(
                    Modifier.glass(22.dp)
                        .pressable({
                            if (!locationAllowed) withLocation {}
                            else open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                        })
                        .height(44.dp).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Location Services Is Off", size = 15.sp, weight = FontWeight.SemiBold)
                    Icon(Icons.Chevron, null, color = secondaryInk(), size = 20.dp)
                }
            }
            AnimatedVisibility(model.loading && destination == null, enter = appear, exit = vanish) {
                Box(Modifier.padding(top = 8.dp).glass(20.dp).padding(horizontal = 18.dp, vertical = 10.dp)) {
                    Text("Searching…", size = 15.sp, weight = FontWeight.Medium)
                }
            }
            // What it said stays while it goes away.
            var said by remember { mutableStateOf("") }
            model.error?.let { said = it }
            AnimatedVisibility(model.error != null, enter = appear, exit = vanish) {
                val message = said
                ErrorCard(
                    message,
                    onRetry = if (message == MAP_FAILED) {
                        {
                            model.error = null
                            map.reload()
                        }
                    } else null,
                    onDismiss = { model.error = null },
                )
            }
        }

        val close = { page = "" }
        val here = map.userLocation()
        // Pages cover the map, and are light or dark as the phone is.
        CompositionLocalProvider(LocalDark provides null) { when (page) {
            "places" -> PlacesPage(
                "Places", listOfNotNull(library.home, library.work) + library.favourites,
                "Places you add appear here. Press and hold on the map to choose any spot.",
                here, close, ::choose) { choices(library, it, act) }
            "recents" -> PlacesPage("Recents", library.recents, "Places you look at appear here.", here, close,
                ::choose) { choices(library, it, act) }
            "preferences" -> PreferencesPage(
                library,
                onSettings = {
                    open(Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)))
                },
                onAbout = { page = "about" }, onClose = close)
            "offline" -> OfflinePage(
                remember { OfflineLibrary.of(context) }, model::areas,
                onShow = { area ->
                    showMap()
                    map.fit(listOf(LatLon(area.box.south, area.box.west), LatLon(area.box.north, area.box.east)))
                },
                onDownload = {
                    // Without it the download goes on all the same, only without telling.
                    if (Build.VERSION.SDK_INT >= 33) askNotices.launch(Manifest.permission.POST_NOTIFICATIONS)
                }, onClose = close, picked = around)
            "edit" -> editing?.let { place ->
                EditPage(
                    place,
                    saved = library.isFavourite(place) || library.home?.location == place.location ||
                        library.work?.location == place.location,
                    onSave = { name, note, icon ->
                        model.edit(place, name, note, icon)
                        focus.clearFocus()
                        page = ""
                    },
                    onRemove = {
                        library.remove(place)
                        focus.clearFocus()
                        page = ""
                    },
                    onClose = close)
            }
            "about" -> AboutPage(context, close) { open(Intent(Intent.ACTION_VIEW, Uri.parse(it))) }
            "stop" -> if (navigating) AddStopPage(
                library, last.fix?.let { LatLon(it.lat, it.lng) } ?: here, model::lookUp,
                onAdd = { stop ->
                    focus.clearFocus()
                    page = ""
                    fromHere { model.addStop(stop, it) }
                }, onClose = close)
            "steps" -> if (route != null && destination != null) StepsPage(route, destination, imperial(), close)
        } }

        // Last, so that it is over everything and its back gesture comes first.
        lookingAt?.let { LookAroundViewer(it, { lookingAt = null }, Modifier.fillMaxSize()) }
    } }
}

// What comes over the map drops in and fades out.
private val appear = fadeIn() + slideInVertically(spring(dampingRatio = 0.8f)) { -it / 2 }
private val vanish = fadeOut() + slideOutVertically { -it / 2 }

/** Some ten kilometres around a place, to keep for when there is no connection. */
private fun areaAround(place: Place): Area {
    val (lat, lon) = place.location
    val up = 0.045
    val aside = up / cos(Math.toRadians(lat)).coerceAtLeast(0.1)
    return Area(
        "around:${place.location}", place.name, "The area around it",
        com.darwinmaps.app.map.Box(lat - up, (lon - aside + 540) % 360 - 180, lat + up, (lon + aside + 540) % 360 - 180))
}

private fun locationEnabled(context: Context): Boolean {
    val manager = context.getSystemService(LocationManager::class.java) ?: return false
    return manager.getProviders(true).any { it != LocationManager.PASSIVE_PROVIDER }
}

private fun hasLocationPermission(context: Context) =
    context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

@Composable
private fun ErrorCard(message: String, onRetry: (() -> Unit)?, onDismiss: () -> Unit) {
    Row(
        Modifier.padding(horizontal = 12.dp, vertical = 8.dp).widthIn(max = 460.dp).fillMaxWidth()
            .glass(30.dp).padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(message, Modifier.weight(1f), size = 15.sp, weight = FontWeight.Medium)
        if (onRetry != null) CapsuleButton("Try Again", onClick = onRetry)
        RoundButton(Icons.Close, "Dismiss", onClick = onDismiss)
    }
}
