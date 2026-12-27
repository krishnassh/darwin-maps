package com.darwinmaps.app

import android.annotation.SuppressLint
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private fun Location.toFix() = Fix(
    latitude,
    longitude,
    accuracy.toDouble(),
    speed.toDouble().takeIf { hasSpeed() },
    bearing.toDouble().takeIf { hasBearing() },
    elapsedRealtimeNanos / 1_000_000,
)

/** Turn-by-turn guidance over the map. Runs only while the app is on screen. */
@SuppressLint("MissingPermission")
@Composable
fun NavigationOverlay(
    route: Route,
    to: Place,
    stops: List<Place>,
    mode: String,
    imperial: Boolean,
    following: Boolean,
    rerouting: Boolean,
    headingUp: Boolean,
    /** Comes back to the arrow, or if already there, turns the map with the phone or stops doing so. */
    onHeading: () -> Unit,
    tilted: Boolean,
    onTilt: () -> Unit,
    spoken: Boolean,
    onSpoken: (Boolean) -> Unit,
    onFix: (Guidance) -> Unit,
    /** Shows what is left of the route, from so many metres along it. */
    onOverview: (Double) -> Unit,
    onAddStop: () -> Unit,
    onRemoveStop: (Place) -> Unit,
    onEnd: () -> Unit,
) {
    val context = LocalContext.current
    var guidance by remember { mutableStateOf<Guidance?>(null) }
    var speed by remember { mutableFloatStateOf(0f) }
    val navigator = remember(route) { Navigator(route, mode, imperial) }
    val latestOnFix by rememberUpdatedState(onFix)
    val aloud by rememberUpdatedState(spoken)

    val voice = remember { arrayOfNulls<TextToSpeech>(1) }
    // The first prompt can come before the voice is ready, so it waits for it.
    val unsaid = remember { arrayOfNulls<String>(1) }
    DisposableEffect(Unit) {
        voice[0] = TextToSpeech(context) {
            unsaid[0]?.let { text -> voice[0]?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "prompt") }
            unsaid[0] = null
        }
        onDispose { voice[0]?.shutdown() }
    }
    LaunchedEffect(spoken) {
        if (spoken) return@LaunchedEffect
        unsaid[0] = null
        voice[0]?.stop()
    }

    DisposableEffect(navigator) {
        val manager = context.getSystemService(LocationManager::class.java)!!
        fun show(update: Guidance) {
            guidance = update
            val text = update.speak
            if (aloud && text != null) {
                val said = voice[0]?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "prompt")
                if (said != TextToSpeech.SUCCESS) unsaid[0] = text
            }
            latestOnFix(update)
        }
        // On wheels, the position between readings is guessed.
        val handler = Handler(Looper.getMainLooper())
        var before: Fix? = null
        var latest: Fix? = null
        var guesses = 0
        val guess = object : Runnable {
            override fun run() {
                val from = before ?: return
                val to = latest ?: return
                val after = ++guesses * Extrapolator.PERIOD_MS
                if (after >= Extrapolator.MAX_MS || !Extrapolator.good(from, to)) return
                show(navigator.update(Extrapolator.extrapolate(from, to, after)))
                handler.postDelayed(this, Extrapolator.PERIOD_MS)
            }
        }

        // Don't wait for a new fix: start from where the phone last was, if that was just now,
        // and otherwise from the start of the route, which was asked for from here.
        val known = manager.getProviders(true)
            .mapNotNull { manager.getLastKnownLocation(it) }
            .filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 120e9 }
            .minByOrNull { it.accuracy }
        show(navigator.update(
            known?.toFix() ?: Fix(route.points.first().lat, route.points.first().lng)))

        var last = known
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                // GPS is taken at its word; the others must say how accurate they are.
                if (location.provider != LocationManager.GPS_PROVIDER && location.accuracy <= 0f) {
                    return
                }
                // Rough network positions only count while GPS has nothing better.
                val previous = last
                if (previous != null && !betterFix(
                        location.accuracy, location.elapsedRealtimeNanos, location.speed,
                        previous.accuracy, previous.elapsedRealtimeNanos, previous.speed,
                    )
                ) return
                last = location
                speed = location.speed
                val fix = location.toFix()
                handler.removeCallbacks(guess)
                before = latest
                latest = fix
                guesses = 0
                show(navigator.update(fix))
                if (mode != "walking") handler.postDelayed(guess, Extrapolator.PERIOD_MS)
            }

            // Needed on Android 10 and older, where these have no default.
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Unused")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        // "fused" is there from Android 12.
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused")
            .filter { it in manager.allProviders }
            .forEach { manager.requestLocationUpdates(it, 100L, 0f, listener) }
        onDispose {
            handler.removeCallbacks(guess)
            manager.removeUpdates(listener)
        }
    }

    val now = guidance
    // The list of turns comes down from the banner, and the bar below pulls up. One at a time.
    var listed by remember { mutableStateOf(false) }
    var pulled by remember { mutableStateOf(false) }
    BackHandler(listed || pulled) {
        listed = false
        pulled = false
    }
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
        Column(
            Modifier.align(Alignment.BottomStart).widthIn(max = 460.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!pulled) Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.Bottom) {
                GlassButton(
                    when {
                        !following -> Icons.Location
                        headingUp -> Icons.Heading
                        else -> Icons.Located
                    },
                    when {
                        !following -> "Return to the turns"
                        headingUp -> "Stop turning with the phone"
                        else -> "Turn with the phone"
                    },
                    color = AppleBlue, size = 56.dp, onClick = onHeading,
                )
                Spacer(Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (speed > 0.5f) Column(
                        Modifier.glass(16.dp).size(54.dp, 58.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                    ) {
                        val shown = if (imperial) speed * 2.23694f else speed * 3.6f
                        Text("${shown.toInt()}", size = 22.sp, weight = FontWeight.Bold)
                        Text(if (imperial) "mph" else "km/h", size = 11.sp, color = secondaryInk())
                    }
                    Box(
                        Modifier.glass(22.dp).pressable(onTilt).size(44.dp), contentAlignment = Alignment.Center,
                    ) { Text(if (tilted) "2D" else "3D", size = 15.sp, weight = FontWeight.SemiBold) }
                }
            }
            RouteSheet(
                pulled,
                { open ->
                    pulled = open
                    if (open) listed = false
                },
                seconds = now?.remainingSeconds ?: route.seconds,
                meters = now?.remainingMeters ?: route.meters,
                imperial = imperial,
            ) {
                Group(color = fill()) {
                    stops.forEach { stop ->
                        StopRow(stop) { RoundButton(Icons.Close, "Remove ${stop.name}") { onRemoveStop(stop) } }
                        Divider(70.dp)
                    }
                    StopRow(to, Modifier.row {
                        pulled = false
                        onOverview(now?.along ?: 0.0)
                    }) { Icon(Icons.Route, "See the whole route", color = secondaryInk()) }
                }
                Spacer(Modifier.height(10.dp))
                Group(color = fill()) {
                    ActionRow(Icons.Plus, "Add Stop", AppleBlue, {
                        pulled = false
                        onAddStop()
                    })
                    Divider(64.dp)
                    ActionRow(if (spoken) Icons.Sound else Icons.Mute, "Voice Controls", secondaryInk(),
                        { onSpoken(!spoken) }) { Text(if (spoken) "On" else "Off", color = secondaryInk()) }
                }
                Spacer(Modifier.height(16.dp))
                CapsuleButton("End Route", Modifier.fillMaxWidth().height(58.dp), AppleRed, onEnd)
                Spacer(Modifier.height(14.dp))
            }
        }

        // The turn is on dark glass in both themes, as in Apple Maps, and over all else.
        CompositionLocalProvider(LocalDark provides true) {
            TurnBanner(route, now, rerouting, imperial, listed, Modifier.align(Alignment.TopStart)) { open ->
                listed = open
                if (open) pulled = false
            }
        }
    }
}

