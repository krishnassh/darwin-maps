package com.darwinmaps.app

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The panel about the chosen place, laid out as on Apple's website. */
@Composable
fun PlaceCard(
    place: Place,
    details: PlaceDetails?,
    favourite: Boolean,
    onFavourite: () -> Unit,
    onDirections: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val links = LocalUriHandler.current
    // A link no app on the phone can open does nothing.
    fun open(url: String) {
        runCatching { links.openUri(url) }
    }
    val height = (LocalConfiguration.current.screenHeightDp * 0.55f).dp

    Column(modifier.glass(SheetShape).heightIn(max = height).padding(horizontal = 16.dp)) {
        key(place.id, place.location) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier.size(32.dp).clip(PillShape).background(fill()).pressable(onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Chevron, "Back", Modifier.size(20.dp).rotate(180f))
                }
                Column {
                    Text(place.name, size = 24.sp, weight = FontWeight.Bold)
                    val under = details?.category?.ifBlank { null } ?: place.address
                    if (under.isNotBlank()) Text(under, size = 15.sp, color = secondaryInk())
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CapsuleButton(
                        "Directions", Modifier.weight(1f), AppleBlue, onClick = onDirections)
                    CapsuleButton(if (favourite) "★ Saved" else "☆ Save", onClick = onFavourite)
                }
                if (details != null) {
                    Facts(details.facts)
                    Photos(details.photos)
                    About(details.about) { open(details.aboutUrl) }
                    Guides(details.guides, ::open)
                    Details(details, ::open)
                }
            }
        }
    }
}

@Composable
private fun Facts(facts: List<Fact>) {
    if (facts.isEmpty()) return
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        facts.forEach {
            Column {
                Text(it.title.uppercase(), size = 11.sp, color = secondaryInk(),
                    weight = FontWeight.SemiBold)
                Text(it.value, size = 16.sp, weight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun Photos(photos: List<PlacePhoto>) {
    if (photos.isEmpty()) return
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        photos.forEach {
            Box(Modifier.size(150.dp, 186.dp).clip(GroupShape)) {
                RemoteImage(it.url, Modifier.fillMaxSize())
                Shade(top = true)
                Text(it.title, Modifier.padding(12.dp), Color.White, weight = FontWeight.SemiBold)
                if (it.credit.isNotBlank()) {
                    Text(it.credit, Modifier.align(Alignment.BottomStart).padding(8.dp),
                        Color.White.copy(alpha = 0.8f), 10.sp)
                }
            }
        }
    }
}

/** Darkens the top or bottom of a picture, so that white writing on it can be read. */
@Composable
private fun Shade(top: Boolean) {
    val colors = listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)
    Box(Modifier.fillMaxSize().background(
        Brush.verticalGradient(if (top) colors else colors.reversed())))
}

@Composable
private fun Heading(text: String) = Text(text, size = 18.sp, weight = FontWeight.Bold)

/** The rounded panel that writing is grouped in. */
@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(GroupShape).background(fill()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
private fun About(text: String, onSource: () -> Unit) {
    if (text.isBlank()) return
    var whole by remember { mutableStateOf(false) }
    Heading("About")
    Group {
        BasicText(
            text,
            style = TextStyle(color = ink(), fontSize = 15.sp),
            maxLines = if (whole) Int.MAX_VALUE else 5,
            overflow = TextOverflow.Ellipsis,
        )
        Text(if (whole) "Less" else "More", Modifier.align(Alignment.End)
            .pressable({ whole = !whole }), AppleBlue, 15.sp)
    }
    Text("More on Wikipedia", Modifier.pressable(onSource).padding(start = 12.dp), AppleBlue, 13.sp)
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
            Box(Modifier.size(136.dp, 170.dp).clip(GroupShape).pressable({ open(guide.url) })) {
                RemoteImage(guide.image, Modifier.fillMaxSize())
                Shade(top = false)
                Column(Modifier.align(Alignment.BottomStart).padding(10.dp)) {
                    if (guide.publisher.isNotBlank()) {
                        Text(guide.publisher, color = Color.White, size = 11.sp,
                            weight = FontWeight.SemiBold)
                    }
                    Text(guide.title, color = Color.White, size = 13.sp, weight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun Details(details: PlaceDetails, open: (String) -> Unit) {
    Heading("Details")
    Group {
        @Composable
        fun entry(label: String, value: String, link: String? = null) {
            if (value.isBlank()) return
            Column(if (link == null) Modifier else Modifier.pressable({ open(link) })) {
                Text(label, size = 13.sp, color = secondaryInk())
                Text(value, size = 15.sp,
                    color = if (link == null) Color.Unspecified else AppleBlue)
            }
        }
        entry("Phone", details.phone, "tel:${details.phone}")
        entry("Website", details.website, details.website)
        entry("Location", details.location.joinToString("\n"))
        entry("Coordinates", details.coordinates)
    }
}
