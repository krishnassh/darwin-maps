package com.darwinmaps.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * A page that comes up over everything, with a large name and a button to close it. It is only
 * as tall as what is on it, unless [tall], for one whose content comes and goes.
 */
@Composable
fun Page(title: String, onClose: () -> Unit, tall: Boolean = false, content: LazyListScope.() -> Unit) {
    BackHandler(onBack = onClose)
    val up = remember { Animatable(0f) }
    LaunchedEffect(Unit) { up.animateTo(1f, spring(dampingRatio = 0.9f, stiffness = 380f)) }
    val close by rememberUpdatedState(onClose)
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = (up.value * 2).coerceIn(0f, 1f) }
            .background(Color.Black.copy(alpha = 0.22f))
            .pointerInput(Unit) { detectTapGestures { close() } },
    )
    Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = 10.dp).imePadding(), contentAlignment = Alignment.BottomCenter) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().then(if (tall) Modifier.fillMaxHeight() else Modifier)
                .graphicsLayer { translationY = size.height * (1 - up.value) }
                .clip(RoundedCornerShape(topStart = 38.dp, topEnd = 38.dp)).background(page())
                // Taps must not fall through to what is underneath.
                .pointerInput(Unit) { detectTapGestures {} },
        ) {
            Row(
                Modifier.padding(start = 22.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, Modifier.weight(1f), size = 30.sp, weight = FontWeight.Bold, lines = 1)
                RoundButton(Icons.Close, "Close", onClick = onClose)
            }
            LazyColumn(
                Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp, top = 4.dp,
                    bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                content = content,
            )
        }
    }
}

/** A list of places that fills the screen. */
@Composable
fun PlacesPage(
    title: String, places: List<Place>, empty: String, from: LatLon?, onClose: () -> Unit,
    onPlace: (Place) -> Unit, choices: (Place) -> List<Choice>,
) = Page(title, onClose) {
    item {
        if (places.isEmpty()) Text(empty, Modifier.padding(6.dp), secondaryInk())
        else Group {
            places.forEachIndexed { i, place ->
                if (i > 0) Divider(61.dp)
                PlaceRow(place, from, { onPlace(place) }, choices(place))
            }
        }
    }
}

private val TRAVEL = listOf("driving" to "Driving", "walking" to "Walking", "cycling" to "Cycling")

@Composable
fun PreferencesPage(library: Library, onSettings: () -> Unit, onAbout: () -> Unit, onClose: () -> Unit) =
    Page("Preferences", onClose) {
        item { NightlyNote() }
        item { Label("Preferred Type of Travel") }
        item {
            Group {
                TRAVEL.forEachIndexed { i, (mode, name) ->
                    if (i > 0) Divider(18.dp)
                    Line(name, { library.travelMode = mode }) {
                        if (library.travelMode == mode) Text("✓", color = AppleBlue, weight = FontWeight.Bold)
                    }
                }
            }
        }
        item { Label("Directions") }
        item {
            Group {
                Line("Avoid Tolls", { library.avoidTolls = !library.avoidTolls }) { Switch(library.avoidTolls) }
                Divider(18.dp)
                Line("Avoid Highways", { library.avoidHighways = !library.avoidHighways }) { Switch(library.avoidHighways) }
                Divider(18.dp)
                Line("Spoken Directions", { library.spoken = !library.spoken }) { Switch(library.spoken) }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
        item {
            Group {
                Line("App Permissions", onSettings) { Arrow() }
                Divider(18.dp)
                Line("About", onAbout) { Arrow() }
            }
        }
    }

@Composable
private fun Arrow() = Icon(Icons.Chevron, null, color = secondaryInk().copy(alpha = 0.35f), size = 22.dp)

@Composable
private fun Label(text: String) = Text(
    text, Modifier.padding(start = 18.dp, top = 22.dp, bottom = 8.dp), secondaryInk(), 15.sp, FontWeight.SemiBold)

val CREDITS = "Map data and satellite imagery © Apple and its suppliers. Search, places and routes from " +
    "Apple Maps, with text from Wikipedia (CC BY-SA). When Apple gives no directions, the start and " +
    "end of the journey go to FOSSGIS's Valhalla server instead, whose routes are " +
    "© OpenStreetMap contributors. Not affiliated with Apple."

/** A license that something in the app comes under, and the assets that hold its text. */
private class License(val what: String, val name: String, val files: List<String>)

private val LICENSES = listOf(
    License("Darwin Maps", "GNU GPL v3.0", listOf("licenses/GPL-3.0.txt")),
    License("Organic Maps", "Apache 2.0",
        listOf("licenses/organic-maps-NOTICE.txt", "licenses/organic-maps-LICENSE.txt")),
    License("Inter", "SIL OFL 1.1", listOf("inter-license.txt")),
    License("Material Symbols and Icons", "Apache 2.0", listOf("licenses/organic-maps-LICENSE.txt")),
    License("Backdrop, OkHttp, AndroidX", "Apache 2.0", listOf("licenses/organic-maps-LICENSE.txt")),
)

@Composable
fun AboutPage(context: Context, onClose: () -> Unit, onLink: (String) -> Unit) {
    var reading by remember { mutableStateOf<License?>(null) }
    Page("About", onClose) {
        item {
            Group {
                Line("Made by", { onLink("https://github.com/krishnassh") }) { Text("KrishnaSSH", color = AppleBlue) }
                Divider(18.dp)
                Line("Version", {}) {
                    Text(remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() },
                        color = secondaryInk())
                }
            }
        }
        item { Label("Licenses") }
        item {
            Group {
                LICENSES.forEachIndexed { i, license ->
                    if (i > 0) Divider(18.dp)
                    Line(license.what, { reading = license }) {
                        Text(license.name, color = secondaryInk(), size = 15.sp)
                        Arrow()
                    }
                }
            }
        }
        item {
            Text(
                "Darwin Maps is free software under the GNU General Public License, version 3, " +
                    "and comes with no warranty.\n\n$CREDITS\n\nWriting in Inter, © The Inter Project Authors. " +
                    "Icons from Google's Material Symbols. Glass by Kyant's Backdrop.",
                Modifier.padding(18.dp), secondaryInk(), 13.sp,
            )
        }
    }
    reading?.let { LicensePage(context, it) { reading = null } }
}

/** The whole text of a license. */
@Composable
private fun LicensePage(context: Context, license: License, onClose: () -> Unit) {
    // By paragraphs, so that only what is on the screen has to be laid out.
    val paragraphs = remember(license) {
        license.files.flatMap { file ->
            context.assets.open(file).bufferedReader().use { it.readText() }.split("\n\n")
        }.filter { it.isNotBlank() }
            // The files are wrapped for a wider page than a phone's.
            .map { paragraph -> paragraph.trim().lines().joinToString(" ") { it.trim() } }
    }
    Page(license.what, onClose, tall = true) {
        items(paragraphs.size) { Text(paragraphs[it], Modifier.padding(horizontal = 6.dp, vertical = 6.dp), size = 13.sp) }
    }
}
