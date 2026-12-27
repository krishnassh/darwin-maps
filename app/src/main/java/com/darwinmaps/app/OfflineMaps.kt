package com.darwinmaps.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.darwinmaps.app.apple.StatusException
import com.darwinmaps.app.map.Area
import com.darwinmaps.app.map.Detail
import com.darwinmaps.app.map.Kept
import com.darwinmaps.app.map.Kind
import com.darwinmaps.app.map.Offline
import com.darwinmaps.app.map.TileKey
import com.darwinmaps.app.map.squeeze
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext

/** What a download needs from outside. */
interface OfflineSource {
    suspend fun tile(key: TileKey): ByteArray
    suspend fun picture(name: String, dark: Boolean): ByteArray
    /** The names of the pictures that a tile shows. */
    fun pictures(kind: Kind, tile: ByteArray): List<String>
}

/** A map on the phone, as the list of them shows it. */
class OfflineMap(val kept: Kept) {
    enum class State { Waiting, Loading, Paused, Ready }

    var state by mutableStateOf(if (kept.whole) State.Ready else State.Paused)
    var done by mutableIntStateOf(0)
    var bytes by mutableLongStateOf(kept.pack.bytes)
    var problem by mutableStateOf<String?>(null)
    val part get() = if (kept.total == 0L) 1f else (done / kept.total.toFloat()).coerceIn(0f, 1f)
}

/** Fetches maps to keep, one after the other. */
class OfflineMaps(val offline: Offline, private val source: OfflineSource, private val scope: CoroutineScope) {
    var list by mutableStateOf(offline.all.map(::OfflineMap))
        private set
    private var work: Job? = null
    /** The one being fetched. */
    var current by mutableStateOf<OfflineMap?>(null)
        private set
    /** Told when there is something to do, which should go on even with the app out of sight. */
    var onWork: () -> Unit = {}

    val busy get() = work?.isActive == true

    /** Bytes that can still be written, less some for the phone itself. */
    fun room() = (generateSequence(offline.folder) { it.parentFile }.firstOrNull { it.exists() }?.usableSpace ?: 0) - (200L shl 20)

    fun add(area: Area, detail: Detail, night: Boolean) {
        val kept = Kept(area, detail, night, System.currentTimeMillis(), false, offline.folder)
        try {
            kept.save(false)
        } catch (e: IOException) {
            return
        }
        offline.all += kept
        val map = OfflineMap(kept)
        list = list + map
        resume(map)
    }

    fun resume(map: OfflineMap) {
        if (map.state != OfflineMap.State.Paused) return
        map.problem = null
        map.state = OfflineMap.State.Waiting
        if (!busy) work = scope.launch { run() }
        onWork()
    }

    fun pause(map: OfflineMap) {
        val was = map.state
        if (was == OfflineMap.State.Ready) return
        map.state = OfflineMap.State.Paused
        if (was == OfflineMap.State.Loading) next()
    }

    fun pauseAll() = list.forEach { if (it.state == OfflineMap.State.Waiting) pause(it) }.also { current?.let(::pause) }

    fun delete(map: OfflineMap) {
        val old = if (map === current) work else null
        list = list - map
        offline.all -= map.kept
        map.state = OfflineMap.State.Paused
        if (old != null) next()
        // Nobody may still be writing to it.
        scope.launch(Dispatchers.IO) {
            old?.join()
            map.kept.delete()
        }
    }

    /** Leaves the one being fetched for the next that waits. */
    private fun next() {
        val old = work
        work = scope.launch {
            old?.cancelAndJoin()
            run()
        }
    }

    private suspend fun run() {
        while (true) {
            val map = list.firstOrNull { it.state == OfflineMap.State.Waiting } ?: break
            current = map
            map.state = OfflineMap.State.Loading
            try {
                fetch(map)
                map.state = OfflineMap.State.Ready
            } catch (e: IOException) {
                map.state = OfflineMap.State.Paused
                map.problem = when {
                    room() <= 0 -> "The phone is full"
                    e is StatusException && e.status in listOf(401, 403, 429) -> "Apple isn't giving out maps right now"
                    else -> "The connection was lost"
                }
            } finally {
                current = null
            }
        }
    }

