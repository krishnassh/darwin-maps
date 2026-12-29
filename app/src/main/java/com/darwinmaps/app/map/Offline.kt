package com.darwinmaps.app.map

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import org.json.JSONException
import org.json.JSONObject

/** Degrees. [east] is less than [west] where the date line lies between. */
data class Box(val south: Double, val west: Double, val north: Double, val east: Double) {
    val width get() = (east - west).let { if (it < 0) it + 360 else it }
    val squareKm get() = (north - south) * 111.2 * width * 111.2 * cos(Math.toRadians((north + south) / 2))
    val middle get() = (south + north) / 2 to ((west + width / 2 + 540) % 360 - 180)

    /** The tiles of a zoom that touch it, as columns, which can go on past the last one, and rows. */
    fun tiles(z: Int): Pair<IntRange, IntRange> {
        val n = 1 shl z
        fun place(at: Double) = floor(at * n).toInt()
        val first = place(Mercator.x(west)).coerceIn(0, n - 1)
        val last = place(Mercator.x(west) + width / 360)
        return first..minOf(last, first + n - 1) to
            place(Mercator.y(north.coerceAtMost(85.0))).coerceIn(0, n - 1)..place(Mercator.y(south.coerceAtLeast(-85.0))).coerceIn(0, n - 1)
    }
}

/** A city, a state or a country. */
data class Area(val id: String, val name: String, val note: String, val box: Box)

/** How much of an area to keep. The names of the zooms are those that the map asks for: see frame() in map.cpp. */
enum class Detail(val title: String, val note: String, private val road: Int, private val land: Int, private val place: Int) {
    Main("Main Roads", "Towns, highways and borders", 10, 10, 10),
    Roads("All Roads", "Down to neighborhoods", 13, 12, 12),
    Streets("Streets and Places", "Every street, with shops and sights", 15, 14, 15),
    Buildings("Everything", "With buildings and smaller places", 15, 14, 16);

    val layers: List<Pair<Kind, Int>> by lazy {
        val all = ArrayList<Pair<Kind, Int>>()
        LAND.filter { it <= land }.mapTo(all) { Kind.Land to it }
        (3..road).mapTo(all) { Kind.Road to it }
        PLACE.filter { it <= place }.mapTo(all) { Kind.Place to it }
        if (this == Buildings) all += Kind.Building to 15
        // From far to near, so that a part of it is of use already.
        all.sortedBy { it.second }
    }

    fun tiles(box: Box): Long = layers.sumOf { (_, z) -> box.tiles(z).let { (x, y) -> x.count().toLong() * y.count() } }

    /** About how many bytes it will take. */
    fun bytes(box: Box, night: Boolean): Long {
        // Towns are full and the country between them is empty, and the larger an area the more it has of that.
        val town = (1 - ln(box.squareKm.coerceAtLeast(1.0) / 1_000) / ln(12.0)).coerceIn(0.05, 1.0)
        return (layers.sumOf { (kind, z) ->
            val (country, city) = size(kind, z)
            box.tiles(z).let { (x, y) -> x.count().toLong() * y.count() } * (country + (city - country) * town)
        } * 1024 * if (night) 1.1 else 1.0).toLong()
    }

    private companion object {
        val LAND = (1..8) + listOf(10, 12, 14)
        val PLACE = listOf(4, 6, 7, 9, 10, 12, 13, 14, 15, 16)

        /** Thousands of bytes of a tile, in the country and in town, as measured in India and California. */
        fun size(kind: Kind, z: Int): Pair<Double, Double> = when (kind) {
            Kind.Land -> if (z <= 8) 157.0 to 157.0 else if (z == 10) 117.0 to 150.0 else if (z == 12) 52.0 to 148.0 else 11.0 to 46.0
            Kind.Road -> if (z <= 9) 13.0 to 17.0 else when (z) {
                10 -> 19.0 to 40.0; 11 -> 47.0 to 220.0; 12 -> 38.0 to 130.0; 13 -> 25.0 to 86.0; 14 -> 12.5 to 45.0; else -> 8.5 to 24.0
            }
            Kind.Place -> if (z >= 16) 2.0 to 17.0 else 5.5 to 23.0
            else -> 8.0 to 220.0
        }
    }
}

/** An area on the phone, or on its way there. */
class Kept(val area: Area, val detail: Detail, val night: Boolean, val since: Long, whole: Boolean, private val folder: File) {
    val file = "%016x".format(hash("${area.id}/$since"))
    val pack = Pack(File(folder, "$file.pack"))
    val total = detail.tiles(area.box)
    /** Whether everything is there. */
    @Volatile var whole = whole
        private set

