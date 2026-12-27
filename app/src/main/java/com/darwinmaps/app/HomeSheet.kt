package com.darwinmaps.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp

/** What the buttons under the search field look for, with Apple's icon for each. */
val CATEGORIES = listOf(
    "Restaurants" to "4:226,6:20,82:1,89:2", "Coffee" to "4:226,6:8,82:1,89:2", "Gas" to "4:226,6:112,82:1,89:2",
    "Hotels" to "4:226,6:11,82:3,89:2", "Groceries" to "4:226,6:159,82:1,89:2", "Parking" to "4:226,6:19,82:8,89:2",
)

/** What the sheet with the search field can ask for. */
interface HomeActions {
    fun type(text: String)
    fun search(text: String)
    fun voice()
    fun category(label: String)
    fun open(place: Place)
    /** Home or work, which is first asked for if it isn't known. */
    fun shortcut(which: String)
    fun directions(place: Place)
    fun allPlaces()
    fun allRecents()
    fun shareLocation()
    fun markLocation()
    fun edit(place: Place)
    fun offline()
    fun preferences()
}

/** The search field and, under it, the user's places, what is being looked for or what was found. */
@Composable
fun ColumnScope.HomeSheet(
    state: SheetState,
    library: Library,
    query: String,
    placeholder: String,
    /** Whether the field is in use. */
    searching: Boolean,
    onSearching: (Boolean) -> Unit,
    suggestions: List<Place>,
    results: List<Place>,
    from: LatLon?,
    bottom: Dp,
    act: HomeActions,
    /** How tall the sheet has to be to show all of it while browsing, in pixels. */
    onHeight: (Int) -> Unit = {},
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(searching) {
        try {
            if (searching) focus.requestFocus()
        } catch (e: IllegalStateException) {
            // The field is not on the screen yet: a tap will bring the keyboard.
        }
    }
    val solid = searching || results.isNotEmpty()
    // The sheet shows its handle only once it is up. The low bar has one too.
    Box(
        Modifier.align(Alignment.CenterHorizontally).height(0.dp).wrapContentHeight(Alignment.Top, unbounded = true)
            .offset(y = 6.dp).graphicsLayer { alpha = 1 - state.between(Stop.Low, Stop.Middle) }
            .size(48.dp, 5.dp).background(secondaryInk().copy(alpha = 0.35f), PillShape),
    )
    Row(
        Modifier.offset { IntOffset(0, lerp(16.dp.toPx(), 18.dp.toPx(), state.between(Stop.Low, Stop.Middle)).toInt()) }
            .withinSheet().padding(horizontal = 16.dp).fillMaxWidth().height(46.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.weight(1f).fillMaxHeight()
                .then(
                    if (solid && state.stop != Stop.Low) Modifier.raised(PillShape)
                    else Modifier.background(fill(), PillShape),
                ).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Search, null, color = if (solid) ink() else secondaryInk())
            Field(
                query, act::type, placeholder,
                Modifier.weight(1f).focusRequester(focus).onFocusChanged { if (it.isFocused) onSearching(true) },
                KeyboardOptions(imeAction = ImeAction.Search),
                onDone = act::search,
            )
            if (query.isEmpty()) Icon(
                Icons.Mic, "Search by voice", Modifier.pressable(act::voice), secondaryInk())
            else if (searching) Icon(Icons.Clear, "Clear", Modifier.pressable({ act.type("") }), size = 22.dp)
        }
        if (solid) RoundButton(Icons.Close, "Close") { onSearching(false) }
        else Box(
            Modifier.pressable(act::preferences).size(46.dp).background(fill(), PillShape),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Account, "Preferences", color = secondaryInk(), size = 32.dp) }
    }
    Spacer(Modifier.height(26.dp))
    var above by remember { mutableIntStateOf(0) }
    var listed by remember { mutableIntStateOf(0) }
    val browsing = !searching && results.isEmpty()
    LaunchedEffect(browsing, above, listed) { if (browsing && listed > 0) onHeight(above + listed) }
    Box(Modifier.weight(1f).onPlaced { above = it.positionInParent().y.toInt() }
        .then(if (searching) Modifier.imePadding() else Modifier)) {
        when {
            searching -> Finding(library, query, suggestions, from, bottom, act)
            results.isNotEmpty() -> SheetList(PaddingValues(16.dp, 8.dp, 16.dp, bottom + 16.dp)) {
                item {
                    Group {
                        results.forEachIndexed { i, place ->
                            if (i > 0) Divider(61.dp)
                            PlaceRow(place, from, { act.open(place) }, choices(library, place, act))
                        }
                    }
                }
            }
            else -> Browse(library, from, bottom, act) { listed = it }
        }
    }
}

/** A list on the sheet, which is back at its top once the sheet is no longer all the way up. */
@Composable
private fun SheetList(padding: PaddingValues, modifier: Modifier = Modifier, content: LazyListScope.() -> Unit) {
    val list = rememberLazyListState()
    val stop = LocalSheet.current?.stop
    LaunchedEffect(stop) { if (stop != Stop.Full) list.animateScrollToItem(0) }
    LazyColumn(modifier.fadeTop { list.canScrollBackward }, list, padding, content = content)
}

