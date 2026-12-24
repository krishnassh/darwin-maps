package com.darwinmaps.app

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What a sheet is about, in the middle, between two round buttons. */
@Composable
fun SheetTitle(
    title: String, onClose: () -> Unit, onShare: (() -> Unit)? = null, under: @Composable () -> Unit = {},
) {
    // Low down there is room for one line of it.
    val low = LocalSheet.current?.stop == Stop.Low
    Row(Modifier.withinSheet().fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp)) {
        if (onShare != null) RoundButton(Icons.Share, "Share", onClick = onShare) else Spacer(Modifier.width(44.dp))
        Column(
            Modifier.weight(1f).padding(horizontal = 8.dp).heightIn(min = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(title, size = 20.sp, weight = FontWeight.SemiBold, lines = if (low) 1 else 2, align = TextAlign.Center)
            under()
        }
        RoundButton(Icons.Close, "Close", onClick = onClose)
    }
}

/** The chosen place. */
@Composable
fun ColumnScope.PlaceCard(
    place: Place,
    details: PlaceDetails?,
    distance: String?,
    mode: String,
    /** How long it takes to get there, if known. */
    seconds: Int?,
    bottom: Dp,
    onDirections: () -> Unit,
    onShare: () -> Unit,
    onClose: () -> Unit,
) {
    val links = LocalUriHandler.current
    // A link no app on the phone can open does nothing.
    fun open(url: String) {
        runCatching { links.openUri(url) }
    }
    SheetTitle(place.name, onClose, onShare) {
        val under = details?.category?.ifBlank { null } ?: place.address
        if (under.isNotBlank()) Text(under, size = 15.sp, color = secondaryInk(), lines = 1, align = TextAlign.Center)
    }
    key(place.id, place.location) {
        val scroll = rememberScrollState()
        // Only a sheet that is all the way up can be read further down.
        val stop = LocalSheet.current?.stop
        LaunchedEffect(stop) { if (stop != Stop.Full) scroll.animateScrollTo(0) }
        Column(
            Modifier.weight(1f).fadeTop { scroll.value > 0 }.verticalScroll(scroll)
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = bottom + 90.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tile(travelIcon(mode), seconds?.let(::formatDuration) ?: "Directions", true, onDirections)
                if (!details?.phone.isNullOrBlank()) Tile(Icons.Call, "Call", false) { open("tel:${details!!.phone}") }
                if (!details?.website.isNullOrBlank()) Tile(Icons.Web, "Website", false) { open(details!!.website) }
            }
            Facts(details?.facts.orEmpty() + listOfNotNull(distance?.let { Fact("Distance", it) }))
            if (details != null) {
                Photos(details.photos)
                About(details.about) { open(details.aboutUrl) }
                Guides(details.guides, ::open)
            }
            Details(place, details, ::open)
        }
    }
}

@Composable
private fun RowScope.Tile(icon: ImageVector, label: String, main: Boolean, onClick: () -> Unit) {
    val color = if (main) Color.White else AppleBlue
    Column(
        Modifier.weight(1f).pressable(onClick).height(54.dp)
            .background(if (main) AppleBlue else AppleBlue.copy(alpha = 0.13f), PillShape),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, color = color, size = 23.dp)
        Text(label, color = color, size = 13.sp, weight = FontWeight.SemiBold, lines = 1)
    }
}

