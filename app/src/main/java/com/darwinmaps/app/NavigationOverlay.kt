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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Date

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
    mode: String,
    imperial: Boolean,
    following: Boolean,
    rerouting: Boolean,
    headingUp: Boolean,
    onHeading: () -> Unit,
    tilted: Boolean,
    onTilt: () -> Unit,
    spoken: Boolean,
    onFix: (Guidance) -> Unit,
    onRecenter: () -> Unit,
    /** Shows what is left of the route, from so many metres along it. */
    onOverview: (Double) -> Unit,
    onSteps: () -> Unit,
    onEnd: () -> Unit,
) {
    val context = LocalContext.current
    var guidance by remember { mutableStateOf<Guidance?>(null) }
    var muted by remember { mutableStateOf(!spoken) }
    var speed by remember { mutableFloatStateOf(0f) }
    val navigator = remember(route) { Navigator(route, mode, imperial) }
    val latestOnFix by rememberUpdatedState(onFix)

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

    DisposableEffect(navigator) {
        val manager = context.getSystemService(LocationManager::class.java)!!
        fun show(update: Guidance) {
            guidance = update
            val text = update.speak
            if (!muted && text != null) {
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
    val overview = !following
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
        // The turn is on dark glass in both themes, as in Apple Maps.
        CompositionLocalProvider(LocalDark provides true) {
            Column(
                Modifier.align(Alignment.TopStart).widthIn(max = 460.dp).fillMaxWidth()
                    .glass(34.dp, tint = Color(0xFF101114), cover = 0.72f).animateContentSize(),
            ) {
                val message = when {
                    now == null -> "Waiting for GPS…"
                    rerouting -> "Rerouting…"
                    now.arrived -> "Arrived"
                    else -> null
                }
                if (message != null) {
                    Text(message, Modifier.padding(24.dp), size = 26.sp, weight = FontWeight.SemiBold)
                } else if (now != null) {
                    Row(
                        Modifier.padding(start = 18.dp, end = 20.dp, top = 16.dp, bottom = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TurnIcon(now.next?.type.orEmpty(), 62)
                        Column(Modifier.padding(start = 14.dp)) {
                            Text(formatDistance(now.toNext, imperial), size = 34.sp, weight = FontWeight.Bold)
                            Text(now.next?.instruction ?: "Continue to destination", size = 20.sp,
                                weight = FontWeight.Medium, color = secondaryInk().copy(alpha = 0.85f), lines = 3)
                        }
                    }
                    now.then?.let {
                        Divider(0.dp)
                        Row(Modifier.padding(horizontal = 24.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("Then", size = 17.sp, weight = FontWeight.SemiBold)
                            Spacer(Modifier.width(10.dp))
                            TurnIcon(it.type, 24)
                            Text(it.instruction, Modifier.padding(start = 10.dp), secondaryInk(), 15.sp, lines = 1)
                        }
                    }
                }
            }
        }

        Column(
            Modifier.align(Alignment.BottomStart).widthIn(max = 460.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                if (speed > 0.5f) Column(
                    Modifier.glass(16.dp).size(54.dp, 58.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    val shown = if (imperial) speed * 2.23694f else speed * 3.6f
                    Text("${shown.toInt()}", size = 22.sp, weight = FontWeight.Bold)
                    Text(if (imperial) "mph" else "km/h", size = 11.sp, color = secondaryInk())
                }
                Spacer(Modifier.weight(1f))
                Column(Modifier.glass(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.pressable(onTilt).size(48.dp), contentAlignment = Alignment.Center,
                    ) { Text(if (tilted) "2D" else "3D", weight = FontWeight.SemiBold) }
                    MapButton(if (overview) Icons.Located else Icons.Route,
                        if (overview) "Return to the turns" else "See the whole route") {
                        if (overview) onRecenter() else onOverview(now?.along ?: 0.0)
                    }
                    MapButton(if (headingUp) Icons.Heading else Icons.Location,
                        if (headingUp) "Stop turning with the phone" else "Turn with the phone", onHeading)
                    MapButton(if (muted) Icons.Mute else Icons.Sound, if (muted) "Unmute" else "Mute") {
                        muted = !muted
                        if (muted) voice[0]?.stop()
                    }
                }
            }
            Column(Modifier.glass(34.dp).fillMaxWidth().animateContentSize().padding(horizontal = 14.dp)) {
                var open by remember { mutableStateOf(false) }
                Row(Modifier.pressable({ open = !open }).height(82.dp), verticalAlignment = Alignment.CenterVertically) {
                    val seconds = now?.remainingSeconds ?: route.seconds
                    val clock = DateFormat.getTimeFormat(context)
                        .format(Date(System.currentTimeMillis() + seconds * 1000L))
                    Number(clock.substringBefore(' '), "arrival")
                    val minutes = (seconds + 30) / 60
                    if (minutes < 60) Number("$minutes", "min")
                    else Number("%d:%02d".format(minutes / 60, minutes % 60), "hrs")
                    val left = formatDistance(now?.remainingMeters ?: route.meters, imperial)
                    Number(left.substringBefore(' '), left.substringAfter(' ', ""))
                    Box(Modifier.size(44.dp).background(fill(), PillShape), contentAlignment = Alignment.Center) {
                        val turned by animateFloatAsState(if (open) 180f else 0f, label = "open")
                        Icon(Icons.Up, if (open) "Less" else "More", Modifier.rotate(turned), size = 28.dp)
                    }
                }
                if (open) Row(
                    Modifier.padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CapsuleButton("Details", Modifier.weight(1f), onClick = onSteps)
                    Box(
                        Modifier.pressable(onEnd).size(50.dp).background(AppleRed, PillShape),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Close, "End Route", color = Color.White, size = 28.dp) }
                }
            }
        }
    }
}

/** A large figure over what it counts. */
@Composable
private fun RowScope.Number(figure: String, unit: String) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(figure, size = 26.sp, weight = FontWeight.SemiBold, lines = 1)
        Text(unit, size = 15.sp, color = secondaryInk(), lines = 1)
    }
}
