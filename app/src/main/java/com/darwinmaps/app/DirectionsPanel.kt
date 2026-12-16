package com.darwinmaps.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val TRAVEL_MODES = listOf("driving" to "Drive", "walking" to "Walk", "cycling" to "Cycle")

/** The routes to the destination, with their steps. */
@Composable
fun DirectionsPanel(
    routes: List<Route>,
    selected: Int,
    mode: String,
    imperial: Boolean,
    finding: Boolean,
    onMode: (String) -> Unit,
    onSelect: (Int) -> Unit,
    onStart: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showSteps by remember(routes, selected) { mutableStateOf(false) }
    Column(modifier.glass(SheetShape).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Directions", Modifier.weight(1f), size = 22.sp, weight = FontWeight.Bold)
            CloseButton(onClose)
        }
        Spacer(Modifier.height(10.dp))
        Segmented(TRAVEL_MODES, mode, onMode)
        Spacer(Modifier.height(10.dp))
        val route = routes.getOrNull(selected)
        if (route == null) {
            Text(
                if (finding) "Finding routes…" else "No routes",
                Modifier.padding(vertical = 14.dp).align(Alignment.CenterHorizontally),
                color = secondaryInk(),
            )
            return@Column
        }
        LazyColumn(Modifier.heightIn(max = 250.dp)) {
            if (!showSteps) {
                items(routes.size) { index ->
                    RouteRow(routes[index], index == selected, imperial) { onSelect(index) }
                }
            } else {
                items(route.steps) { StepRow(it) }
            }
        }
        Row(
            Modifier.padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CapsuleButton(if (showSteps) "Routes" else "Steps", Modifier.weight(1f)) {
                showSteps = !showSteps
            }
            CapsuleButton("Go", Modifier.weight(2f), AppleGreen, onClick = onStart)
        }
    }
}

@Composable
private fun RouteRow(route: Route, selected: Boolean, imperial: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(GroupShape)
            .background(if (selected) AppleBlue.copy(alpha = 0.16f) else Color.Transparent)
            .pressable(onClick)
            .padding(14.dp),
    ) {
        Text(formatDuration(route.seconds), size = 22.sp, weight = FontWeight.Bold)
        Text(
            listOf(formatDistance(route.meters, imperial), route.name)
                .filter { it.isNotBlank() }.joinToString(" · "),
            size = 15.sp,
        )
        if (route.note.isNotBlank()) {
            Text(route.note, color = secondaryInk(), size = 13.sp)
        }
    }
}

@Composable
private fun StepRow(step: Step) {
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Arrow, null, Modifier.rotate(turnAngle(step.type)))
        Spacer(Modifier.width(14.dp))
        Text(step.instruction)
    }
}

/** The direction of a manoeuvre, in degrees from straight ahead. */
fun turnAngle(type: String): Float {
    val side = when {
        "LEFT" in type -> -1f
        "RIGHT" in type -> 1f
        else -> 0f
    }
    return when {
        type.startsWith("U_TURN") -> 180f
        "SLIGHT" in type || "KEEP" in type || "RAMP" in type -> 45f * side
        "SHARP" in type -> 135f * side
        else -> 90f * side
    }
}
