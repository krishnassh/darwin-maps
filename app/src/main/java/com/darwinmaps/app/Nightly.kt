package com.darwinmaps.app

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Says that this is a nightly build. Shows nothing in a release. */
@Composable
fun NightlyNote() {
    if (!LocalContext.current.packageName.endsWith(".nightly")) return
    Text("Nightly", Modifier.padding(start = 18.dp, top = 8.dp), secondaryInk(), 15.sp)
}