@Composable
private fun Finding(
    library: Library, query: String, suggestions: List<Place>, from: LatLon?, bottom: Dp, act: HomeActions,
) {
    SheetList(PaddingValues(bottom = bottom + 16.dp)) {
        if (query.isBlank()) {
            item {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CATEGORIES.forEach { (label, icon) ->
                        Row(
                            Modifier.pressable({ act.category(label) }).height(44.dp).background(card(), PillShape)
                                .border(0.5.dp, separator(), PillShape).padding(start = 11.dp, end = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PlaceIcon(icon, 24.dp)
                            Text(label, weight = FontWeight.Medium)
                        }
                    }
                }
            }
            if (library.recents.isNotEmpty()) item { Recents(library, from, 8, act) }
        } else item {
            Group(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                val point = Coordinates.read(query) != null
                if (!point) Entry(AnnotatedString(query.trim(), SpanStyle(fontWeight = FontWeight.SemiBold)),
                    "Search Nearby", { act.search(query) }) { Disc(Icons.Search, GREY) }
                suggestions.forEach { place ->
                    if (!point) Divider(61.dp)
                    PlaceRow(place, from, { act.open(place) }, typed = query)
                }
            }
        }
    }
}

@Composable
private fun Browse(library: Library, from: LatLon?, bottom: Dp, act: HomeActions, onHeight: (Int) -> Unit) {
    SheetList(PaddingValues(bottom = bottom + 16.dp), Modifier.onSizeChanged { onHeight(it.height) }) {
        item {
            Heading("Places", Modifier.padding(start = SHEET_MARGIN + 4.dp).offset(y = (-6).dp), act::allPlaces)
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = SHEET_MARGIN - 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                fun away(place: Place?) = when {
                    place == null -> "Add"
                    from == null -> ""
                    else -> distanceMeters(from, place.location).let {
                        if (it < 150) "Close by" else formatDistance(it, imperial())
                    }
                }
                Shortcut("Home", away(library.home), { act.shortcut("home") }) {
                    Own(library.home) { Disc(Icons.Home, CYAN, BIG) }
                }
                Shortcut("Work", away(library.work), { act.shortcut("work") }) {
                    Own(library.work) { Disc(Icons.Work, BROWN, BIG) }
                }
                library.favourites.take(8).forEach { place ->
                    Shortcut(place.name, away(place), { act.open(place) }) { PlaceIcon(place.icon, BIG) }
                }
                Shortcut("Add", "", { act.shortcut("favourite") }) {
                    Box(Modifier.size(BIG).background(AppleBlue.copy(alpha = 0.13f), PillShape),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Plus, null, color = AppleBlue, size = 38.dp)
                    }
                }
            }
        }
        if (library.recents.isNotEmpty()) item { Recents(library, from, 4, act) }
        item {
            Group(Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp)) {
                @Composable
                fun action(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) =
                    Line(label, onClick, AppleBlue) { Icon(icon, null, color = AppleBlue) }
                action(Icons.Share, "Share My Location", act::shareLocation)
                Divider(18.dp)
                action(Icons.Pin, "Mark My Location", act::markLocation)
                Divider(18.dp)
                action(Icons.Map, "Offline Maps", act::offline)
                Divider(18.dp)
                action(Icons.Settings, "Preferences", act::preferences)
            }
        }
    }
}

private val BIG = 72.dp

/** The picture a place was given, or else the usual one. */
@Composable
private fun Own(place: Place?, usual: @Composable () -> Unit) {
    if (place != null && Photos.isPhoto(place.icon)) PlaceIcon(place.icon, BIG) else usual()
}

@Composable
private fun Shortcut(label: String, note: String, onClick: () -> Unit, picture: @Composable () -> Unit) {
    Column(Modifier.pressable(onClick).width(86.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        picture()
        Text(label, Modifier.padding(top = 7.dp), size = 13.sp, weight = FontWeight.Medium, lines = 1)
        if (note.isNotEmpty()) Text(note, size = 13.sp, color = secondaryInk(), lines = 1)
    }
}

@Composable
private fun Recents(library: Library, from: LatLon?, most: Int, act: HomeActions) {
    Heading("Recents", Modifier.padding(start = SHEET_MARGIN + 4.dp), act::allRecents)
    Group(Modifier.padding(horizontal = 16.dp)) {
        library.recents.take(most).forEachIndexed { i, place ->
            if (i > 0) Divider(61.dp)
            PlaceRow(place, from, { act.open(place) }, choices(library, place, act))
        }
    }
}

/** What can be done with a place in a list. */
fun choices(library: Library, place: Place, act: HomeActions): List<Choice> = listOfNotNull(
    Choice("Directions", Icons.Route) { act.directions(place) },
    Choice("Edit", Icons.Edit) { act.edit(place) },
    if (library.isFavourite(place)) Choice("Remove from Places", Icons.StarOutline) { library.toggleFavourite(place) }
    else Choice("Add to Places", Icons.Star) { library.toggleFavourite(place) },
    if (place in library.recents) Choice("Remove from Recents", Icons.Delete, danger = true) { library.forget(place) }
    else null,
)