/** What to do next. Tapped or pulled down, it lists every turn still to come. */
@Composable
private fun TurnBanner(
    route: Route, now: Guidance?, rerouting: Boolean, imperial: Boolean,
    listed: Boolean, modifier: Modifier, onList: (Boolean) -> Unit,
) {
    val list by rememberUpdatedState(onList)
    val tall = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * 0.55f).toDp() }
    var pull by remember { mutableFloatStateOf(0f) }
    Column(
        modifier.widthIn(max = 460.dp).fillMaxWidth()
            .glass(34.dp, tint = Color(0xFF101114), cover = 0.78f).animateContentSize()
            .draggable(
                rememberDraggableState { pull += it }, Orientation.Vertical,
                onDragStarted = { pull = 0f },
                onDragStopped = { if (pull != 0f) list(pull > 0) },
            )
            .pointerInput(listed) { detectTapGestures { list(!listed) } },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val message = when {
            now == null -> "Waiting for GPS…"
            rerouting -> "Rerouting…"
            now.arrived -> "Arrived"
            now.along == null -> "Proceed to\nthe route"
            else -> null
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 22.dp, end = 20.dp, top = 20.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (message != null) {
                when {
                    now == null || rerouting -> {}
                    now.arrived -> TurnIcon("ARRIVE", 56)
                    else -> Icon(Icons.Proceed, null, size = 62.dp)
                }
                Text(message, Modifier.padding(start = 20.dp), size = 30.sp, weight = FontWeight.Bold)
            } else if (now != null) {
                TurnIcon(now.next?.type.orEmpty(), 62)
                Column(Modifier.padding(start = 16.dp)) {
                    Text(formatDistance(now.toNext, imperial), size = 34.sp, weight = FontWeight.Bold)
                    Text(now.next?.instruction ?: "Continue to destination", size = 22.sp,
                        weight = FontWeight.SemiBold, color = secondaryInk().copy(alpha = 0.85f), lines = 3)
                }
            }
        }
        if (listed) {
            val along = now?.along ?: 0.0
            val ahead = route.steps.filter { it.offset > along }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = tall)) {
                items(ahead.size) { i ->
                    val step = ahead[i]
                    Divider(24.dp)
                    Row(Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TurnIcon(step.type, 34)
                        Column(Modifier.padding(start = 16.dp)) {
                            val before = if (i == 0) along else ahead[i - 1].offset
                            Text(formatDistance(step.offset - before, imperial), size = 19.sp, weight = FontWeight.Bold)
                            Text(step.instruction, size = 16.sp, color = secondaryInk())
                        }
                    }
                }
            }
        } else if (message == null) {
            now?.then?.let {
                Divider(24.dp)
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 11.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Then", size = 17.sp, weight = FontWeight.SemiBold)
                    Spacer(Modifier.width(10.dp))
                    TurnIcon(it.type, 24)
                    Text(it.instruction, Modifier.padding(start = 10.dp), secondaryInk(), 15.sp, lines = 1)
                }
            }
        }
        Grabber(secondaryInk().copy(alpha = 0.3f))
    }
}

