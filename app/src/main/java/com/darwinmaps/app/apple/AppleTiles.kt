// How the iPhone asks for its map: from IvanChanPing/iosmaps-core (https://github.com/IvanChanPing/iosmaps-core),
// used with the author's permission. It can change without notice.

package com.darwinmaps.app.apple

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response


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

/** What the iPhone's own map service calls itself. */
const val IOS_USER_AGENT = "geod/1 CFNetwork/3826.400.120 Darwin/25.1.0"
private const val MANIFEST = "https://gspe35-ssl.ls.apple.com/geo_manifest/dynamic/config?application=geod" +
    "&application_version=1&country_code=US&hardware=iPhone17,1&os=ios&os_build=24B156&os_version=27.2.1"
private const val SECRET = "4cjLaD4jGRwlQ9U"
private const val DAY = 86_400_000L

/** One kind of tile: where it is asked for and which of it is current. */
class Tileset(val url: String, val style: Int, val scale: Int, val size: Int, val version: Long, val plain: Boolean)

/** A file that the manifest names, with what it has to hash to. */
class Resource(val type: Int, val name: String, val sha1: String, val scale: Int)

/** What the iPhone is told about its map: what there is, where, and since when. */
class Manifest(val token: String, val tilesets: List<Tileset>, val resources: List<Resource>, val base: String) {
    fun tileset(style: Int, scale: Int = 0): Tileset {
        val all = tilesets.filter { it.style == style && it.scale == scale && it.size == 2 }
        return all.firstOrNull { it.plain } ?: all.firstOrNull() ?: throw IOException("Apple has no tiles of style $style")
    }

    /** The standard look of the map. */
    fun stylesheet() = resources.firstOrNull { it.type == 0 && it.scale <= 1 && Regex("default-\\d+\\.styl").matches(it.name) }
        ?: throw IOException("Apple names no stylesheet")

    companion object {
        fun read(data: ByteArray): Manifest {
            var token = ""
            var base = ""
            val tilesets = ArrayList<Tileset>()
            val resources = ArrayList<Resource>()
            fun List<PbField>.field(number: Int) = firstOrNull { it.number == number }
            for (field in readProto(data)) when (field.number) {
                30 -> token = field.string
                2 -> {
                    val set = field.fields()
                    val version = set.field(5)?.fields()?.field(1)?.value ?: continue
                    tilesets += Tileset(set.field(1)?.string ?: continue, set.field(3)?.value?.toInt() ?: 0,
                        set.field(6)?.value?.toInt() ?: 0, set.field(7)?.value?.toInt() ?: 0, version,
                        set.field(16)?.value == 1L)
                }
                72 -> {
                    val resource = field.fields()
                    val hash = resource.field(3)
                    resources += Resource(resource.field(1)?.value?.toInt() ?: 0, resource.field(2)?.string ?: continue,
                        when {
                            hash == null -> ""
                            hash.to - hash.from == 20 -> hex(hash.data.copyOfRange(hash.from, hash.to))
                            else -> hash.string.lowercase()
                        },
                        resource.field(5)?.fields()?.field(1)?.value?.toInt() ?: 0)
                }
                92 -> field.fields().field(2)?.fields()?.field(1)?.let { base = it.string }
            }
            if (token.isEmpty() || tilesets.isEmpty() || !base.startsWith("https://")) throw IOException("The manifest can't be read")
            return Manifest(token, tilesets, resources, base)
        }
    }
}

private fun hex(data: ByteArray) = data.joinToString("") { "%02x".format(it) }

private fun hash(kind: String, text: String) = MessageDigest.getInstance(kind).digest(text.toByteArray())

/** What a request for a tile is signed with. */
fun tileToken(token: String, version: Long): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(hash("SHA-512", SECRET + token), "HmacSHA256"))
    return Base64.getEncoder().encodeToString(mac.doFinal(version.toString().toByteArray()))
}

