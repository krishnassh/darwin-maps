package com.darwinmaps.app.map

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class Kind(val path: String) { Land("standard"), Road("road"), Place("poi"), Building("building"), Satellite("satellite") }

data class TileKey(val kind: Kind, val dark: Boolean, val z: Int, val x: Int, val y: Int) {
    /** In one number, as the native map has it: see Key in tile.h. */
    val packed get() = kind.ordinal.toLong() shl 46 or ((if (dark) 1L else 0L) shl 45) or
        (z.toLong() shl 40) or (x.toLong() shl 20) or y.toLong()

    constructor(packed: Long) : this(
        Kind.entries[(packed shr 46).toInt() and 7], packed shr 45 and 1 == 1L,
        (packed shr 40).toInt() and 31, (packed shr 20).toInt() and 0xfffff, packed.toInt() and 0xfffff)
}

/** Files fetched before, the least recently used thrown away when there are too many. */
class DiskCache(private val folder: File, private val most: Long, private val days: Int = 30) {
    private var written = most / 10

    private fun file(name: String) = File(folder, MessageDigest.getInstance("SHA-256")
        .digest(name.toByteArray()).joinToString("") { "%02x".format(it) })

    fun read(name: String): ByteArray? {
        val file = file(name)
        val made = file.lastModified()
        if (made == 0L || System.currentTimeMillis() - made > days * 86_400_000L) return null
        return try { file.readBytes() } catch (e: IOException) { null }
    }

    /** Writes the file whole or not at all. Losing it only means fetching it again. */
    fun write(name: String, data: ByteArray) {
        try {
            folder.mkdirs()
            val part = File.createTempFile("part", null, folder)
            part.writeBytes(data)
            if (!part.renameTo(file(name))) part.delete()
            if (add(data.size)) trim()
        } catch (e: IOException) {
            // A full disk only means no cache.
        }
    }

    @Synchronized private fun add(bytes: Int): Boolean {
        written += bytes
        return (written > most / 10).also { if (it) written = 0 }
    }

    private fun trim() {
        val files = folder.listFiles().orEmpty().sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= most) return
            total -= file.length()
            file.delete()
        }
    }
}

/** Fetches the tiles the map asks for, and hands them over. */
class TileStore(
    private val scope: CoroutineScope,
    private val cache: DiskCache,
    private val fetch: suspend (TileKey) -> ByteArray,
    /** Takes a tile, and returns whether it was whole. */
    private val deliver: (TileKey, ByteArray) -> Boolean,
    private val arrived: () -> Unit,
    private val failed: (Exception) -> Unit,
    /** Where tiles are read, which is hard work. */
    private val reading: CoroutineContext = Dispatchers.Default,
    /** What the user keeps on the phone. */
    private val offline: Offline? = null,
    /** Sees to it that tiles can be read. */
    private val ready: suspend () -> Unit = {},
) {
    private val jobs = HashMap<Long, Job>()
    // Buildings are the heaviest, and must not hold up the rest.
    private val network = Semaphore(12)
    private val heavy = Semaphore(2)
    private val again = MutableSharedFlow<Unit>()
    /** Tiles from further out that stand in for wanted ones. */
    private val lent = HashSet<Long>()

    /** Starts fetching [keys], most wanted first, and gives up on all others. */
    @Synchronized fun want(keys: LongArray) {
        val wanted = keys.toHashSet()
        jobs.entries.removeAll { (key, job) -> (key !in wanted).also { if (it) job.cancel() } }
        if (lent.isNotEmpty()) {
            val above = HashSet<Long>()
            for (key in keys.map(::TileKey)) for (up in 1..minOf(6, key.z)) above += key.copy(z = key.z - up, x = key.x shr up, y = key.y shr up).packed
            lent.retainAll(above)
        }
        for (key in keys) if (jobs[key]?.isActive != true) jobs[key] = scope.launch(Dispatchers.IO) { load(TileKey(key)) }
    }

    /** Without the tile, shows what there is of its ground on the phone. Returns whether there is any. */
    private suspend fun lend(key: TileKey): Boolean {
        val above = offline?.above(key) ?: return false
        if (synchronized(this) { lent.add(above.packed) }) offline.tile(above, true)?.let { withContext(reading) { deliver(above, it) } }
        return true
    }

    /** Tries until the tile has come or is no longer wanted. */
    private suspend fun load(key: TileKey) {
        // Both looks of the map are drawn from the same tile.
        val name = "${key.kind.path}/${key.z}/${key.x}/${key.y}"
        while (true) {
            try {
                ready()
                val kept = cache.read(name)
                if (kept != null && withContext(reading) { deliver(key, kept) }) return arrived()
                offline?.tile(key, false)?.let { if (withContext(reading) { deliver(key, it) }) return arrived() }
                lend(key)
                val data = (if (key.kind == Kind.Building) heavy else network).withPermit { fetch(key) }
                if (!withContext(reading) { deliver(key, data) }) throw IOException("The tile can't be read")
                cache.write(name, data)
                return arrived()
            } catch (e: IOException) {
                offline?.tile(key, true)?.let { if (withContext(reading) { deliver(key, it) }) return }
                // Buildings aren't missed where the streets are there.
                val fine = lend(key) || key.kind == Kind.Building && offline?.above(key.copy(kind = Kind.Road)) != null
                if (!fine) failed(e)
                withTimeoutOrNull(5_000) { again.first() }
            }
        }
    }

    /** Asks at once for what failed to load. */
    fun retryNow() {
        scope.launch { again.emit(Unit) }
    }
}
