package com.darwinmaps.app

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The last few pictures, so that opening a place again shows them at once. */
private val pictures = LruCache<String, ImageBitmap>(24)

/** A picture from the web, over a grey box until it has arrived. */
@Composable
fun RemoteImage(url: String, modifier: Modifier = Modifier) {
    val picture by produceState<ImageBitmap?>(pictures.get(url), url) {
        if (value != null || !url.startsWith("https://")) return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val connection = URL(url).openConnection()
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                connection.getInputStream().use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
            }.getOrNull()
        }?.also { pictures.put(url, it) }
    }
    val shown = picture
    if (shown == null) Box(modifier.background(fill()))
    else Image(shown, null, modifier, contentScale = ContentScale.Crop)
}