/** The buttons that float at the foot of a place's sheet. */
@Composable
fun PlaceBar(favourite: Boolean, onFavourite: () -> Unit, choices: List<Choice>, modifier: Modifier = Modifier) {
    Row(modifier.raised(PillShape).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.pressable(onFavourite).size(52.dp, 46.dp), contentAlignment = Alignment.Center) {
            if (favourite) Icon(Icons.Star, "Remove from Places", color = Color(0xFFFFCC00), size = 26.dp)
            else Icon(Icons.StarOutline, "Add to Places", size = 26.dp)
        }
        More(choices, Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
private fun Facts(facts: List<Fact>) {
    if (facts.isEmpty()) return
    Row(
        Modifier.padding(top = 18.dp).horizontalScroll(rememberScrollState()).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        facts.forEachIndexed { i, fact ->
            if (i > 0) Box(Modifier.width(0.5.dp).fillMaxHeight().background(separator()))
            Column(Modifier.padding(horizontal = 4.dp)) {
                Text(fact.title, size = 13.sp, color = secondaryInk())
                Text(fact.value, size = 17.sp, weight = FontWeight.SemiBold)
            }
        }
    }
}

private val PictureShape = RoundedCornerShape(18.dp)

@Composable
private fun Photos(photos: List<PlacePhoto>) {
    if (photos.isEmpty()) return
    Row(
        Modifier.padding(top = 18.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        photos.forEach {
            Box(Modifier.size(if (photos.size == 1) 340.dp else 240.dp, 180.dp).clip(PictureShape)) {
                RemoteImage(it.url, Modifier.fillMaxSize())
                Shade()
                Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
                    Text(it.title, color = Color.White, size = 15.sp, weight = FontWeight.SemiBold)
                    if (it.credit.isNotBlank()) Text(it.credit, color = Color.White.copy(alpha = 0.8f), size = 11.sp)
                }
            }
        }
    }
}

/** Darkens the foot of a picture, so that white writing on it can be read. */
@Composable
private fun Shade() = Box(Modifier.fillMaxSize().background(
    Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.65f))))

@Composable
private fun About(text: String, onSource: () -> Unit) {
    if (text.isBlank()) return
    var whole by remember { mutableStateOf(false) }
    Heading("About")
    Group(color = fill()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, size = 15.sp, lines = if (whole) Int.MAX_VALUE else 4)
            Row {
                Text("More on Wikipedia", Modifier.weight(1f).pressable(onSource), AppleBlue, 15.sp)
                Text(if (whole) "Less" else "More", Modifier.pressable({ whole = !whole }), AppleBlue, 15.sp)
            }
        }
    }
}

@Composable
private fun Guides(guides: List<Guide>, open: (String) -> Unit) {
    if (guides.isEmpty()) return
    Heading("Guides")
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        guides.forEach { guide ->
            Box(Modifier.pressable({ open(guide.url) }).size(160.dp, 200.dp).clip(PictureShape)) {
                RemoteImage(guide.image, Modifier.fillMaxSize())
                Shade()
                Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
                    if (guide.publisher.isNotBlank()) Text(
                        guide.publisher, color = Color.White, size = 11.sp, weight = FontWeight.SemiBold, lines = 1)
                    Text(guide.title, color = Color.White, size = 15.sp, weight = FontWeight.SemiBold, lines = 3)
                }
            }
        }
    }
}

@Composable
private fun Details(place: Place, details: PlaceDetails?, open: (String) -> Unit) {
    val entries = listOf(
        Triple("Phone", details?.phone.orEmpty(), "tel:${details?.phone}"),
        Triple("Website", details?.website.orEmpty(), details?.website.orEmpty()),
        Triple("Address", details?.location?.joinToString("\n")?.ifBlank { null } ?: if (Coordinates.isPoint(place)) "" else place.address, ""),
        Triple("Coordinates", details?.coordinates?.ifBlank { null }
            ?: PlaceDetails.coordinates(place.location.lat, place.location.lon), ""),
    ).filter { it.second.isNotBlank() }
    Heading("Details")
    Group(color = fill()) {
        entries.forEachIndexed { i, (label, value, link) ->
            if (i > 0) Divider()
            Column(
                Modifier.fillMaxWidth().then(if (link.isEmpty()) Modifier else Modifier.row { open(link) })
                    .padding(horizontal = 16.dp, vertical = 11.dp),
            ) {
                Text(label, size = 13.sp, color = secondaryInk())
                Text(value.removePrefix("https://").removePrefix("http://").trimEnd('/'),
                    color = if (link.isEmpty()) ink() else AppleBlue)
            }
        }
    }
}
