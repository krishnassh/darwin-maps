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
    spoken: Boolean,
    onFix: (Guidance) -> Unit,
    onRecenter: () -> Unit,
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

    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
        val now = guidance
        // The turn card is dark in both themes, as in Apple Maps.
        Column(
            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .glass(SheetShape, Color(0xFF1C1C1E).copy(alpha = 0.92f)).padding(20.dp),
        ) {
            val white = Color.White
            if (now == null) {
                Text("Waiting for GPS…", color = white, size = 20.sp)
            } else if (rerouting) {
                Text("Finding a new route…", color = white, size = 20.sp)
            } else if (now.arrived) {
                Text("You have arrived", color = white, size = 28.sp, weight = FontWeight.Bold)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Arrow,
                        null,
                        Modifier.size(48.dp).rotate(turnAngle(now.next?.type.orEmpty())),
                        white,
                    )
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            formatDistance(now.toNext, imperial),
                            color = white,
                            size = 34.sp,
                            weight = FontWeight.Bold,
                        )
                        Text(
                            now.next?.instruction ?: "Continue to destination",
                            color = white,
                            size = 20.sp,
                        )
                    }
                }
                now.then?.let {
                    Text(
                        "Then ${it.instruction}",
                        Modifier.padding(top = 8.dp),
                        color = white.copy(alpha = 0.7f),
                        size = 15.sp,
                    )
                }
            }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!following) {
                Box(Modifier.glass(PillShape)) {
                    CapsuleButton("Re-centre", onClick = onRecenter)
                }
            }
            GlassButton(
                when {
                    !following -> Icons.Track
                    headingUp -> Icons.Compass
                    else -> Icons.Tracking
                },
                if (headingUp) "Stop turning with the phone" else "Turn with the phone",
                onClick = onHeading,
            )
            GlassButton(
                if (muted) Icons.Mute else Icons.Sound,
                if (muted) "Unmute" else "Mute",
                onClick = {
                    muted = !muted
                    if (muted) voice[0]?.stop()
                },
            )
            Row(
                Modifier.fillMaxWidth().glass(PillShape)
                    .padding(start = 26.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    val seconds = now?.remainingSeconds ?: route.seconds
                    val arrival = Date(System.currentTimeMillis() + seconds * 1000L)
                    Text(
                        DateFormat.getTimeFormat(context).format(arrival) + " arrival",
                        size = 20.sp,
                        weight = FontWeight.Bold,
                    )
                    val kmh = if (imperial) speed * 2.23694f else speed * 3.6f
                    Text(
                        formatDuration(seconds) + " · " +
                            formatDistance(now?.remainingMeters ?: route.meters, imperial) +
                            " · ${kmh.toInt()} " + if (imperial) "mph" else "km/h",
                        color = secondaryInk(),
                        size = 15.sp,
                    )
                }
                CapsuleButton("End", color = AppleRed, onClick = onEnd)
            }
        }
    }
}