/** The key that goes on the address of a picture of the ground: it is good for that address alone, for a while. */
fun accessKey(token: String, pathAndQuery: String, expiry: Long, nonce: String): String {
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(hash("SHA-256", SECRET + token + nonce), "AES"), IvParameterSpec(ByteArray(16)))
    val sealed = cipher.doFinal((pathAndQuery + expiry + nonce).toByteArray())
    return "${expiry}_${nonce}_${Base64.getEncoder().encodeToString(sealed)}"
}

private fun percent(text: String) = buildString {
    for (byte in text.toByteArray()) {
        val c = byte.toInt().toChar()
        if (c.isLetterOrDigit() && c.code < 128 || c in "_.-~") append(c) else append("%%%02X".format(byte.toInt() and 0xff))
    }
}

/**
 * Fetches what the map is drawn from. [folder] keeps what reading any tile takes, which has to be there with no
 * connection too; [style] takes the stylesheet, and returns whether it made sense.
 */
class AppleTiles(private val http: OkHttpClient, private val folder: File, private val style: (ByteArray) -> Boolean) {
    private val lock = Mutex()
    private var held: Manifest? = null
    private var since = 0L
    /** The name of the stylesheet that has been taken. */
    private var styled: String? = null
    private val packing = Mutex()
    private var packs: IconPacks? = null

    /** Sees to it that tiles can be read, from what is kept if that is all there is. */
    suspend fun ready() {
        if (styled == null) manifest()
    }

    /** The manifest of the last day, or a new one if it is older or is the one [refused]. */
    private suspend fun manifest(refused: Manifest? = null): Manifest = lock.withLock {
        withContext(Dispatchers.IO) {
            val file = File(folder, "manifest")
            val sheet = File(folder, "stylesheet")
            if (held == null && file.exists()) try {
                held = Manifest.read(file.readBytes())
                since = file.lastModified()
                if (sheet.exists() && style(sheet.readBytes())) styled = File(folder, "stylesheet.name").readText()
            } catch (e: IOException) {
                // It is fetched again.
            }
            val kept = held
            val now = System.currentTimeMillis()
            if (kept != null && kept !== refused && now - since < DAY && styled == kept.stylesheet().name) return@withContext kept
            try {
                val data = get(MANIFEST, "manifest").bytes
                val fresh = Manifest.read(data)
                val named = fresh.stylesheet()
                if (styled != named.name) {
                    val bytes = get(fresh.base + "stylesheet/" + named.name, "stylesheet").bytes
                    if (named.sha1.isNotEmpty() && hex(MessageDigest.getInstance("SHA-1").digest(bytes)) != named.sha1)
                        throw IOException("The stylesheet is not the one named")
                    if (!style(bytes)) throw IOException("The stylesheet can't be read")
                    keep(sheet, bytes)
                    keep(File(folder, "stylesheet.name"), named.name.toByteArray())
                    styled = named.name
                }
                keep(file, data)
                since = now
                fresh.also { held = it }
            } catch (e: IOException) {
                // An old one is better than none, unless it is no good any more. Not asked again for a while.
                if (kept == null || styled == null || kept === refused) throw e
                since = now - DAY + 600_000
                kept
            }
        }
    }

    private fun keep(file: File, data: ByteArray) {
        folder.mkdirs()
        val part = File.createTempFile("part", null, folder)
        part.writeBytes(data)
        if (!part.renameTo(file)) throw IOException("Can't write")
    }

    private suspend fun get(url: String, what: String, vararg headers: Pair<String, String>): Body {
        val request = Request.Builder().url(url).header("User-Agent", IOS_USER_AGENT)
        headers.forEach { request.header(it.first, it.second) }
        val body = http.send(request.build())
        // 204 is a tile with nothing in it.
        if (body.status != 200 && body.status != 204) throw StatusException(what, body.status)
        return body
    }

