// Apple's Look Around, the way the iPhone asks for it. Where to ask and how to sign are as worked out by
// sk-zk/streetlevel (MIT) and retroplasma/flyover-reverse-engineering, and as in IvanChanPing/iosmaps-core,
// used with the author's permission. It can change without notice.

package com.darwinmaps.app.lookaround

import com.darwinmaps.app.LatLon
import com.darwinmaps.app.apple.IOS_USER_AGENT
import com.darwinmaps.app.apple.StatusException
import com.darwinmaps.app.apple.accessKey
import com.darwinmaps.app.apple.network
import com.darwinmaps.app.apple.send
import com.darwinmaps.app.distanceMeters
import java.io.IOException
import java.net.URLEncoder
import java.security.SecureRandom
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.tan
import okhttp3.Request

private const val COVERAGE = "https://gspe76-ssl.ls.apple.com/api/tile?"
/** What everyone asks for coverage with. */
private const val COVERAGE_TOKEN = "w31CPGRO/n7BsFPh8X7kZnFG0LDj9pAuR8nTtH3xhH8="
private const val PICTURES = "https://gspe72-ssl.ls.apple.com/mnn_us/"
private const val SIGNING = "72xIzEBe0vHBmf9"
/** How many tiles of coverage are kept, for walking about. */
private const val KEPT = 8

private val random = SecureRandom()
private val session by lazy { String(CharArray(40) { '0' + random.nextInt(10) }) }
private val kept = object : LinkedHashMap<Pair<Int, Int>, List<Panorama>>(KEPT, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Int, Int>, List<Panorama>>) = size > KEPT
}

/**
 * The panorama nearest to [point], or null if none is [within] that many metres of it: whether
 * there is coverage there. Throws IOException if Apple can't be asked.
 */
suspend fun lookAround(point: LatLon, within: Double = 50.0): Panorama? {
    val scale = (1 shl COVERAGE_ZOOM).toDouble()
    fun column(lon: Double) = floor((lon + 180) / 360 * scale).toInt()
    fun row(lat: Double) = floor((1 - asinh(tan(Math.toRadians(lat))) / PI) / 2 * scale).toInt()
    // All the tiles that come within reach.
    val up = within / 111_320
    val across = up / cos(Math.toRadians(point.lat)).coerceAtLeast(0.01)
    var nearest: Panorama? = null
    var distance = within
    for (x in column(point.lon - across)..column(point.lon + across))
        for (y in row(point.lat + up)..row(point.lat - up))
            for (panorama in coverage(x, y)) {
                val away = distanceMeters(point, panorama.location)
                if (away <= distance) {
                    nearest = panorama
                    distance = away
                }
            }
    return nearest
}

private suspend fun coverage(x: Int, y: Int): List<Panorama> {
    synchronized(kept) { kept[x to y] }?.let { return it }
    val body = network.send(Request.Builder().url(COVERAGE).header("User-Agent", IOS_USER_AGENT)
        .header("maps-tile-style", "style=57&size=2&scale=0&v=0&preflight=2")
        .header("maps-tile-x", "$x").header("maps-tile-y", "$y").header("maps-tile-z", "$COVERAGE_ZOOM")
        .header("maps-auth-token", COVERAGE_TOKEN).build())
    // There is no tile where nothing was ever photographed.
    if (body.status != 200 && body.status != 204 && body.status != 404) throw StatusException("Look Around", body.status)
    val found = try {
        if (body.status != 200 || String(body.bytes, 0, minOf(body.bytes.size, 5)) == "EMPTY") emptyList()
        else parseCoverage(body.bytes, x, y)
    } catch (e: RuntimeException) {
        throw IOException("Look Around's answer can't be read")
    }
    synchronized(kept) { kept[x to y] = found }
    return found
}

/** One face of a panorama, as a HEIC picture. */
internal suspend fun facePicture(panorama: Panorama, face: Int, zoom: Int): ByteArray {
    val url = PICTURES + panorama.path(face, zoom)
    val letters = ('a'..'z') + ('A'..'Z') + ('0'..'9')
    val nonce = String(CharArray(16) { letters[random.nextInt(letters.size)] })
    val key = accessKey(SIGNING, "${url.substringAfter(".com")}?sid=$session",
        System.currentTimeMillis() / 1000 + 4200, nonce)
    val body = network.send(Request.Builder().url("$url?sid=$session&accessKey=${URLEncoder.encode(key, "UTF-8")}")
        .header("User-Agent", IOS_USER_AGENT).build())
    if (body.status != 200) throw StatusException("Look Around picture", body.status)
    return body.bytes
}
