package com.darwinmaps.app

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

/** Inter, the nearest free relative of the iPhone's own type, which may not be passed on. */
@OptIn(ExperimentalTextApi::class)
val AppFont = FontFamily(listOf(400, 500, 600, 700).map {
    Font(R.font.inter, FontWeight(it), variationSettings = FontVariation.Settings(
        FontVariation.weight(it), FontVariation.Setting("opsz", 20f)))
})
