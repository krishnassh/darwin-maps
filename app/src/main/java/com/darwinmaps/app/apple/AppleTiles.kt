// Ported from Go: mapkit/ in krishnassh/darwin-maps-server (GPL-3.0).

package com.darwinmaps.app.apple

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

const val USER_AGENT = "DarwinMaps/1.0 (Android)"
private const val PAGE = "https://maps.apple.com/"

/** Shared by everything that asks for something, so that connections are used again. */
val network: OkHttpClient by lazy {
    OkHttpClient.Builder().callTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 16 }).build()
}

/** An answer that was not what was asked for. Its message never holds the key. */
class StatusException(what: String, val status: Int) : IOException("$what: status $status")

class Body(val status: Int, val type: String, val bytes: ByteArray)

/** Sends a request, giving it up when the coroutine is cancelled. */
suspend fun OkHttpClient.send(request: Request): Body = suspendCancellableCoroutine { waiting ->
    val call = newCall(request)
    waiting.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        // OkHttp's own messages can hold an address, and with it the key.
        override fun onFailure(call: Call, e: IOException) =
            waiting.resumeWithException(IOException("${request.url.host} can't be reached (${e.javaClass.simpleName})"))

        override fun onResponse(call: Call, response: Response) {
            try {
                val body = response.use {
                    Body(it.code, it.header("Content-Type").orEmpty(), it.body?.bytes() ?: ByteArray(0))
                }
                waiting.resume(body)
            } catch (e: IOException) {
                waiting.resumeWithException(IOException("${request.url.host} stopped answering"))
            }
        }
    })
}

/** What the page's token is exchanged for: a key for half an hour, and what is current. */
class MapKey(
    val key: String, val mapVersion: String, val imageryVersion: String, val country: String, val until: Long,
    /** What Look Around's manifest is asked with, and where it is. */
    val token: String = "", val manifest: String = "",
) {
    companion object {
        fun parse(json: String, now: Long): MapKey {
            val answer = JSONObject(json)
            var map = ""
            var imagery = ""
            val sources = answer.getJSONArray("tileSources")
            for (i in 0 until sources.length()) {
                val source = sources.getJSONObject(i)
                val version = Regex("[?&]v=(\\d+)").find(source.optString("path"))?.groupValues?.get(1) ?: continue
                if (source.optString("tileSource") == "satellite") imagery = version else map = version
            }
            if (map.isEmpty() || imagery.isEmpty()) throw JSONException("no versions")
            return MapKey(
                answer.getString("accessKey"), map, imagery, answer.optString("countryCode", "US"),
                now + answer.optLong("expiresInSeconds", 600) * 1000,
                answer.optJSONObject("authInfo")?.optString("access_token").orEmpty(), answer.optString("mmanPath"))
        }
    }
}

/** Fetches what the map is drawn from, needing no developer key. */
class AppleTiles(private val http: OkHttpClient, private val language: String) {
    private val lock = Mutex()
    private var held: MapKey? = null

    /** The key now held, or a new one if it is about to end or is the one [refused]. */
    suspend fun key(refused: MapKey? = null): MapKey = lock.withLock {
        held?.takeIf { it !== refused && it.until - System.currentTimeMillis() > 60_000 }?.let { return it }
        val page = get(PAGE.toHttpUrl(), "map page")
        val token = Regex("data-token=\"([^\"]+)\"").find(String(page.bytes))?.groupValues?.get(1)
            ?: throw IOException("The map page has no token")
        val answer = get(
            "https://cdn.apple-mapkit.com/ma/bootstrap?apiVersion=2&mkjsVersion=6.1.210&poi=1".toHttpUrl(), "map key",
            "Authorization" to "Bearer $token", "Origin" to PAGE.trimEnd('/'), "Referer" to PAGE)
        try {
            MapKey.parse(String(answer.bytes), System.currentTimeMillis()).also { held = it }
        } catch (e: JSONException) {
            throw IOException("The map key can't be read")
        }
    }

