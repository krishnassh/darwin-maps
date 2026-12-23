package com.darwinmaps.app

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class Tab(val label: String) { Map("Map"), Search("Search"), Saved("Saved"), Settings("Settings") }

val CATEGORIES = listOf("Restaurants", "Coffee", "Gas", "Hotels", "Groceries", "Parking")
private val TRAVEL = listOf("driving" to "Driving", "walking" to "Walking", "cycling" to "Cycling")

/** The height of [BottomBar], above the system's navigation bar. */
val BAR_HEIGHT = 68.dp

@Composable
fun BottomBar(selected: Tab, onSelect: (Tab) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.navigationBarsPadding().padding(horizontal = 14.dp, vertical = 4.dp)
            .fillMaxWidth().height(60.dp).glass(PillShape).padding(4.dp),
    ) {
        Tab.entries.forEach { tab ->
            val chosen = tab == selected
            val color = if (chosen) AppleBlue else ink()
            Column(
                Modifier.weight(1f).fillMaxHeight().clip(PillShape)
                    .background(if (chosen) fill() else Color.Transparent)
                    .pressable({ onSelect(tab) }),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                val icon = when (tab) {
                    Tab.Map -> Icons.Map
                    Tab.Search -> Icons.Search
                    Tab.Saved -> Icons.Bookmark
                    Tab.Settings -> Icons.Sliders
                }
                Icon(icon, null, Modifier.size(22.dp), color)
                Text(tab.label, color = color, size = 11.sp, weight = FontWeight.SemiBold)
            }
        }
    }
}

/** A full screen above the map, leaving room for the bar. */
@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize()
            .background(if (isSystemInDarkTheme()) Color(0xFF111113) else Color(0xFFF2F2F7))
            // Taps must not fall through to the map.
            .pressableNothing()
            .statusBarsPadding().navigationBarsPadding().padding(bottom = BAR_HEIGHT),
        content = content,
    )
}

@Composable
private fun PageList(content: LazyListScope.() -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        content = content,
    )
}

@Composable
fun SearchPage(
    query: String,
    placeholder: String,
    suggestions: List<Place>,
    recents: List<Place>,
    from: LatLon?,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onVoice: () -> Unit,
    onCategory: (String) -> Unit,
    onPlace: (Place) -> Unit,
) = Page {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(
        Modifier.padding(16.dp).fillMaxWidth().height(50.dp).clip(PillShape).background(fill())
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Search, null, color = secondaryInk())
        Field(
            value = query,
            onValueChange = onQueryChange,
            placeholder = placeholder,
            modifier = Modifier.weight(1f).focusRequester(focus),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        )
        if (query.isEmpty()) Icon(Icons.Mic, "Search by voice", Modifier.pressable(onVoice), secondaryInk())
        else CloseButton { onQueryChange("") }
    }
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CATEGORIES.forEach { label ->
            Box(
                Modifier.clip(PillShape).background(fill()).pressable({ onCategory(label) })
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) { Text(label, size = 15.sp, weight = FontWeight.Medium) }
        }
    }
    Spacer(Modifier.height(8.dp))
    Box(Modifier.imePadding()) {
        PageList {
            val typed = query.isNotBlank()
            val shown = if (typed) suggestions else recents
            if (!typed && shown.isNotEmpty()) item { Heading("Recents") }
            items(shown.size) { PlaceRow(shown[it], from, { onPlace(shown[it]) }) }
        }
    }
}

@Composable
fun SavedPage(
    library: Library,
    from: LatLon?,
    onHome: () -> Unit,
    onWork: () -> Unit,
    onAdd: () -> Unit,
    onPlace: (Place) -> Unit,
    onShare: () -> Unit,
    onMark: () -> Unit,
) = Page {
    PageList {
        item { Title("Saved") }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Shortcut(Icons.Home, "Home", if (library.home == null) "Add" else "", onHome)
                Shortcut(Icons.Work, "Work", if (library.work == null) "Add" else "", onWork)
                Shortcut(Icons.Plus, "Add", "", onAdd)
            }
        }
        item { Heading("Favourites") }
        if (library.favourites.isEmpty()) item {
            Text("Save a place, or press and hold on the map.", color = secondaryInk(), size = 15.sp)
        }
        items(library.favourites.size) {
            val place = library.favourites[it]
            PlaceRow(place, from, { onPlace(place) }) { library.toggleFavourite(place) }
        }
        if (library.recents.isNotEmpty()) {
            item { Heading("Recents") }
            items(library.recents.size) {
                val place = library.recents[it]
                PlaceRow(place, from, { onPlace(place) }) { library.forget(place) }
            }
        }
        item { Spacer(Modifier.height(20.dp)) }
        item { Action(Icons.Share, "Share My Location", onShare) }
        item { Action(Icons.Pin, "Mark My Location", onMark) }
    }
}

@Composable
fun SettingsPage(
    library: Library,
    onSettings: () -> Unit,
    onAbout: () -> Unit,
) = Page {
    PageList {
        item { Title("Settings") }
        item { Label("Preferred type of travel") }
        item {
            Group {
                TRAVEL.forEach { (mode, name) ->
                    Line(name, if (library.travelMode == mode) "✓" else "") {
                        library.travelMode = mode
                    }
                }
            }
        }
        item { Label("Directions") }
        item {
            Group {
                Line("Avoid tolls", onOff(library.avoidTolls)) {
                    library.avoidTolls = !library.avoidTolls
                }
                Line("Avoid highways", onOff(library.avoidHighways)) {
                    library.avoidHighways = !library.avoidHighways
                }
                Line("Spoken directions", onOff(library.spoken)) { library.spoken = !library.spoken }
                Line("App permissions", "›", onSettings)
            }
        }
        item { Spacer(Modifier.height(18.dp)) }
        item { Group { Line("About", "›", onAbout) } }
    }
}

