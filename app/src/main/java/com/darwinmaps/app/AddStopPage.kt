package com.darwinmaps.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.delay
import org.json.JSONException

/**
 * Chooses a place to call at on the way. Before anything is typed it offers the places kept
 * on the phone, which can be chosen without a connection.
 */
@Composable
fun AddStopPage(
    library: Library,
    near: LatLon?,
    find: suspend (String, LatLon?) -> List<Place>,
    onAdd: (Place) -> Unit,
    onClose: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var found by remember { mutableStateOf(emptyList<Place>()) }
    var trouble by remember { mutableStateOf<String?>(null) }
    val from by rememberUpdatedState(near)
    LaunchedEffect(text) {
        trouble = null
        if (text.isBlank()) {
            found = emptyList()
            return@LaunchedEffect
        }
        delay(200)
        try {
            found = find(text, from)
            if (found.isEmpty()) trouble = "No results"
        } catch (e: IOException) {
            found = emptyList()
            trouble = explain(e)
        } catch (e: JSONException) {
            found = emptyList()
            trouble = "Apple Maps sent an answer the app can't read"
        }
    }
    val kept = (listOfNotNull(library.home, library.work) + library.favourites + library.recents)
        .distinctBy { it.location }
    val shown = if (text.isBlank()) kept else found
    Page("Add Stop", onClose) {
        item {
            Row(
                Modifier.padding(bottom = 14.dp).fillMaxWidth().height(46.dp)
                    .background(fill(), PillShape).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Search, null, color = secondaryInk(), size = 22.dp)
                Field(text, { text = it }, "Search Maps", Modifier.padding(start = 8.dp).weight(1f),
                    KeyboardOptions(imeAction = ImeAction.Search))
            }
        }
        item {
            val note = trouble
            if (note != null) Text(note, Modifier.padding(6.dp), secondaryInk())
            else if (shown.isNotEmpty()) Group {
                shown.forEachIndexed { i, place ->
                    if (i > 0) Divider(61.dp)
                    Entry(androidx.compose.ui.text.AnnotatedString(place.name), place.address, { onAdd(place) }) {
                        PlaceIcon(place.icon)
                    }
                }
            }
        }
    }
}
