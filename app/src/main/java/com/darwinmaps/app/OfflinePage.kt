package com.darwinmaps.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.darwinmaps.app.map.Area
import com.darwinmaps.app.map.Detail
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.delay

fun formatBytes(bytes: Long): String {
    val mega = bytes / 1048576.0
    return when {
        mega >= 1000 -> String.format(Locale.getDefault(), "%.1f GB", mega / 1024)
        mega >= 10 -> "${mega.toInt()} MB"
        else -> String.format(Locale.getDefault(), "%.1f MB", mega)
    }
}

/** The maps on the phone, and a way to more of them. */
@Composable
fun OfflinePage(
    maps: OfflineMaps, find: suspend (String) -> List<Area>, onShow: (Area) -> Unit, onDownload: () -> Unit, onClose: () -> Unit,
    /** What to start with, for trying it out. */
    typed: String = "", picked: Area? = null,
) {
    var query by remember { mutableStateOf(typed) }
    var chosen by remember { mutableStateOf(picked) }
    var found by remember { mutableStateOf<List<Area>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        if (query.isBlank()) { found = null; failed = false; return@LaunchedEffect }
        delay(300)
        try {
            found = find(query.trim())
            failed = false
        } catch (e: IOException) {
            failed = true
        }
    }
    Page("Offline Maps", onClose, tall = true) {
        val area = chosen
        if (area != null) item(key = "choice") {
            Choosing(area, maps, { chosen = null }) { detail, night ->
                onDownload()
                maps.add(area, detail, night)
                chosen = null
                query = ""
            }
        } else {
            item(key = "field") {
                Row(
                    Modifier.fillMaxWidth().height(46.dp).raised(PillShape).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Search, null, color = secondaryInk())
                    Field(query, { query = it }, "City, state or country", Modifier.weight(1f),
                        KeyboardOptions(imeAction = ImeAction.Search))
                    if (query.isNotEmpty()) Icon(Icons.Clear, "Clear", Modifier.pressable({ query = "" }), size = 22.dp)
                }
            }
            val results = found
            if (failed) item { Note("Can't search without a connection.") }
            else if (results != null) item {
                Spacer(Modifier.height(14.dp))
                if (results.isEmpty()) Note("No city, state or country by that name.")
                else Group {
                    results.forEachIndexed { i, it ->
                        if (i > 0) Divider(61.dp)
                        Entry(AnnotatedString(it.name, SpanStyle(fontWeight = FontWeight.SemiBold)), it.note, { chosen = it }) {
                            Disc(Icons.Map, BLUE)
                        }
                    }
                }
            }
        }
        if (maps.list.isNotEmpty()) item(key = "kept") {
            Heading("On This Phone", Modifier.padding(start = 6.dp))
            Group {
                maps.list.forEachIndexed { i, map ->
                    if (i > 0) Divider(61.dp)
                    MapRow(map, maps, onShow)
                }
            }
        }
        item(key = "about") {
            Note("Downloaded maps are used when there is no connection, by day and by night, and directions are " +
                "found on the phone, without traffic. Search and satellite pictures still need one. Large " +
                "downloads are best made on Wi-Fi.")
        }
    }
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(18.dp), secondaryInk(), 13.sp)

@Composable
private fun Choosing(area: Area, maps: OfflineMaps, onCancel: () -> Unit, onDownload: (Detail, Boolean) -> Unit) {
    var night by remember { mutableStateOf(true) }
    val room = remember { maps.room() }
    fun fits(detail: Detail) = detail.tiles(area.box) <= OfflineMaps.MOST_TILES && detail.bytes(area.box, night) < room
    var detail by remember { mutableStateOf(Detail.entries.lastOrNull { fits(it) && it.tiles(area.box) < 12_000 }
        ?: Detail.entries.firstOrNull(::fits)) }
    Column {
        Text(area.name, Modifier.padding(start = 6.dp), size = 22.sp, weight = FontWeight.Bold, lines = 2)
        if (area.note.isNotEmpty()) Text(area.note, Modifier.padding(start = 6.dp, bottom = 12.dp), secondaryInk(), 15.sp)
        Group {
            Detail.entries.forEachIndexed { i, it ->
                if (i > 0) Divider(18.dp)
                val fits = fits(it)
                Row(
                    Modifier.fillMaxWidth().then(if (fits) Modifier.pressable({ detail = it }) else Modifier)
                        .padding(horizontal = 18.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(it.title, color = if (fits) ink() else secondaryInk(), weight = FontWeight.Medium)
                        Text(it.note, color = secondaryInk(), size = 13.sp)
                        Text(
                            if (it.tiles(area.box) > OfflineMaps.MOST_TILES) "Too large an area for this much detail"
                            else if (!fits) "Not enough room on the phone"
                            else "About ${formatBytes(it.bytes(area.box, night))} · ${
                                formatDuration((OfflineMaps.minutes(it.tiles(area.box), night) * 60).toInt())}",
                            color = secondaryInk(), size = 13.sp)
                    }
                    if (detail == it) Text("✓", color = AppleBlue, weight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Group { Line("Day and Night Colors", { night = !night }) { Switch(night) } }
        Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CapsuleButton("Cancel", Modifier.weight(1f), onClick = onCancel)
            CapsuleButton("Download", Modifier.weight(1f), AppleBlue) { detail?.takeIf(::fits)?.let { onDownload(it, night) } }
        }
    }
}

@Composable
private fun MapRow(map: OfflineMap, maps: OfflineMaps, onShow: (Area) -> Unit) {
    val area = map.kept.area
    val percent = "${(map.part * 100).toInt()}%"
    val size = formatBytes(map.bytes)
    val detail = when (map.state) {
        OfflineMap.State.Ready -> "$size · ${map.kept.detail.title}"
        OfflineMap.State.Loading -> "$percent · $size"
        OfflineMap.State.Waiting -> "Waiting for the one before"
        OfflineMap.State.Paused -> "${map.problem ?: "Paused"} · tap to go on"
    }
    Column {
        Entry(
            AnnotatedString(area.name, SpanStyle(fontWeight = FontWeight.SemiBold)), detail,
            { if (map.state == OfflineMap.State.Paused) maps.resume(map) else onShow(area) },
            listOfNotNull(
                Choice("Show on Map", Icons.Map) { onShow(area) },
                when (map.state) {
                    OfflineMap.State.Ready -> null
                    OfflineMap.State.Paused -> Choice("Go On") { maps.resume(map) }
                    else -> Choice("Pause") { maps.pause(map) }
                },
                Choice("Delete", Icons.Delete, danger = true) { maps.delete(map) },
            ),
        ) { Disc(Icons.Map, if (map.state == OfflineMap.State.Ready) BLUE else GREY) }
        if (map.state == OfflineMap.State.Loading) Box(
            Modifier.padding(start = 61.dp, end = 16.dp, bottom = 10.dp).fillMaxWidth().height(4.dp).background(fill(), PillShape),
        ) { Box(Modifier.fillMaxWidth(map.part.coerceAtLeast(0.01f)).fillMaxHeight().background(AppleBlue, PillShape)) }
    }
}