    /** Asks by the manifest, and by a new one if the old turns out to be out of date. */
    private suspend fun <T> current(ask: suspend (Manifest) -> T): T {
        val first = manifest()
        return try {
            ask(first)
        } catch (e: StatusException) {
            if (e.status !in listOf(401, 403, 410)) throw e
            ask(manifest(refused = first))
        }
    }

    /** A vector tile: "standard", "road", "poi" or "building". Both looks of the map are drawn from the same. */
    suspend fun vector(kind: String, z: Int, x: Int, y: Int): ByteArray = current { manifest ->
        val number = when (kind) {
            "standard" -> 1
            "road" -> 20
            "poi" -> 68
            else -> 73
        }
        val set = manifest.tileset(number)
        val url = set.url.substringBefore('?')
        val query = set.url.substringAfter('?', "")
        val data = get(url, "$kind tile",
            "Maps-Tile-X" to "$x", "Maps-Tile-Y" to "$y", "Maps-Tile-Z" to "$z",
            "Maps-Tile-Style" to (if (query.isEmpty()) "" else "$query&") + "style=$number&size=2&scale=0&v=${set.version}",
            "Maps-Auth-Token" to tileToken(manifest.token, set.version)).bytes
        if (String(data) == "EMPTY") ByteArray(0) else data
    }

    /** A picture of the ground, 512 pixels square. */
    suspend fun satellite(z: Int, x: Int, y: Int): ByteArray = current { manifest ->
        val set = manifest.tileset(7, scale = 1)
        val join = if ('?' in set.url) '&' else '?'
        val url = "${set.url}${join}style=7&size=2&scale=1&v=${set.version}&z=$z&x=$x&y=$y".toHttpUrl()
        val random = SecureRandom()
        val letters = ('a'..'z') + ('A'..'Z') + ('0'..'9')
        val nonce = String(CharArray(16) { letters[random.nextInt(letters.size)] })
        val key = accessKey(manifest.token, "${url.encodedPath}?${url.encodedQuery}",
            System.currentTimeMillis() / 1000 + 4200, nonce)
        val data = get("$url&accessKey=${percent(key)}", "satellite tile").bytes
        if (String(data, 0, minOf(data.size, 5)) == "EMPTY") ByteArray(0) else data
    }

    /** The picture a tile names. Road signs are not drawn from Apple's yet. */
    suspend fun picture(name: String, dark: Boolean): ByteArray {
        if (!name.startsWith("poi/")) throw StatusException("picture", 404)
        val packs = icons()
        return withContext(Dispatchers.Default) { packs.draw(name.substringAfterLast('/')) }
            ?: throw StatusException("picture", 404)
    }

    private suspend fun icons(): IconPacks = packing.withLock {
        packs ?: run {
            val manifest = manifest()
            suspend fun pack(pattern: String): ByteArray = withContext(Dispatchers.IO) {
                val named = manifest.resources.firstOrNull { it.scale <= 1 && Regex(pattern).matches(it.name) }
                    ?: throw IOException("Apple names no icons")
                val file = File(folder, named.name)
                if (file.exists()) return@withContext file.readBytes()
                val bytes = get(manifest.base + "icon/" + named.name, "icons").bytes
                if (named.sha1.isNotEmpty() && hex(MessageDigest.getInstance("SHA-1").digest(bytes)) != named.sha1)
                    throw IOException("The icons are not the ones named")
                keep(file, bytes)
                // Older ones are of no further use.
                folder.listFiles()?.forEach {
                    if (it.name != named.name && Regex(pattern).matches(it.name)) it.delete()
                }
                bytes
            }
            val kinds = pack("Default-\\d+\\.iconmappack")
            val looks = pack("Default_Icons-\\d+\\.iconconfigpack")
            val signs = pack("Default_Icons-\\d+\\.icondatapack")
            withContext(Dispatchers.Default) { IconPacks(kinds, looks, signs) }.also { packs = it }
        }
    }
}