    fun covers(kind: Kind, z: Int, x: Int, y: Int): Boolean {
        if (kind to z !in detail.layers) return false
        val (xs, ys) = area.box.tiles(z)
        return y in ys && (x in xs || x + (1 shl z) in xs)
    }

    /** Every tile it is to have, by its day. */
    fun tiles() = sequence {
        for ((kind, z) in detail.layers) {
            val (xs, ys) = area.box.tiles(z)
            for (y in ys) for (x in xs) yield(TileKey(kind, false, z, x and (1 shl z) - 1, y))
        }
    }

    /** Whether a tile is there in each look that it should have. */
    fun has(day: TileKey) = day.packed in pack && (!night || day.copy(dark = true).packed in pack)

    fun put(day: TileKey, light: ByteArray, dark: ByteArray?) {
        if (dark != null) pack.put(day.copy(dark = true).packed, squeeze(Difference.make(light, dark)))
        pack.put(day.packed, squeeze(light))
    }

    /** A tile, in the other look if it has only that one. */
    fun tile(key: TileKey): ByteArray? {
        val light = pack[key.copy(dark = false).packed]?.let(::unsqueeze) ?: return null
        if (!key.dark) return light
        return pack[key.packed]?.let(::unsqueeze)?.let { Difference.apply(light, it) } ?: light
    }

    fun save(whole: Boolean) {
        this.whole = whole
        folder.mkdirs()
        val part = File(folder, "$file.part")
        part.writeText(JSONObject().put("id", area.id).put("name", area.name).put("note", area.note)
            .put("south", area.box.south).put("west", area.box.west).put("north", area.box.north).put("east", area.box.east)
            .put("format", FORMAT).put("detail", detail.name).put("night", night).put("since", since).put("whole", whole).toString())
        if (!part.renameTo(File(folder, "$file.json"))) throw IOException("Can't write")
    }

    fun delete() {
        File(folder, "$file.json").delete()
        pack.delete()
    }

    companion object {
        fun read(file: File): Kept? = try {
            val o = JSONObject(file.readText())
            // What was kept in an older format can't be read any more, and is there to be fetched again.
            val old = o.optInt("format") != FORMAT
            if (old) File(file.parentFile, file.name.removeSuffix(".json") + ".pack").delete()
            Kept(Area(o.getString("id"), o.getString("name"), o.getString("note"),
                Box(o.getDouble("south"), o.getDouble("west"), o.getDouble("north"), o.getDouble("east"))),
                Detail.valueOf(o.getString("detail")), o.getBoolean("night"), o.getLong("since"), !old && o.getBoolean("whole"),
                file.parentFile!!)
        } catch (e: JSONException) {
            null
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }

        private const val FORMAT = 2

        fun hash(text: String): Long =
            java.nio.ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(text.toByteArray())).getLong()
    }
}

/** The parts of the map that are kept on the phone. For any thread. */
class Offline(val folder: File) {
    val all = CopyOnWriteArrayList<Kept>()

    init {
        folder.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull(Kept::read).sortedBy { it.since }.forEach(all::add)
    }

    /** A tile. After a month only [old] ones are left, which are for when no newer one can be had. */
    fun tile(key: TileKey, old: Boolean): ByteArray? = all.firstNotNullOfOrNull {
        if ((old || System.currentTimeMillis() - it.since < MONTH) && it.covers(key.kind, key.z, key.x, key.y)) it.tile(key) else null
    }

    /** The nearest tile from further out that can stand in for one that is missing. */
    fun above(key: TileKey): TileKey? {
        if (all.isEmpty() || key.kind == Kind.Satellite || key.kind == Kind.Building) return null
        for (up in 1..minOf(6, key.z)) {
            val k = key.copy(z = key.z - up, x = key.x shr up, y = key.y shr up)
            if (all.any { it.covers(k.kind, k.z, k.x, k.y) && k.copy(dark = false).packed in it.pack }) return k
        }
        return null
    }

    /** One of Apple's pictures, whatever the zoom it is asked for at. */
    fun picture(name: String, dark: Boolean): ByteArray? {
        if (all.isEmpty()) return null
        for (look in if (dark) listOf(true, false) else listOf(false)) {
            val key = pictureKey(plain(name), look)
            all.firstNotNullOfOrNull { it.pack[key] }?.let { return it }
        }
        return null
    }

    companion object {
        const val MONTH = 30 * 86_400_000L

        /** Icons are the same at every zoom. */
        fun plain(name: String) = if (name.startsWith("poi/")) "poi/17/" + name.substringAfter("poi/").substringAfter('/') else name

        /** Negative, which no tile's number is. */
        fun pictureKey(name: String, dark: Boolean) = Kept.hash("$dark/$name") or Long.MIN_VALUE
    }
}
