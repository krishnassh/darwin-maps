package com.darwinmaps.app

import android.content.Context
import android.telephony.PhoneNumberUtils
import android.text.format.DateFormat
import androidx.compose.foundation.ScrollState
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Calendar
import java.util.Date
import java.util.TimeZone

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
    /** Whether it is among the user's places. */
    pinned: Boolean,
    onDirections: () -> Unit,
    onDownload: () -> Unit,
    onPin: () -> Unit,
    onShare: () -> Unit,
    onClose: () -> Unit,
    onLink: (String) -> Unit,
    onNearby: (Nearby) -> Unit,
    /** How tall the sheet has to be to show all of it, in pixels. */
    onHeight: (Int) -> Unit,
) {
    key(place.id, place.location) {
        val scroll = rememberScrollState()
        // Only a sheet that is all the way up can be read further down.
        val sheet = LocalSheet.current
        val stop = sheet?.stop
        LaunchedEffect(stop) { if (stop != Stop.Full) scroll.animateScrollTo(0) }
        // Low down the name moves up, to leave room for the line under it.
        val top = if (stop == Stop.Low) 14.dp else 22.dp
        Box(Modifier.weight(1f)) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(scroll).onSizeChanged { onHeight(it.height) }
                    .withinSheet().padding(start = 16.dp, end = 16.dp, top = top, bottom = bottom + 90.dp),
            ) {
                Title(place, details)
                Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tile(travelIcon(mode), seconds?.let(::formatDuration) ?: "Directions", true, onDirections)
                    Tile(Icons.Download, "Download", false, onDownload)
                    val website = details?.website.orEmpty()
                    val phone = details?.phone.orEmpty()
                    if (website.isNotBlank()) Tile(Icons.Web, "Website", false) { onLink(website) }
                    else if (phone.isNotBlank()) Tile(Icons.Call, "Call", false) { onLink("tel:$phone") }
                }
                Summary(details, distance)
                if (details != null) {
                    Photos(details.photos)
                    Ratings(details.ratings)
                    AlsoHere(details.nearby, details.sameAddress, onNearby)
                    About(details.about, details.aboutUrl.takeIf { it.isNotBlank() }?.let { url -> { onLink(url) } })
                    OpeningHours(details.hours)
                    GoodToKnow(details.amenities)
                    Guides(details.guides, onLink)
                }
                Details(place, details, onLink)
                Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action(Icons.Pin, if (pinned) "Unpin" else "Pin", onPin)
                    details?.links?.forEach { Action(Icons.Web, it.title) { onLink(it.url) } }
                    details?.claimUrl?.takeIf { it.isNotBlank() }?.let { url ->
                        Action(Icons.Verified, "Claim This Place") { onLink(url) }
                    }
                }
            }
            Header(place.name, scroll, onShare, onClose)
        }
    }
}

/** The name, large, and under it what kind of place it is and where. */
@Composable
private fun Title(place: Place, details: PlaceDetails?) {
    val low = LocalSheet.current?.stop == Stop.Low
    Box(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 44.dp), contentAlignment = Alignment.Center) {
        Text(place.name, size = 27.sp, weight = FontWeight.Bold, lines = if (low) 1 else 3, align = TextAlign.Center)
    }
    val under = details?.category?.ifBlank { null } ?: place.address
    if (under.isNotBlank()) {
        val secondary = secondaryInk()
        val ink = ink()
        // The area stands out from the kind of place, as in "Cafe · Soho".
        val dot = under.indexOf(" · ")
        Text(
            buildAnnotatedString {
                append(under)
                if (dot >= 0) {
                    addStyle(SpanStyle(secondary), 0, dot + 3)
                    addStyle(SpanStyle(ink), dot + 3, under.length)
                } else addStyle(SpanStyle(secondary), 0, under.length)
            },
            Modifier.fillMaxWidth(), size = 15.sp, lines = if (low) 1 else 2, align = TextAlign.Center)
    }
}

/** The buttons at the corners, with the name between them once the large one has scrolled away. */
@Composable
private fun Header(name: String, scroll: ScrollState, onShare: () -> Unit, onClose: () -> Unit) {
    val past = with(LocalDensity.current) { 52.dp.roundToPx() }
    // Only these two are watched, or the header would be made anew for every pixel scrolled.
    val moved by remember(scroll) { derivedStateOf { scroll.value > 0 } }
    val gone by remember(scroll, past) { derivedStateOf { scroll.value > past } }
    Row(
        Modifier.fillMaxWidth().then(if (moved) Modifier.background(page()) else Modifier)
            .withinSheet().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = if (moved) 8.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundButton(Icons.Share, "Share", onClick = onShare)
        Text(
            if (gone) name else "", Modifier.weight(1f).padding(horizontal = 8.dp),
            size = 20.sp, weight = FontWeight.SemiBold, lines = 1, align = TextAlign.Center)
        RoundButton(Icons.Close, "Close", onClick = onClose)
    }
}

