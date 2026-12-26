package com.darwinmaps.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val TRAVEL_MODES = listOf(
    Triple("driving", "Drive", Icons.Car), Triple("walking", "Walk", Icons.Walk), Triple("cycling", "Cycle", Icons.Bike))

fun travelIcon(mode: String): ImageVector = TRAVEL_MODES.firstOrNull { it.first == mode }?.third ?: Icons.Car

/** The ways to the destination, side by side. */
@Composable
fun DirectionsPanel(
    to: Place,
    routes: List<Route>,
    selected: Int,
    mode: String,
    imperial: Boolean,
    finding: Boolean,
    /** What time it will be so many seconds from now. */
    clock: (Int) -> String,
    options: List<Choice>,
    onMode: (String) -> Unit,
    onSelect: (Int) -> Unit,
    onStart: () -> Unit,
    onSteps: () -> Unit,
    onShare: () -> Unit,
    onClose: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    SheetTitle("Directions", onClose, onShare) {
        if (options.isNotEmpty()) Box {
            Text("Options", Modifier.pressable({ menu = true }).padding(top = 1.dp)
                .background(AppleBlue.copy(alpha = 0.15f), PillShape).padding(horizontal = 10.dp, vertical = 2.dp),
                AppleBlue, 13.sp, FontWeight.SemiBold)
            if (menu) Menu(options) { menu = false }
        }
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Segmented(TRAVEL_MODES, mode, onMode, Modifier.padding(top = 10.dp, bottom = 12.dp))
        Group(color = fill()) {
            Waypoint({ Disc(Icons.Located, BLUE, 26.dp) }, "My Location")
            Box(Modifier.height(0.dp)) {
                // Joins the two pictures.
                Box(Modifier.padding(start = 28.dp).wrapContentHeight(unbounded = true)
                    .size(3.dp, 12.dp).background(secondaryInk().copy(alpha = 0.4f), PillShape))
            }
            Divider(56.dp)
            Waypoint({ PlaceIcon(to.icon, 26.dp) }, to.name)
        }
    }
    Spacer(Modifier.height(12.dp))
    if (routes.isEmpty()) {
        Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(112.dp).background(fill(), GroupShape),
            contentAlignment = Alignment.Center) {
            Text(if (finding) "Finding routes…" else "Directions Not Available", color = secondaryInk())
        }
        Spacer(Modifier.height(30.dp))
        return
    }
    key(routes) {
        val pager = rememberPagerState(selected.coerceIn(routes.indices)) { routes.size }
        val choose by rememberUpdatedState(onSelect)
        // One chosen on the map comes into view, and one brought into view is chosen.
        LaunchedEffect(selected) { if (pager.targetPage != selected) pager.animateScrollToPage(selected) }
        LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.collect { choose(it) } }
        HorizontalPager(pager, contentPadding = PaddingValues(horizontal = 16.dp), pageSpacing = 8.dp) {
            RouteCard(routes[it], it == 0 && routes.size > 1, imperial, clock, onSteps) {
                choose(it)
                onStart()
            }
        }
        Row(
            Modifier.fillMaxWidth().height(30.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (routes.size > 1) routes.indices.forEach {
                Box(Modifier.size(7.dp).background(
                    if (it == pager.currentPage) ink() else secondaryInk().copy(alpha = 0.3f), PillShape))
            }
        }
    }
}

@Composable
private fun Waypoint(icon: @Composable () -> Unit, name: String) {
    Row(Modifier.height(50.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        icon()
        Text(name, Modifier.padding(start = 14.dp), lines = 1)
    }
}

@Composable
private fun RouteCard(
    route: Route, first: Boolean, imperial: Boolean, clock: (Int) -> String, onSteps: () -> Unit, onStart: () -> Unit,
) {
    Row(
        Modifier.pressable(onSteps).fillMaxWidth().height(112.dp).background(fill(), GroupShape)
            .padding(start = 16.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(formatDuration(route.seconds), size = 22.sp, weight = FontWeight.Bold, lines = 1)
            Text("${clock(route.seconds)} ETA · ${formatDistance(route.meters, imperial)}",
                size = 15.sp, color = secondaryInk(), lines = 1)
            val about = listOf(if (first) "Suggested" else "", route.name, route.note).filter { it.isNotBlank() }
            if (about.isNotEmpty()) Text(about.joinToString(" · "), size = 15.sp, color = secondaryInk(), lines = 2)
        }
        Box(
            Modifier.pressable(onStart).size(64.dp).background(AppleGreen, RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Located, "Start navigation", color = Color.White, size = 34.dp) }
    }
}

/** Every turn of a route, on a page of its own. */
@Composable
fun StepsPage(route: Route, to: Place, imperial: Boolean, onClose: () -> Unit) {
    Page("Details", onClose) {
        item {
            Group {
                Entry(androidx.compose.ui.text.AnnotatedString("My Location"), "", {}) { Disc(Icons.Located, BLUE) }
                route.steps.forEachIndexed { i, step ->
                    Divider(61.dp)
                    val next = route.steps.getOrNull(i + 1)?.offset ?: route.points.last().offset
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TurnIcon(step.type, 32)
                        Column(Modifier.padding(start = 13.dp)) {
                            if (next - step.offset >= 1) Text(
                                formatDistance(next - step.offset, imperial), size = 15.sp, weight = FontWeight.SemiBold)
                            Text(step.instruction, size = 15.sp, color = secondaryInk())
                        }
                    }
                }
                Divider(61.dp)
                Entry(androidx.compose.ui.text.AnnotatedString(to.name), to.address, {}) { PlaceIcon(to.icon) }
            }
        }
    }
}

/** The arrow for a manoeuvre. Those to the left are the ones to the right, mirrored. */
@Composable
fun TurnIcon(type: String, size: Int, color: Color = Color.Unspecified) {
    val icon = when {
        type.startsWith("U_TURN") -> Icons.UTurn
        type == "ARRIVE" -> Icons.Flag
        "RAMP" in type -> Icons.Ramp
        "KEEP" in type -> Icons.Fork
        "SLIGHT" in type -> Icons.Slight
        "SHARP" in type -> Icons.Sharp
        "LEFT" in type || "RIGHT" in type -> Icons.Turn
        else -> Icons.Straight
    }
    Icon(icon, null, Modifier.scale(if ("LEFT" in type) -1f else 1f, 1f), color, size.dp)
}
