package com.darwinmaps.app

import android.os.Build
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Says that this is a nightly build, and which one. Shows nothing in a release. */
@Composable
fun NightlyNote() {
    val context = LocalContext.current
    if (!context.packageName.endsWith(".nightly")) return
    val version = remember {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        "${info.versionName} (build $code)"
    }
    Text("Nightly build $version", Modifier.padding(start = 18.dp, top = 8.dp), secondaryInk(), 15.sp)
}
