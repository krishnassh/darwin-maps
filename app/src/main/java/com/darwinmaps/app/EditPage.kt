package com.darwinmaps.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Where a place or a pin is given a name and a note of one's own. */
@Composable
fun EditPage(
    place: Place,
    /** Whether it is among the saved ones, and so can be removed. */
    saved: Boolean,
    onSave: (name: String, note: String) -> Unit,
    onRemove: () -> Unit,
    onClose: () -> Unit,
) {
    var name by remember(place) { mutableStateOf(place.name) }
    var note by remember(place) { mutableStateOf(place.address) }
    // Straight to the name, which is what most come to change.
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Page("Edit Place", onClose) {
        item { Box(Modifier.padding(start = 6.dp, bottom = 6.dp)) { Text("Name", color = secondaryInk(), size = 13.sp) } }
        item { Entryfield("Name", name, Modifier.focusRequester(first)) { name = it } }
        item { Box(Modifier.padding(start = 6.dp, top = 14.dp, bottom = 6.dp)) { Text("Note", color = secondaryInk(), size = 13.sp) } }
        item { Entryfield("Address or note", note) { note = it } }
        item {
            CapsuleButton("Save", Modifier.fillMaxWidth().padding(top = 18.dp), AppleBlue) { onSave(name, note) }
        }
        if (saved) item {
            CapsuleButton("Remove Place", Modifier.fillMaxWidth().padding(top = 10.dp), AppleRed, onRemove)
        }
    }
}

@Composable
private fun Entryfield(
    placeholder: String, value: String, modifier: Modifier = Modifier, onChange: (String) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(46.dp).raised(PillShape).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Field(value, onChange, placeholder, modifier.weight(1f),
            KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done))
    }
}