val CREDITS = "Map drawn by MapLibre. Map data and satellite imagery © Apple and its suppliers, " +
    "with label fonts from OpenFreeMap. Search, places and routes from Apple Maps, with text " +
    "from Wikipedia (CC BY-SA). " +
    "Not affiliated with Apple."

@Composable
fun AboutPage(version: String, onClose: () -> Unit, onLink: (String) -> Unit) {
    BackHandler(onBack = onClose)
    Page {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.End) {
            CloseButton(onClose)
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Avatar("https://github.com/krishnassh.png?size=400", Modifier.size(132.dp))
            Spacer(Modifier.height(14.dp))
            Text("KrishnaSSH", size = 28.sp, weight = FontWeight.Bold)
            Text("Made Darwin Maps", color = secondaryInk(), size = 15.sp)
            Spacer(Modifier.height(24.dp))
            Group {
                Line("GitHub", "github.com/krishnassh") {
                    onLink("https://github.com/krishnassh")
                }
                Line("License", "GNU GPL v3.0") {
                    onLink("https://www.gnu.org/licenses/gpl-3.0.html")
                }
                Line("Version", version) {}
            }
            Text(
                "Darwin Maps is free software under the GNU General Public License, version 3, " +
                    "and comes with no warranty.\n\n" + CREDITS,
                Modifier.padding(16.dp), secondaryInk(), 13.sp,
            )
        }
    }
}

/** A round picture fetched from [url] each run, so it follows changes made there. */
@Composable
private fun Avatar(url: String, modifier: Modifier = Modifier) {
    val picture by produceState(avatar, url) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    URL(url).openStream().use { BitmapFactory.decodeStream(it) }.asImageBitmap()
                }.getOrNull()
            }
            avatar = value
        }
    }
    Box(modifier.clip(PillShape).background(fill()), contentAlignment = Alignment.Center) {
        val loaded = picture
        if (loaded == null) Icon(Icons.Person, null, Modifier.size(64.dp), secondaryInk())
        else Image(loaded, "Picture of KrishnaSSH", Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop)
    }
}

private var avatar: ImageBitmap? = null

private fun onOff(on: Boolean) = if (on) "On" else "Off"

@Composable
private fun Title(text: String) =
    Text(text, Modifier.padding(top = 16.dp, bottom = 12.dp), size = 32.sp, weight = FontWeight.Bold)

@Composable
private fun Heading(text: String) =
    Text(text, Modifier.padding(top = 18.dp, bottom = 8.dp), size = 20.sp, weight = FontWeight.Bold)

@Composable
private fun Label(text: String) = Text(
    text, Modifier.padding(start = 16.dp, top = 18.dp, bottom = 8.dp), secondaryInk(), 14.sp,
    FontWeight.SemiBold,
)

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().clip(GroupShape).background(fill()), content = content)

@Composable
private fun Line(title: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().pressable(onClick).padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(title, Modifier.weight(1f))
        Text(value, color = if (value == "✓") AppleBlue else secondaryInk())
    }
}

@Composable
private fun Shortcut(icon: ImageVector, label: String, note: String, onClick: () -> Unit) {
    Column(Modifier.pressable(onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(72.dp).background(AppleBlue.copy(alpha = 0.16f), PillShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(34.dp), AppleBlue)
        }
        Spacer(Modifier.height(8.dp))
        Text(label, size = 14.sp)
        Text(note, size = 13.sp, color = AppleBlue)
    }
}

/** A place in a list, with its distance from [from]. [onRemove] is offered on press and hold. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlaceRow(place: Place, from: LatLon?, onClick: () -> Unit, onRemove: (() -> Unit)? = null) {
    var menu by remember(place) { mutableStateOf(false) }
    Box {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(GroupShape).background(fill())
                .combinedClickable(
                    onLongClick = onRemove?.let { { menu = true } },
                    onClick = onClick,
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Text(place.name, weight = FontWeight.SemiBold)
            val distance = from?.let { formatDistance(distanceMeters(it, place.location), imperial()) }
            val detail = listOfNotNull(distance, place.address.ifBlank { null }).joinToString(" · ")
            if (detail.isNotEmpty()) Text(detail, size = 14.sp, color = secondaryInk())
        }
        if (menu && onRemove != null) {
            Popup(
                popupPositionProvider = Dropdown,
                onDismissRequest = { menu = false },
                properties = PopupProperties(focusable = true),
            ) {
                Box(
                    Modifier.width(200.dp).shadow(12.dp, GroupShape).clip(GroupShape)
                        .background(
                            if (isSystemInDarkTheme()) Color(0xFF2C2C2E) else Color.White)
                        .pressable({
                            menu = false
                            onRemove()
                        })
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                ) {
                    Text("Remove", color = AppleRed)
                }
            }
        }
    }
}

/** Just under the thing held, or above it if there is no room below. */
private object Dropdown : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val below = anchorBounds.bottom
        val y = if (below + popupContentSize.height <= windowSize.height) below
        else anchorBounds.top - popupContentSize.height
        return IntOffset(anchorBounds.left + anchorBounds.height / 4, y)
    }
}

@Composable
private fun Action(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(PillShape)
            .background(AppleBlue.copy(alpha = 0.16f)).pressable(onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Icon(icon, null, color = AppleBlue)
        Text(label, Modifier.align(Alignment.Center), AppleBlue, weight = FontWeight.SemiBold)
    }
}