@Composable
private fun RowScope.Tile(icon: ImageVector, label: String, main: Boolean, onClick: () -> Unit) {
    val color = if (main) Color.White else AppleBlue
    Column(
        Modifier.weight(1f).pressable(onClick).height(62.dp)
            .background(if (main) AppleBlue else AppleBlue.copy(alpha = 0.13f), RoundedCornerShape(16.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, color = color, size = 24.dp)
        Text(label, color = color, size = 14.sp, weight = FontWeight.SemiBold, lines = 1)
    }
}

/** A wide button at the foot of the card. */
@Composable
private fun Action(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().pressable(onClick).height(50.dp)
            .background(AppleBlue.copy(alpha = 0.13f), PillShape).padding(horizontal = 20.dp),
    ) {
        Icon(icon, null, Modifier.align(Alignment.CenterStart), AppleBlue, 22.dp)
        Text(label, Modifier.align(Alignment.Center), AppleBlue, weight = FontWeight.SemiBold, lines = 1)
    }
}

/** The buttons that float at the foot of a place's sheet. */
@Composable
fun PlaceBar(
    favourite: Boolean, onFavourite: () -> Unit, add: List<Choice>, choices: List<Choice>, modifier: Modifier = Modifier,
) {
    Row(modifier.raised(PillShape).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        var adding by remember { mutableStateOf(false) }
        Box {
            Box(Modifier.pressable({ adding = true }).size(52.dp, 46.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.Plus, "Add", size = 28.dp)
            }
            if (adding) Menu(add) { adding = false }
        }
        Box(Modifier.pressable(onFavourite).size(52.dp, 46.dp), contentAlignment = Alignment.Center) {
            if (favourite) Icon(Icons.Star, "Remove from Places", color = Color(0xFFFFCC00), size = 26.dp)
            else Icon(Icons.StarOutline, "Add to Places", size = 26.dp)
        }
        More(choices, Modifier.padding(horizontal = 4.dp))
    }
}

private class Glance(val title: String, val value: String, val icon: ImageVector? = null, val color: Color? = null)

/** The few things to know at a glance, side by side. */
@Composable
private fun Summary(details: PlaceDetails?, distance: String?) {
    val context = LocalContext.current
    val items = buildList {
        details?.hours?.let {
            val state = it.state(System.currentTimeMillis() / 1000, clock(context))
            add(Glance("Hours", state.text, color = stateColor(state.kind)))
        }
        details?.ratings?.firstOrNull { it.name.isEmpty() || it.value.contains('/') }?.let {
            add(Glance(counted(it.count), it.value, if (it.value.endsWith('%')) Icons.ThumbUp else Icons.Star))
        }
        details?.facts?.forEach { add(Glance(it.title, it.value)) }
        distance?.let { add(Glance("Distance", it, Icons.Route)) }
    }
    if (items.isEmpty()) return
    val few = items.size <= 3
    Row(
        Modifier.fillMaxWidth().padding(top = 18.dp)
            .then(if (few) Modifier else Modifier.horizontalScroll(rememberScrollState())),
    ) {
        items.forEach {
            Column(
                if (few) Modifier.weight(1f) else Modifier.width(118.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(it.title, size = 13.sp, color = secondaryInk(), weight = FontWeight.Medium, lines = 1)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    it.icon?.let { icon -> Icon(icon, null, size = 17.dp) }
                    Text(it.value, color = it.color ?: ink(), weight = FontWeight.SemiBold, lines = 1)
                }
            }
        }
    }
}

private fun counted(count: Int) = if (count == 1) "1 Rating" else "%,d Ratings".format(count)

@Composable
private fun stateColor(kind: Hours.Kind) = when (kind) {
    Hours.Kind.Open -> AppleGreen
    Hours.Kind.Soon -> Color(0xFFFF9500)
    Hours.Kind.Closed -> AppleRed
}

/** Words a time of day, given in seconds since midnight, the way the phone does. */
private fun clock(context: Context): (Int) -> String {
    val format = DateFormat.getTimeFormat(context).apply { timeZone = TimeZone.getTimeZone("UTC") }
    return { format.format(Date(it * 1000L)) }
}

