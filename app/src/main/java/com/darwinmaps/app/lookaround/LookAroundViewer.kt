package com.darwinmaps.app.lookaround

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.darwinmaps.app.CapsuleButton
import com.darwinmaps.app.Icons
import com.darwinmaps.app.LatLon
import com.darwinmaps.app.PillShape
import com.darwinmaps.app.RoundButton
import com.darwinmaps.app.Text
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Small ones to show something at once, then sharp ones. Older decoders take no more than 2048 pixels. */
private val ZOOMS = intArrayOf(5, if (Build.VERSION.SDK_INT >= 28) 2 else 3)

/**
 * A panorama over the whole screen: drag to look around, pinch to zoom, and step to the next one
 * in the way one looks. It covers what is under it until [onClose].
 */
@Composable
fun LookAroundViewer(start: Panorama, onClose: () -> Unit, modifier: Modifier = Modifier) {
    var panorama by remember(start) { mutableStateOf(start) }
    // In degrees. To begin with, the way the camera travelled.
    var azimuth by remember(start) { mutableFloatStateOf(Math.toDegrees(start.heading).toFloat()) }
    var pitch by remember { mutableFloatStateOf(5f) }
    var fov by remember { mutableFloatStateOf(75f) }
    var surfaces by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var step by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    val context = LocalContext.current
    val view = remember { SphereView(context) { surfaces++ } }
    val lifecycle = (context as ComponentActivity).lifecycle
    DisposableEffect(view, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) view.onResume()
            if (event == Lifecycle.Event.ON_PAUSE) view.onPause()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(panorama, surfaces) {
        if (surfaces == 0) return@LaunchedEffect
        loading = true
        failure = null
        val shown = panorama
        try {
            for (zoom in ZOOMS) {
                coroutineScope {
                    shown.faces.forEachIndexed { index, face ->
                        launch {
                            val file = facePicture(shown, index, zoom)
                            view.show(index, face, withContext(Dispatchers.Default) { decodeHeic(file) })
                        }
                    }
                }
            }
        } catch (e: IOException) {
            failure = e.message
        }
        loading = false
    }

    /** Moves to the nearest panorama in the way one is looking. */
    fun forward() {
        if (step?.isActive == true) return
        step = scope.launch {
            val from = panorama
            val way = Math.toRadians(azimuth.toDouble())
            failure = null
            try {
                // Further each time, over gaps between pictures.
                for (metres in intArrayOf(10, 18, 30)) {
                    val next = lookAround(ahead(from.location, way, metres.toDouble()), within = metres * 0.7)
                    if (next != null && next.id != from.id) {
                        panorama = next
                        return@launch
                    }
                }
                failure = "Nothing further this way"
            } catch (e: IOException) {
                failure = e.message
            }
        }
    }

    BackHandler(onBack = onClose)
    Box(modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ view }, Modifier.fillMaxSize(), update = { it.look(azimuth, pitch, fov) })
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    fov = (fov / zoom).coerceIn(30f, 90f)
                    // What is under the finger stays under it.
                    val degrees = fov / size.height
                    azimuth = (azimuth - pan.x * degrees).mod(360f)
                    pitch = (pitch + pan.y * degrees).coerceIn(-85f, 85f)
                }
            })
        RoundButton(Icons.Close, "Close Look Around", Modifier.statusBarsPadding().padding(16.dp), onClose)
        Column(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val note = failure ?: if (loading) "Loading…" else null
            if (note != null) Caption(note)
            CapsuleButton("Move Forward", color = Color(0xFF007AFF), onClick = ::forward)
            val date = remember(panorama) { DateFormat.getDateInstance().format(Date(panorama.taken)) }
            Caption("$date · © Apple")
        }
    }
}

/** White writing that can be read over any picture. */
@Composable
private fun Caption(text: String) {
    Text(text, Modifier.background(Color(0x99000000), PillShape).padding(horizontal = 12.dp, vertical = 4.dp), Color.White, 13.sp)
}

/** The point some metres from another, near enough for a few dozen. */
internal fun ahead(from: LatLon, azimuth: Double, metres: Double): LatLon {
    val degree = 111_320.0
    return LatLon(
        from.lat + metres * cos(azimuth) / degree,
        from.lon + metres * sin(azimuth) / (degree * cos(Math.toRadians(from.lat))))
}