    /** Gets a key ahead of the first tile, which would otherwise wait for it. */
    suspend fun warm() {
        key()
    }

    private suspend fun get(url: HttpUrl, what: String, vararg headers: Pair<String, String>): Body {
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT).header("Accept-Language", "$language,en;q=0.8")
        headers.forEach { request.header(it.first, it.second) }
        val body = http.send(request.build())
        // 204 is a tile with nothing in it.
        if (body.status != 200 && body.status != 204) throw StatusException(what, body.status)
        return body
    }

    private suspend fun keyed(what: String, url: (MapKey) -> HttpUrl.Builder): ByteArray {
        val first = key()
        fun address(key: MapKey) = url(key).addQueryParameter("accessKey", key.key).build()
        return try {
            get(address(first), what)
        } catch (e: StatusException) {
            // Keys can be withdrawn early.
            if (e.status != 401 && e.status != 403) throw e
            get(address(key(refused = first)), what)
        }.bytes
    }

    /** A vector tile: "standard", "road", "poi" or "building". */
    suspend fun vector(kind: String, dark: Boolean, z: Int, x: Int, y: Int) = keyed("$kind tile") {
        service("vtile", it, dark).add("x" to x, "y" to y, "z" to z, "scale" to 1, "type" to kind,
            "region" to it.country,
            // Without tap, a road tile has its names only as pictures of letters.
            "tap" to 1)
    }

    /** A picture of the ground, 512 pixels square. */
    suspend fun satellite(z: Int, x: Int, y: Int) = keyed("satellite tile") {
        "https://sat-cdn.apple-mapkit.com/tile".toHttpUrl().newBuilder().add(
            "style" to 7, "size" to 2, "scale" to 1, "v" to it.imageryVersion, "x" to x, "y" to y, "z" to z)
    }

    /**
     * The picture a tile names, or nothing if there is none: "poi/zoom/attributes" at three
     * times its size in points, or "shield/id/variant/size/text" at twice.
     */
    suspend fun picture(name: String, dark: Boolean) = keyed("picture") {
        val parts = name.split('/', limit = 5)
        if (parts[0] == "poi") {
            service("icon", it, dark).add("scale" to 3, "subtype" to "poi", "zoom" to parts[1], "attributes" to parts[2])
        } else {
            service("shield", it, dark).add("scale" to 2, "id" to parts[1], "variant" to parts[2],
                "sizeGroup" to parts[3], "text" to parts[4])
        }
    }

    private fun service(path: String, key: MapKey, dark: Boolean) =
        "https://cdn.apple-mapkit.com/md/v1/$path".toHttpUrl().newBuilder().add(
            "style" to 1, "v" to key.mapVersion, "lang" to language, "country" to key.country,
            "tint" to if (dark) "dark" else "light", "emphasis" to "standard")

    private fun HttpUrl.Builder.add(vararg values: Pair<String, Any>) = apply {
        values.forEach { addQueryParameter(it.first, it.second.toString()) }
    }
}

/**
 * Where the disc is in a large icon, which leaves room for a shadow and mostly has a pale ring
 * that belongs on the map: its left and top edge and its size. The pixels hold their alpha highest.
 */
fun discIn(pixels: IntArray, width: Int): IntArray {
    val solid = pixels.indices.filter { pixels[it] ushr 24 > 200 }
    if (solid.isEmpty()) return intArrayOf(0, 0, width)
    val left = solid.minOf { it % width }
    val right = solid.maxOf { it % width } + 1
    val top = solid.first() / width
    val bottom = solid.last() / width + 1
    // Pictures of landmarks fill more of the image than the plain discs do.
    val size = if (width < 100) width * 50 / 82 else (right - left) * 93 / 100
    return intArrayOf((left + right - size) / 2, (top + bottom - size) / 2, size)
}
