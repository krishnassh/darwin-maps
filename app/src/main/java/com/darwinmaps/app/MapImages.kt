package com.darwinmaps.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.DisplayMetrics
import android.util.Log
import java.util.Base64
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer

/**
 * The icons and road signs the map's tiles name. They are Apple's pictures, fetched from
 * the embedded server as the map first asks for each.
 */
class MapImages(private val context: Context) {
    private val scope = CoroutineScope(Dispatchers.Main)
    /** Pictures already fetched; null for a name that has none. */
    private val fetched = HashMap<String, Bitmap?>()
    private val fetching = HashSet<String>()
    private var redraw: Job? = null
    private var redraws = 0

    /** Gives [style] the picture called [name], now or once it has arrived. */
    fun add(name: String, style: () -> Style?, tint: String) {
        val key = "$tint/$name"
        if (fetched.containsKey(key)) {
            fetched[key]?.let { style()?.addImage(name, it) }
            return
        }
        if (!fetching.add(key)) return
        scope.launch {
            val picture = try {
                fetch(tint, name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Left out of the cache, so it is asked for again later.
                Log.w("MapImages", "no picture for $name", e)
                fetching.remove(key)
                return@launch
            }
            fetching.remove(key)
            fetched[key] = picture
            val current = style() ?: return@launch
            if (picture != null) {
                current.addImage(name, picture)
                redrawSoon(style)
            }
        }
    }

    private suspend fun fetch(tint: String, name: String): Bitmap? = withContext(Dispatchers.IO) {
        val path = name.split('/').joinToString("/") { Uri.encode(it, ":,-") }
        val answer = EmbeddedServer.connect(context).get("/v1/images/$tint/$path")
        if (answer.status == 404) return@withContext null
        check(answer.status == 200) { "status ${answer.status}" }
        val png = Base64.getDecoder().decode(answer.body)
        // The pictures are drawn at twice their size.
        BitmapFactory.decodeByteArray(png, 0, png.size)
            ?.apply { density = 2 * DisplayMetrics.DENSITY_DEFAULT }
    }

    /**
     * The map does not go back to symbols it has already placed without their pictures, so
     * after a batch arrives a layout property is nudged to make it place them again.
     */
    private fun redrawSoon(style: () -> Style?) {
        if (redraw?.isActive == true) return
        redraw = scope.launch {
            delay(300)
            val current = style() ?: return@launch
            val nudge = 0.01f * (++redraws % 2)
            current.layers.filterIsInstance<SymbolLayer>().forEach {
                if (it.id == "road-shields") {
                    it.setProperties(PropertyFactory.iconPadding(30f + nudge))
                } else if (it.id.endsWith("-places")) {
                    it.setProperties(PropertyFactory.iconPadding(2f + nudge))
                }
            }
        }
    }
}
