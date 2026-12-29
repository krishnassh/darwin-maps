// Ported from Go: mapkit/ in krishnassh/darwin-maps-server (GPL-3.0).
// The web's way in, which Look Around still goes. The map goes the iPhone's: see AppleTiles.kt.

package com.darwinmaps.app.apple

import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

const val USER_AGENT = "DarwinMaps/1.0 (Android)"
private const val PAGE = "https://maps.apple.com/"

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

class MapKitKeys(private val http: OkHttpClient, private val language: String = Locale.getDefault().toLanguageTag()) {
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

    private suspend fun get(url: HttpUrl, what: String, vararg headers: Pair<String, String>): Body {
        val request = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT).header("Accept-Language", "$language,en;q=0.8")
        headers.forEach { request.header(it.first, it.second) }
        val body = http.send(request.build())
        // 204 is a tile with nothing in it.
        if (body.status != 200 && body.status != 204) throw StatusException(what, body.status)
        return body
    }
}
