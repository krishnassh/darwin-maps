// Apple's Look Around, the way maps.apple.com itself gets it: with the key the page hands out.

package com.darwinmaps.app.lookaround

import com.darwinmaps.app.LatLon
import com.darwinmaps.app.apple.AppleTiles
import com.darwinmaps.app.apple.MapKey
import com.darwinmaps.app.apple.StatusException
import com.darwinmaps.app.apple.USER_AGENT
import com.darwinmaps.app.apple.network
import com.darwinmaps.app.apple.send
import com.darwinmaps.app.distanceMeters
import java.io.IOException
import java.util.Locale
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

private const val SERVICE = "https://cdn.apple-mapkit.com"

private val tiles by lazy { AppleTiles(network, Locale.getDefault().toLanguageTag()) }

@Volatile
private var pictures: String? = null

/**
 * The panorama nearest to [point], or null if none is [within] that many metres of it: whether
 * there is coverage there. Throws IOException if Apple can't be asked.
 */
suspend fun lookAround(point: LatLon, within: Double = 50.0): Panorama? {
    val answer = keyed("Look Around") {
        Request.Builder().url("$SERVICE/md/v1/mpoint".toHttpUrl().newBuilder()
            .addQueryParameter("lat", point.lat.toString()).addQueryParameter("lng", point.lon.toString())
            // Required, but the nearest one is told however far it is.
            .addQueryParameter("radius", "50").addQueryParameter("accessKey", it.key).build())
    }
    val found = try {
        parsePanorama(answer)
    } catch (e: RuntimeException) {
        throw IOException("Look Around's answer can't be read")
    }
    return found?.takeIf { distanceMeters(point, it.location) <= within }
}

/** One face of a panorama, as a HEIC picture. */
internal suspend fun facePicture(panorama: Panorama, face: Int, zoom: Int): ByteArray {
    val base = pictures ?: imageAddress().also { pictures = it }
    return keyed("Look Around picture") {
        Request.Builder().url(
            "$base/${panorama.path(face, zoom)}".toHttpUrl().newBuilder().addQueryParameter("accessKey", it.key).build())
    }
}

/** Where the pictures are, which the manifest says. */
private suspend fun imageAddress(): String {
    val manifest = keyed("Look Around manifest") {
        Request.Builder().url(manifestUrl(it)).header("Authorization", "Bearer ${it.token}")
    }
    return imageAddress(manifest) ?: throw IOException("Look Around isn't available here")
}

private fun manifestUrl(key: MapKey): HttpUrl {
    if (!key.manifest.startsWith("/")) throw IOException("Look Around isn't available here")
    return (SERVICE + key.manifest).toHttpUrl()
}

/** The address among the manifest's bytes. Only Apple's is taken. */
internal fun imageAddress(manifest: ByteArray): String? =
    Regex("https://[a-z0-9.-]+\\.apple-mapkit\\.com/mnn[a-z_]*").find(String(manifest, Charsets.ISO_8859_1))?.value

private suspend fun keyed(what: String, request: (MapKey) -> Request.Builder): ByteArray {
    suspend fun ask(key: MapKey): ByteArray {
        val body = network.send(request(key).header("User-Agent", USER_AGENT).build())
        if (body.status != 200) throw StatusException(what, body.status)
        return body.bytes
    }
    val first = tiles.key()
    return try {
        ask(first)
    } catch (e: StatusException) {
        // Keys can be withdrawn early.
        if (e.status != 401 && e.status != 403) throw e
        ask(tiles.key(refused = first))
    }
}