    private suspend fun fetch(map: OfflineMap) = withContext(Dispatchers.IO) {
        val kept = map.kept
        val done = AtomicInteger()
        val tiles = kept.tiles().iterator()
        val pictures = ConcurrentHashMap.newKeySet<String>()
        map.done = 0
        val throttle = Throttle()
        // Working on many tiles at once must leave the processor to the map.
        val work = Dispatchers.Default.limitedParallelism(maxOf(2, Runtime.getRuntime().availableProcessors() / 2))
        suspend fun pictures(kind: Kind, tile: ByteArray) = coroutineScope {
            for (name in source.pictures(kind, tile).map(Offline::plain)) {
                if (pictures.size > MOST_PICTURES || !pictures.add(name)) continue
                for (dark in if (kept.night) listOf(false, true) else listOf(false)) {
                    val key = Offline.pictureKey(name, dark)
                    // The map can do without one, so it isn't worth stopping for.
                    if (key !in kept.pack) launch {
                        val picture = try {
                            patiently(throttle) { source.picture(name, dark) }
                        } catch (e: IOException) {
                            return@launch
                        }
                        kept.pack.put(key, picture)
                    }
                }
            }
        }
        try {
            coroutineScope {
                repeat(if (kept.night) Throttle.MOST * 3 / 4 else Throttle.MOST * 5 / 4) {
                    launch {
                        while (true) {
                            val key = synchronized(tiles) { if (tiles.hasNext()) tiles.next() else null } ?: break
                            if (!kept.has(key)) {
                                if (room() <= 0) throw IOException("Full")
                                val night = if (kept.night) async { patiently(throttle) { source.tile(key.copy(dark = true)) } } else null
                                val day = patiently(throttle) { source.tile(key) }
                                val dark = night?.await()
                                // Before the tile, whose being there says that nothing of it is missing.
                                pictures(key.kind, day)
                                withContext(work) { kept.put(key, day, dark) }
                            }
                            val n = done.incrementAndGet()
                            if (n % 16 == 0) {
                                map.done = n
                                map.bytes = kept.pack.bytes
                            }
                        }
                    }
                }
            }
            withContext(NonCancellable) { kept.save(true) }
        } finally {
            map.done = done.get()
            map.bytes = kept.pack.bytes
        }
    }

    /** Tries again for about a minute before giving up. */
    private suspend fun patiently(throttle: Throttle, get: suspend () -> ByteArray): ByteArray {
        var wait = 1_000L
        while (true) {
            try {
                return throttle.use(get)
            } catch (e: StatusException) {
                // Apple has nothing there.
                if (e.status == 400 || e.status == 404) return ByteArray(0)
                if (wait > LONGEST) throw e
            } catch (e: IOException) {
                if (wait > LONGEST) throw e
            }
            delay(wait)
            wait *= 2
        }
    }

    companion object {
        private const val LONGEST = 32_000L
        private const val MOST_PICTURES = 4_000
        /** More than this would take hours, and Apple's patience. */
        const val MOST_TILES = 100_000L
        /** Tiles that come in a second, in both looks, on a usual connection. */
        private const val PACE = 15

        /** About how long it takes, in minutes. */
        fun minutes(tiles: Long, night: Boolean) = maxOf(1, tiles / (if (night) PACE else PACE * 3 / 2) / 60)
    }
}

/**
 * How many requests are under way at once. Apple takes most of a second over each, however many
 * there are, so that more of them is what makes a download quick. They grow in number for as long
 * as the line and Apple keep up, and are halved when either doesn't.
 */
class Throttle(private val now: () -> Long = System::nanoTime) {
    // What may not be used yet is held back from the start.
    private val gate = Semaphore(MOST, MOST - FIRST)
    /** To be held back as soon as somebody is done. */
    private var owed = 0
    private var good = 0
    private var cut: Long? = null
    var limit = FIRST
        private set

    suspend fun <T> use(get: suspend () -> T): T {
        gate.acquire()
        try {
            val start = now()
            return try {
                get().also { note(now() - start < SLOW) }
            } catch (e: IOException) {
                // That there is nothing is an answer like any other.
                note(e is StatusException && (e.status == 400 || e.status == 404))
                throw e
            }
        } finally {
            synchronized(this) { if (owed > 0) owed-- else gate.release() }
        }
    }

    @Synchronized private fun note(well: Boolean) {
        if (well) {
            if (limit < MOST && ++good >= STEP) {
                good = 0
                limit++
                if (owed > 0) owed-- else gate.release()
            }
            return
        }
        good = 0
        // Those that were under way together fail together, which counts once.
        if (cut.let { it != null && now() - it < PAUSE }) return
        cut = now()
        val less = maxOf(LEAST, limit / 2)
        owed += limit - less
        limit = less
    }

    companion object {
        const val MOST = 48
        const val FIRST = 12
        const val LEAST = 3
        /** Good answers for each one more. */
        private const val STEP = 4
        private const val SLOW = 8_000_000_000L
        private const val PAUSE = 5_000_000_000L
    }
}