@Composable
private fun Ratings(ratings: List<Rating>) {
    if (ratings.isEmpty()) return
    Heading("Ratings")
    Group(color = fill()) {
        ratings.forEachIndexed { i, rating ->
            if (i > 0) Divider()
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(rating.name.ifEmpty { "Overall" })
                    Text(counted(rating.count), size = 15.sp, color = secondaryInk())
                }
                Text(rating.value, color = secondaryInk(), weight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun AlsoHere(places: List<Nearby>, sameAddress: Boolean, onPlace: (Nearby) -> Unit) {
    if (places.isEmpty()) return
    var all by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) { Heading(if (sameAddress) "Also at This Location" else "Related Places") }
        if (places.size > 2) Text(if (all) "Less" else "More", Modifier.pressable({ all = !all }).padding(bottom = 9.dp), AppleBlue)
    }
    if (all) Group(color = fill()) {
        places.forEachIndexed { i, it ->
            if (i > 0) Divider(61.dp)
            Entry(AnnotatedString(it.name), it.note, { onPlace(it) }) { PlaceIcon(it.icon) }
        }
    } else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        places.take(6).forEach {
            Column(
                Modifier.pressable({ onPlace(it) }).size(160.dp, 138.dp).clip(PictureShape).background(fill()).padding(14.dp),
            ) {
                PlaceIcon(it.icon, 30.dp)
                Text(it.name, Modifier.padding(top = 6.dp), size = 16.sp, weight = FontWeight.SemiBold, lines = 2)
                Spacer(Modifier.weight(1f))
                Text(it.note, size = 13.sp, color = secondaryInk(), lines = 1)
            }
        }
    }
}

@Composable
private fun OpeningHours(hours: Hours?) {
    if (hours == null) return
    val context = LocalContext.current
    val time = clock(context)
    val now = System.currentTimeMillis() / 1000
    val state = hours.state(now, time)
    val firstDay = Calendar.getInstance().firstDayOfWeek - 1
    Heading("Hours")
    Group(color = fill()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 11.dp)) {
            Text(state.text, color = stateColor(state.kind), weight = FontWeight.SemiBold)
            if (state.next.isNotEmpty()) Text(state.next, size = 15.sp, color = secondaryInk())
        }
        val special = hours.week(now).takeIf { it.during != null }
        listOfNotNull(special?.let { "Special Hours" to it }, "Normal Hours" to hours.usual).forEach { (title, week) ->
            Divider()
            Column(Modifier.padding(horizontal = 16.dp, vertical = 11.dp)) {
                Text(title, size = 15.sp, color = secondaryInk())
                Hours.rows(week, firstDay, time).forEach { (days, open) ->
                    Row(Modifier.padding(top = 6.dp)) {
                        Text(days, Modifier.weight(1f))
                        Text(open, align = TextAlign.End)
                    }
                }
            }
        }
    }
}

@Composable
private fun GoodToKnow(amenities: List<String>) {
    if (amenities.isEmpty()) return
    Heading("Good to Know")
    Group(color = fill()) {
        amenities.forEachIndexed { i, it ->
            if (i > 0) Divider()
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 11.dp))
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
private fun About(text: String, onSource: (() -> Unit)?) {
    if (text.isBlank()) return
    var whole by remember { mutableStateOf(false) }
    Heading("About")
    Group(color = fill()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, size = 15.sp, lines = if (whole) Int.MAX_VALUE else 4)
            Row {
                if (onSource == null) Spacer(Modifier.weight(1f))
                else Text("More on Wikipedia", Modifier.weight(1f).pressable(onSource), AppleBlue, 15.sp)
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
    val phone = details?.phone.orEmpty()
    val website = details?.website.orEmpty()
    val country = LocalConfiguration.current.locales[0].country
    val entries = listOf(
        Triple("Phone", PhoneNumberUtils.formatNumber(phone, country) ?: phone, "tel:$phone"),
        Triple("Website", website.removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/'), website),
        Triple("Address", details?.location?.joinToString("\n")?.ifBlank { null } ?: if (Coordinates.isPoint(place)) "" else place.address, ""),
        Triple("Coordinates", details?.coordinates?.ifBlank { null }
            ?: PlaceDetails.coordinates(place.location.lat, place.location.lon), ""),
    ).filter { it.second.isNotBlank() }
    Heading("Details")
    Group(color = fill()) {
        entries.forEachIndexed { i, (label, value, link) ->
            if (i > 0) Divider()
            Row(
                Modifier.fillMaxWidth().then(if (link.isEmpty()) Modifier else Modifier.row { open(link) })
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(label, color = secondaryInk())
                Text(value, Modifier.weight(1f), if (link.isEmpty()) ink() else AppleBlue, align = TextAlign.End)
            }
        }
    }
}
