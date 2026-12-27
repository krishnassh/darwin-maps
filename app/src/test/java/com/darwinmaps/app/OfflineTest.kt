package com.darwinmaps.app

import com.darwinmaps.app.apple.AppleMaps
import com.darwinmaps.app.apple.StatusException
import com.darwinmaps.app.map.*
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.Random
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class OfflineTest {
    private val folder: File = createTempDirectory("offline").toFile()
    @After fun clean() { folder.deleteRecursively() }

    private val town = Area("1", "Town", "Somewhere", Box(27.10, 77.90, 27.12, 77.93))

    @Test
    fun packsSurviveBeingCutOff() {
        val file = File(folder, "a.pack")
        val pack = Pack(file)
        val r = Random(1)
        val all = (0..5000).associate { TileKey(Kind.Road, it % 2 == 0, 14, it % 71, it / 71).packed to ByteArray(r.nextInt(60)).also(r::nextBytes) }
        all.forEach { (k, v) -> pack.put(k, v) }
        pack.put(Offline.pictureKey("a", true), byteArrayOf(1))
        pack.close()
        file.appendBytes(byteArrayOf(0, 0, 0, 0, 0, 0, 0, 9, 0, 0, 1, 0, 5))
        val again = Pack(file)
        for ((k, v) in all) assertArrayEquals(v, again[k])
        assertArrayEquals(byteArrayOf(1), again[Offline.pictureKey("a", true)])
        assertNull(again[9])
        again.put(9, byteArrayOf(4))
        again.close()
        assertArrayEquals(byteArrayOf(4), Pack(file)[9])
        again.delete()
        assertNull(again[9])
        assertFalse(file.exists())
    }

    @Test
    fun makesOneTileOutOfAnother() {
        val r = Random(2)
        repeat(300) {
            val day = ByteArray(r.nextInt(6000)).also(r::nextBytes)
            // Colours changed here and there, and some left out or put in.
            val cut = if (day.size > 100) r.nextInt(day.size / 4) * 4 else 0
            val night = (day.copyOfRange(0, cut) + ByteArray(r.nextInt(5) * 4) + day.copyOfRange(minOf(day.size, cut + r.nextInt(3) * 8), day.size))
            repeat(r.nextInt(6)) { if (night.isNotEmpty()) night[r.nextInt(night.size)] = 7 }
            val how = Difference.make(day, night)
            assertArrayEquals(night, Difference.apply(day, how))
            if (day.size > 3000) assertTrue("${how.size} for ${day.size}", how.size < 400)
            // Nonsense is refused rather than fatal.
            if (how.isNotEmpty()) { how[r.nextInt(how.size)] = r.nextInt().toByte(); Difference.apply(day, how) }
        }
        assertArrayEquals(day(3), unsqueeze(squeeze(day(3))))
        assertNull(unsqueeze(byteArrayOf(1, 2, 3)))
    }

    private fun day(n: Int) = ByteArray(500) { (it * n).toByte() }

    @Test
    fun findsTheTilesOfAnArea() {
        for (z in 1..15) {
            val (xs, ys) = town.box.tiles(z)
            for ((lat, lon) in listOf(27.10 to 77.90, 27.12 to 77.93, 27.11 to 77.91)) {
                assertTrue((Mercator.x(lon) * (1 shl z)).toInt() in xs)
                assertTrue((Mercator.y(lat) * (1 shl z)).toInt() in ys)
            }
        }
        val fiji = Box(-20.0, 177.0, -16.0, -178.0)
        assertEquals(5.0, fiji.width, 1e-9)
        assertEquals(-18.0 to 179.5, fiji.middle)
        val (xs, _) = fiji.tiles(6)
        assertEquals(63..64, xs)
        val kept = Kept(Area("f", "Fiji", "", fiji), Detail.Main, false, 0, false, folder)
        assertTrue(kept.covers(Kind.Road, 6, 0, 34) && kept.covers(Kind.Road, 6, 63, 34) && !kept.covers(Kind.Road, 6, 1, 34))
        assertEquals(kept.total, kept.tiles().toSet().size.toLong())
        assertEquals(1..1, Box(-80.0, -180.0, 80.0, 180.0).tiles(1).first.let { it.count() - 1..it.count() - 1 })
        // All of India at street level is out of the question, and its main roads are not.
        val india = Box(6.55, 67.94, 35.68, 97.40)
        assertTrue(Detail.Streets.tiles(india) > OfflineMaps.MOST_TILES && Detail.Main.tiles(india) < OfflineMaps.MOST_TILES)
    }

    private class Source(val fail: (TileKey) -> Exception?) : OfflineSource {
        val asked: MutableList<TileKey> = Collections.synchronizedList(ArrayList())
        override suspend fun tile(key: TileKey): ByteArray {
            fail(key)?.let { throw it }
            asked += key
            return key.toString().repeat(20).toByteArray()
        }
        override suspend fun picture(name: String, dark: Boolean) = "$name$dark".toByteArray()
        override fun pictures(kind: Kind, tile: ByteArray) = if (kind == Kind.Place) listOf("poi/12/4:1,6:2") else emptyList()
    }

    @Test
    fun fetchesAndGoesOnLater() = runBlocking {
        val first = Source { if (it.z == 13) StatusException("tile", 404) else null }
        val maps = OfflineMaps(Offline(folder), first, CoroutineScope(coroutineContext + Job()))
        maps.add(town, Detail.Streets, true)
        val map = maps.list.single()
        withTimeout(20_000) { while (map.state != OfflineMap.State.Ready) delay(5) }
        assertEquals(1f, map.part)
        assertEquals(first.asked.toSet().size, first.asked.size)

        val offline = Offline(folder)
        assertTrue(offline.all.single().whole)
        val key = TileKey(Kind.Road, true, 15, (Mercator.x(77.915) * 32768).toInt(), (Mercator.y(27.11) * 32768).toInt())
        assertEquals(key.toString().repeat(20), String(offline.tile(key, false)!!))
        assertEquals(0, offline.tile(key.copy(z = 13, x = key.x / 4, y = key.y / 4), false)!!.size)
        assertNull(offline.tile(key.copy(x = 1), true))
        // Closer in than is kept, the nearest from further out stands in.
        assertEquals(key.copy(kind = Kind.Place), offline.above(TileKey(Kind.Place, true, 17, key.x * 4 + 1, key.y * 4 + 3)))
        assertNull(offline.above(TileKey(Kind.Place, true, 17, 5, 5)))
        assertEquals("poi/17/4:1,6:2true", String(offline.picture("poi/15/4:1,6:2", true)!!))
        maps.delete(map)
        withTimeout(5_000) { while (folder.list()!!.isNotEmpty()) delay(5) }
    }

    @Test
    fun asksForMoreAtOnceWhileThatGoesWell() = runBlocking {
        var time = 0L
        val throttle = Throttle { time }
        val under = java.util.concurrent.atomic.AtomicInteger()
        val most = java.util.concurrent.atomic.AtomicInteger()
        suspend fun many(n: Int, fail: Boolean = false) = coroutineScope {
            most.set(0)
            repeat(n) {
                launch(Dispatchers.Default) {
                    try {
                        throttle.use {
                            most.accumulateAndGet(under.incrementAndGet(), ::maxOf)
                            delay(2)
                            under.decrementAndGet()
                            if (fail) throw IOException()
                        }
                    } catch (e: IOException) {
                        // Asked for above.
                    }
                }
            }
        }
        many(600)
        assertEquals(Throttle.MOST, throttle.limit)
        assertTrue("${most.get()}", most.get() in Throttle.FIRST + 1..Throttle.MOST)
        // All that fail together count once.
        time += 10_000_000_000
        many(40, fail = true)
        assertEquals(Throttle.MOST / 2, throttle.limit)
        repeat(8) { time += 10_000_000_000; many(60, fail = true) }
        assertEquals(Throttle.LEAST, throttle.limit)
        many(3)
        many(60, fail = true)
        assertTrue("${most.get()}", most.get() <= Throttle.LEAST)
        // Being called off gives back what was held.
        repeat(20) { val job = launch(Dispatchers.Default) { throttle.use { delay(10_000) } }; delay(3); job.cancelAndJoin() }
        withTimeout(10_000) { many(600) }
        assertEquals(Throttle.MOST, throttle.limit)
    }

    @Test
    fun picksUpWhereItStopped() = runBlocking {
        var broken = true
        val source = Source { if (broken && it.z == 15) IllegalStateException() else null }
        // What is not a lost connection must not be hidden, but here it only stops the first try.
        val quiet = CoroutineScope(Dispatchers.Default + SupervisorJob() + CoroutineExceptionHandler { _, _ -> })
        OfflineMaps(Offline(folder), source, quiet).add(town, Detail.Streets, false)
        delay(1_500)
        broken = false
        source.asked.clear()
        val later = OfflineMaps(Offline(folder), source, quiet)
        val map = later.list.single()
        val before = map.kept.tiles().filter(map.kept::has).toSet()
        assertTrue(before.isNotEmpty())
        assertEquals(OfflineMap.State.Paused, map.state)
        later.resume(map)
        withTimeout(20_000) { while (map.state != OfflineMap.State.Ready) delay(5) }
        // Nothing that was there is fetched twice.
        assertEquals(source.asked.toSet().size, source.asked.size)
        assertTrue(source.asked.none(before::contains))
        // Without a night of its own, the day has to do.
        val key = map.kept.tiles().last()
        assertNotNull(Offline(folder).tile(key.copy(dark = true), true))
    }

    @Test
    fun showsKeptTilesWithoutAConnection() = runBlocking {
        val done = Source { null }
        val offline = Offline(folder)
        val maps = OfflineMaps(offline, done, CoroutineScope(coroutineContext + Job()))
        maps.add(town, Detail.Roads, true)
        withTimeout(20_000) { while (maps.list.single().state != OfflineMap.State.Ready) delay(5) }
        val got: MutableSet<TileKey> = Collections.synchronizedSet(HashSet())
        var failures = 0
        val scope = CoroutineScope(Dispatchers.Default + Job())
        val store = TileStore(scope, DiskCache(File(folder, "cache"), 1 shl 20), { throw IOException("No connection") },
            { key, _ -> got.add(key); true }, {}, { failures++ }, Dispatchers.Default, offline)
        val there = maps.list.single().kept.tiles().last { it.kind == Kind.Road }
        val deep = TileKey(Kind.Road, false, 15, there.x * 4, there.y * 4)
        store.want(longArrayOf(there.packed, deep.packed, deep.copy(kind = Kind.Building).packed))
        withTimeout(5_000) { while (there !in got) delay(5) }
        delay(200)
        assertEquals(setOf(there), got.toSet())
        assertEquals(0, failures)
        store.want(longArrayOf(TileKey(Kind.Road, false, 15, 3, 3).packed))
        withTimeout(5_000) { while (failures == 0) delay(5) }
        scope.cancel()
    }

    @Test
    fun readsAreas() {
        val answer = JSONObject("""{"mapsResult":[{"place":{"muid":"5","component":[{"value":[{"bounds":{"mapRegion":
            {"southLat":20,"westLng":80,"northLat":20.01,"eastLng":80.01},"displayMapRegion":
            {"southLat":6.5,"westLng":67.9,"northLat":35.6,"eastLng":97.3}}}]}]}},
            {"place":{"muid":"8","component":[{"value":[{"bounds":{"displayMapRegion":
            {"southLat":-52.8,"westLng":-179.1,"northLat":-29,"eastLng":179.3}}}]},{"value":[{"placeInfo":{"center":{"lat":-41,"lng":173}}}]},
            {"value":[{"factoid":{"number":268000,"unit":"UNIT_TYPE_SQUARE_KILOMETERS"}}]}]}}],"globalResult":{"autocompleteResult":{"sections":[
            {"entries":[{"highlightMain":{"line":"India"},"address":{"opaqueGeoId":"5","placeType":"COUNTRY"}},
            {"highlightMain":{"line":"New Zealand"},"address":{"opaqueGeoId":"8","placeType":"COUNTRY"}},
            {"highlightMain":{"line":"Nowhere"},"address":{"opaqueGeoId":"6","placeType":"LOCALITY"}},
            {"highlightMain":{"line":"India Gate"},"business":{"muid":"7"}}]}]}}}""")
        val (india, zealand) = AppleMaps.areas(answer).also { assertEquals(2, it.size) }
        assertEquals(Area("5", "India", "", Box(6.5, 67.9, 35.6, 97.3)), india)
        assertTrue(zealand.box.north > -34.4 && zealand.box.south < -47.3 && zealand.box.width in 14.0..22.0)
    }
}