/** When, how long and how far. Tapped or pulled up, it shows [more]. */
@Composable
private fun RouteSheet(
    pulled: Boolean, onPull: (Boolean) -> Unit, seconds: Int, meters: Double, imperial: Boolean,
    more: @Composable ColumnScope.() -> Unit,
) {
    val context = LocalContext.current
    val moving = rememberCoroutineScope()
    // How far out it is, from none to all of it.
    val out = remember { Animatable(if (pulled) 1f else 0f) }
    val height = remember { intArrayOf(1) }
    val motion = remember { spring<Float>(dampingRatio = 0.9f, stiffness = 400f) }
    LaunchedEffect(pulled) { out.animateTo(if (pulled) 1f else 0f, motion) }
    val tint = glassTint()
    val cover = glassCover()
    Column(
        Modifier.fillMaxWidth()
            .glass({ RoundedCornerShape((48 - 8 * out.value.coerceIn(0f, 1f)).dp) }, { 1f }, { tint }, { cover })
            .draggable(
                rememberDraggableState { moved ->
                    moving.launch { out.snapTo((out.value - moved / height[0]).coerceIn(0f, 1f)) }
                },
                Orientation.Vertical,
                onDragStopped = { speed ->
                    val open = if (abs(speed) > 500) speed < 0 else out.value > 0.5f
                    onPull(open)
                    out.animateTo(if (open) 1f else 0f, motion)
                },
            )
            // Also keeps touches from the map underneath.
            .pointerInput(pulled) { detectTapGestures { onPull(!pulled) } }
            .padding(horizontal = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Grabber(secondaryInk().copy(alpha = 0.4f))
        Row(Modifier.padding(top = 4.dp, bottom = 18.dp)) {
            val clock = DateFormat.getTimeFormat(context).format(Date(System.currentTimeMillis() + seconds * 1000L))
            Figure(clock.substringBefore(' '), "arrival")
            val minutes = (seconds + 30) / 60
            if (minutes < 60) Figure("$minutes", "min")
            else Figure("%d:%02d".format(minutes / 60, minutes % 60), "hrs")
            val left = formatDistance(meters, imperial)
            Figure(left.substringBefore(' '), left.substringAfter(' ', ""))
        }
        val scroll = rememberScrollState()
        Column(
            Modifier.clipToBounds().layout { measurable, constraints ->
                val whole = measurable.measure(constraints.copy(minHeight = 0))
                height[0] = whole.height.coerceAtLeast(1)
                layout(whole.width, (whole.height * out.value.coerceIn(0f, 1f)).roundToInt()) { whole.place(0, 0) }
            }.verticalScroll(scroll, enabled = scroll.maxValue > 0),
            content = more,
        )
    }
}

@Composable
private fun Grabber(color: Color) =
    Box(Modifier.padding(vertical = 8.dp).size(56.dp, 5.dp).background(color, PillShape))

/** A place on the way, or at the end of it. */
@Composable
private fun StopRow(place: Place, modifier: Modifier = Modifier, end: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlaceIcon(place.icon, 38.dp)
        Text(place.name, Modifier.weight(1f).padding(horizontal = 16.dp), size = 19.sp,
            weight = FontWeight.Medium, lines = 1)
        end()
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector, label: String, color: Color,
    onClick: () -> Unit, end: @Composable () -> Unit = {},
) {
    Row(
        Modifier.row(onClick).fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(38.dp), contentAlignment = Alignment.Center) { Icon(icon, null, color = color, size = 30.dp) }
        Text(label, Modifier.weight(1f).padding(start = 16.dp), size = 19.sp, weight = FontWeight.Medium)
        end()
    }
}

/** A large figure over what it counts. */
@Composable
private fun RowScope.Figure(figure: String, unit: String) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(figure, size = 30.sp, weight = FontWeight.Bold, lines = 1)
        Text(unit, size = 17.sp, color = secondaryInk(), weight = FontWeight.Medium, lines = 1)
    }
}
