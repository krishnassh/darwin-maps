package com.darwinmaps.app

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where a place or a pin is given a name and a note of one's own. */
@Composable
fun EditPage(
    place: Place,
    /** Whether it is among the saved ones, and so can be removed. */
    saved: Boolean,
    onSave: (name: String, note: String, icon: String) -> Unit,
    onRemove: () -> Unit,
    onClose: () -> Unit,
) {
    var name by remember(place) { mutableStateOf(place.name) }
    var note by remember(place) { mutableStateOf(place.address) }
    var icon by remember(place) { mutableStateOf(place.icon) }
    val context = LocalContext.current
    val working = rememberCoroutineScope()
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) working.launch {
            val kept = withContext(Dispatchers.IO) { Photos.keep(context, uri) }
            if (kept != null) icon = kept
            else Toast.makeText(context, "Can't read that picture", Toast.LENGTH_SHORT).show()
        }
    }
    fun choose() = gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    // Straight to the name, which is what most come to change.
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        try {
            first.requestFocus()
        } catch (e: IllegalStateException) {
            // The field is not on the screen yet: a tap will bring the keyboard.
        }
    }
    Page("Edit Place", onClose) {
        item {
            Column(
                Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.pressable(::choose)) { PlaceIcon(icon, 104.dp) }
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Text(if (Photos.isPhoto(icon)) "Change Photo" else "Add Photo", Modifier.pressable(::choose),
                        AppleBlue, 15.sp, FontWeight.SemiBold)
                    if (Photos.isPhoto(icon)) Text(
                        "Remove Photo", Modifier.pressable({ icon = if (Photos.isPhoto(place.icon)) "" else place.icon }),
                        AppleRed, 15.sp, FontWeight.SemiBold)
                }
            }
        }
        item { Box(Modifier.padding(start = 6.dp, bottom = 6.dp)) { Text("Name", color = secondaryInk(), size = 13.sp) } }
        item { Entryfield("Name", name, Modifier.focusRequester(first)) { name = it } }
        item { Box(Modifier.padding(start = 6.dp, top = 14.dp, bottom = 6.dp)) { Text("Note", color = secondaryInk(), size = 13.sp) } }
        item { Entryfield("Address or note", note) { note = it } }
        item {
            CapsuleButton("Save", Modifier.fillMaxWidth().padding(top = 18.dp), AppleBlue) { onSave(name, note, icon) }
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
