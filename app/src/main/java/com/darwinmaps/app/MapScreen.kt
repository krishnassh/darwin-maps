package com.darwinmaps.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import org.maplibre.android.location.CompassListener

private const val MAP_FAILED = "Can't load the map"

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
        if (model.mapType.isEmpty()) model.mapType = prefs.getString("type", null).orEmpty()
        MapController(activity).also { map ->
            map.restore(camera)
            // With nowhere to return to, start where the user is if we may know that.
            if (camera == null && hasLocationPermission(context)) {
                currentLocation(context) { here -> if (here != null) map.goTo(here) }
            }
        }
    }
    var tab by rememberSaveable { mutableStateOf(Tab.Map) }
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
        map.onTracking = { tracking = it }
        map.onHold = { at ->
            if (!model.navigating && model.destination == null) {
                model.select(Place("", "Dropped Pin", "%.5f, %.5f".format(at.lat, at.lon), at))
            }
        }
        map.onLoadFailed = { model.error = MAP_FAILED }
        // MapLibre retries by itself, so an earlier failure may no longer hold.
        map.onLoaded = { if (model.error == MAP_FAILED) model.error = null }
    }
    // The map stops drawing while the app is not on screen.
    DisposableEffect(map) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> map.view.onStart()
                Lifecycle.Event.ON_RESUME -> {
                    map.view.onResume()
                    locationOn = locationEnabled(context)
                    locationAllowed = hasLocationPermission(context)
                }
                Lifecycle.Event.ON_PAUSE -> map.view.onPause()
                Lifecycle.Event.ON_STOP -> {
                    map.view.onStop()
                    val edit = prefs.edit().putString("type", model.mapType)
                    map.camera()?.let { edit.putString("camera", it) }
                    edit.apply()
                }
                else -> {}
            }
        }
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            map.view.onDestroy()
        }
    }

    val style = model.styles.firstOrNull { it.id == model.mapType } ?: model.styles.firstOrNull()
    // The last style used is remembered, so the map needn't wait for the server to start.
    val styleKey = if (dark) "mapStyleDark" else "mapStyleLight"
    val styleUrl = (if (dark) style?.dark else style?.light) ?: prefs.getString(styleKey, null)
    LaunchedEffect(styleUrl) {
        if (styleUrl != null) {
            prefs.edit().putString(styleKey, styleUrl).apply()
            map.setStyle(styleUrl)
        }
    }

    val navigating = model.navigating
    val destination = model.destination
    val selected = model.selected
    val places = model.places
    val routes = model.routes
    val route = routes.getOrNull(model.selectedRoute)
    val height = LocalWindowInfo.current.containerSize.height

    LaunchedEffect(places, selected, destination) {
        map.showPlaces(
            when {
                destination != null -> listOf(destination)
                places.isNotEmpty() -> places
                else -> listOfNotNull(selected)
            })
    }
    LaunchedEffect(routes, model.selectedRoute) { map.showRoutes(routes, model.selectedRoute) }
    // Move the camera when there is something new to look at, but never away from navigation.
    val top = with(density) { 100.dp.roundToPx() }
    LaunchedEffect(places) {
        if (places.isNotEmpty()) map.fit(places.map { it.location }, top, (height * 0.45f).toInt())
    }
    LaunchedEffect(selected) { if (selected != null) map.goTo(selected.location, 16.0) }
    LaunchedEffect(routes) {
        if (!navigating && routes.isNotEmpty()) {
            val points = routes.flatMap { it.points }.map { LatLon(it.lat, it.lng) }
            map.fit(points, top, (height * 0.55f).toInt())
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
        val listener = object : CompassListener {
            override fun onCompassChanged(userHeading: Float) {
                map.facing = userHeading.toDouble()
            }

            override fun onCompassAccuracyChange(compassStatus: Int) {}
        }
        if (compassWanted) map.compass.addCompassListener(listener)
        onDispose {
            map.compass.removeCompassListener(listener)
            map.facing = null
        }
    }
    // The arrow button, and the arrow on the map: into turning with the phone, and out again.
    // After the map was dragged away, the first press only comes back.
    fun toggleHeading() {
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
    LaunchedEffect(navigating, model.following, gestures) {
        if (navigating && !model.following) {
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

    var showLayers by remember { mutableStateOf(false) }
    var showLegal by remember { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    fun showMap() {
        focus.clearFocus()
        tab = Tab.Map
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
        tab = Tab.Search
    }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        it.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            ?.let(::search)
    }

    BackHandler(enabled = model.canGoBack || tab != Tab.Map) {
        if (tab != Tab.Map) {
            model.saving = null
            showMap()
        } else model.back()
    }

    Box(Modifier.fillMaxSize()) {
        // No keyboard padding: resizing the map under the keyboard makes it redraw.
        AndroidView(factory = { map.view }, modifier = Modifier.fillMaxSize())

        if (navigating && route != null) {
            NavigationOverlay(
                route = route,
                mode = model.mode,
                imperial = imperial(),
                following = model.following,
                rerouting = model.rerouting,
                headingUp = headingUp,
                onHeading = ::toggleHeading,
                spoken = library.spoken,
                onFix = { fix ->
                    last.fix = fix
                    map.navigate(fix, model.mode)
                    val now = SystemClock.elapsedRealtime()
                    if (fix.offRoute && !model.rerouting && now - last.reroutedAt > 5_000) {
                        last.reroutedAt = now
                        currentLocation(context) { here ->
                            if (here != null && model.navigating) model.reroute(here)
                        }
                    }
                },
                onRecenter = { model.following = true },
                onEnd = model::endNavigation,
            )
            return@Box
        }

        val bottom = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
            .padding(bottom = BAR_HEIGHT).padding(8.dp).fillMaxWidth()
        when {
            destination != null -> DirectionsPanel(
                routes = routes,
                selected = model.selectedRoute,
                mode = model.mode,
                imperial = imperial(),
                finding = model.loading,
                onMode = model::changeMode,
                onSelect = { model.selectedRoute = it },
                onStart = {
                    withLocation { hasAny ->
                        if (hasAny && context.checkSelfPermission(
                                Manifest.permission.ACCESS_FINE_LOCATION) ==
                            PackageManager.PERMISSION_GRANTED
                        ) model.startNavigation()
                        else Toast.makeText(
                            context, "Navigation needs precise location", Toast.LENGTH_LONG,
                        ).show()
                    }
                },
                onClose = model::closeDirections,
                modifier = bottom,
            )
            selected != null -> PlaceCard(
                selected,
                favourite = library.isFavourite(selected),
                onFavourite = { library.toggleFavourite(selected) },
                onDirections = { locate { model.directions(selected, it) } },
                onClose = { if (places.isEmpty()) model.clear() else model.deselect() },
                modifier = bottom,
            )
            places.isNotEmpty() -> Column(bottom.glass(SheetShape).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(model.query, Modifier.weight(1f).padding(start = 6.dp), size = 20.sp,
                        weight = FontWeight.Bold)
                    CloseButton(model::clear)
                }
                LazyColumn(Modifier.heightIn(max = 220.dp).padding(top = 6.dp)) {
                    items(places.size) {
                        PlaceRow(places[it], map.userLocation(), { model.select(places[it]) })
                    }
                }
            }
            else -> Column(
                Modifier.align(Alignment.BottomEnd).navigationBarsPadding()
                    .padding(end = 14.dp, bottom = BAR_HEIGHT + 8.dp)
                    .glass(PillShape),
            ) {
                ControlButton(Icons.Layers, "Map type") { showLayers = true }
                ControlButton(
                    when (tracking) {
                        Tracking.Off -> Icons.Track
                        Tracking.Follow -> Icons.Tracking
                        Tracking.Heading -> Icons.Compass
                    },
                    "My location",
                ) {
                    withLocation { granted ->
                        if (granted) {
                            map.showUserLocation(true)
                            map.cycleTracking()
                        }
                    }
                }
            }
        }

        if (destination == null && selected == null && places.isEmpty()) {
            Row(
                Modifier.align(Alignment.BottomStart).navigationBarsPadding()
                    .padding(start = 18.dp, bottom = BAR_HEIGHT + 8.dp)
                    .pressable({ showLegal = true }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painterResource(R.drawable.carrot),
                    contentDescription = "Darwin",
                    modifier = Modifier.padding(end = 3.dp, bottom = 2.dp).size(11.dp, 19.dp),
                    colorFilter = ColorFilter.tint(Color.White),
                )
                Text("Maps", size = 16.sp, weight = FontWeight.Bold)
            }
        }

        key(tab) {
            when (tab) {
                Tab.Map -> {}
                Tab.Search -> SearchPage(
                    query = model.query,
                    placeholder = when (model.saving) {
                        "home" -> "Your home address"
                        "work" -> "Your work address"
                        "favourite" -> "Add a place"
                        else -> "Search Maps"
                    },
                    suggestions = model.suggestions,
                    recents = library.recents,
                    from = map.userLocation(),
                    onQueryChange = { text ->
                        // Never asks for permission: that would interrupt the typing.
                        val zoomedIn = map.zoom() >= 11
                        model.type(
                            text, if (zoomedIn) map.center() else map.userLocation() ?: map.center())
                    },
                    onSearch = { search(model.query) },
                    onVoice = {
                        try {
                            voice.launch(
                                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(
                                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
                        } catch (e: ActivityNotFoundException) {
                            Toast.makeText(context, "No voice input on this phone",
                                Toast.LENGTH_SHORT).show()
                        }
                    },
                    onCategory = { label ->
                        near { at ->
                            showMap()
                            if (at != null) model.category(label, at)
                            else model.error = "Turn on location, or zoom in to an area"
                        }
                    },
                    onPlace = ::choose,
                )
                Tab.Saved -> SavedPage(
                    library,
                    from = map.userLocation(),
                    onHome = { library.home?.let(::choose) ?: pick("home") },
                    onWork = { library.work?.let(::choose) ?: pick("work") },
                    onAdd = { pick("favourite") },
                    onPlace = ::choose,
                    onShare = {
                        locate { here ->
                            if (here == null) {
                                showMap()
                                model.error = "Can't find your location"
                            } else open(Intent.createChooser(
                                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(
                                    Intent.EXTRA_TEXT,
                                    "https://maps.apple.com/?ll=$here&q=My%20Location"),
                                "Share My Location"))
                        }
                    },
                    onMark = {
                        locate { here ->
                            showMap()
                            if (here == null) model.error = "Can't find your location"
                            else {
                                val place = Place("", "Marked Location", "$here", here)
                                if (!library.isFavourite(place)) library.toggleFavourite(place)
                                model.select(place)
                            }
                        }
                    },
                )
                Tab.Settings -> SettingsPage(
                    library,
                    onAbout = { showAbout = true },
                    onSettings = {
                        open(Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)))
                    },
                )
            }
        }

        BottomBar(
            tab,
            onSelect = {
                showAbout = false
                if (it != Tab.Search) {
                    focus.clearFocus()
                    model.saving = null
                } else if (tab != Tab.Search) model.clear()
                tab = it
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )

        if (tab == Tab.Map) Column(
            Modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp),
        ) {
            if (!locationAllowed || !locationOn) {
                Row(
                    Modifier.align(Alignment.CenterHorizontally).glass(PillShape)
                        .pressable({
                            if (!locationAllowed) withLocation {}
                            else open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                        })
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Location Services Is Off", size = 15.sp, weight = FontWeight.SemiBold)
                    Icon(Icons.Chevron, null, Modifier.size(14.dp), secondaryInk())
                }
            }
            if (model.loading && destination == null) {
                Box(
                    Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp)
                        .glass(PillShape).padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text("Searching…", size = 15.sp, color = secondaryInk())
                }
            }
            model.error?.let { message ->
                ErrorCard(
                    message,
                    onRetry = if (model.styles.isEmpty() || message == MAP_FAILED) {
                        {
                            model.error = null
                            if (model.styles.isEmpty()) model.loadStyles() else map.reload()
                        }
                    } else null,
                    onDismiss = { model.error = null },
                )
            }
        }

        if (showAbout) {
            AboutPage(
                version = remember {
                    context.packageManager.getPackageInfo(context.packageName, 0)
                        .versionName.orEmpty()
                },
                onClose = { showAbout = false },
                onLink = { open(Intent(Intent.ACTION_VIEW, Uri.parse(it))) },
            )
        }
        if (showLegal) {
            Sheet("Legal", { showLegal = false }) { Text(CREDITS, size = 15.sp) }
        }
        if (showLayers) {
            LayersSheet(model.styles, style?.id, onDismiss = { showLayers = false }) {
                showLayers = false
                model.mapType = it
            }
        }
    }
}

@Composable
private fun ControlButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(Modifier.size(52.dp).pressable(onClick), contentAlignment = Alignment.Center) {
        Icon(icon, description, color = ink())
    }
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
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).glass(SheetShape)
            .padding(start = 20.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(message, Modifier.weight(1f), size = 15.sp)
        if (onRetry != null) CapsuleButton("Try again", color = AppleBlue, onClick = onRetry)
        CloseButton(onDismiss)
    }
}

@Composable
private fun PlaceCard(
    place: Place,
    favourite: Boolean,
    onFavourite: () -> Unit,
    onDirections: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.glass(SheetShape).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(place.name, Modifier.weight(1f), size = 22.sp, weight = FontWeight.Bold)
            CloseButton(onClose)
        }
        if (place.address.isNotBlank()) Text(place.address, size = 15.sp, color = secondaryInk())
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CapsuleButton("Directions", Modifier.weight(1f), AppleBlue, onClick = onDirections)
            CapsuleButton(
                if (favourite) "★ Saved" else "☆ Save", Modifier.weight(1f), onClick = onFavourite)
        }
    }
}

@Composable
private fun LayersSheet(
    styles: List<MapStyle>,
    selected: String?,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    Sheet("Map type", onDismiss) {
        Column(Modifier.clip(GroupShape).background(fill())) {
            styles.forEach { style ->
                Row(
                    Modifier.fillMaxWidth().pressable({ onSelect(style.id) })
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                ) {
                    Text(style.name, Modifier.weight(1f))
                    if (style.id == selected) Text("✓", color = AppleBlue, weight = FontWeight.Bold)
                }
            }
        }
    }
}

