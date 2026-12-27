package com.darwinmaps.app.routing

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.hypot

/** Across a tile, as the renderer has it: see EXTENT in tile.h. */
const val EXTENT = 8192

/** The layer of a style that most roads are on. */
const val GROUND = 5

/** What kind of way a stretch of road is, as far as the way Apple draws it says. */
enum class RoadClass {
    /** Ways for people on foot, such as steps and passages. */
    Path,
    /** Alleys, and the ways into places. */
    Service,
    Street, Secondary, Primary, Trunk, Motorway;

    companion object {
        /** From a style's layer and its order among the roads, or null for what nobody travels on. */
        fun of(layer: Int, order: Int): RoadClass? = when {
            // Ferries, and the borders of countries and states.
            layer == 3 || layer >= 19 -> null
            // Railways are on the lower layers too, under all other ways.
            layer == 4 && order == 0 -> null
            layer == 4 -> if (order < 9) Path else Service
            order >= 13 -> Motorway
            order >= 11 -> Trunk
            order >= 9 -> Primary
            order == 8 -> Secondary
            else -> Street
        }
    }
}

/** One straight piece of road, in the units of its tile, with y down. */
class Piece(
    val x0: Int, val y0: Int, val x1: Int, val y1: Int,
    val kind: RoadClass,
    /** Travelled only from the first end to the second. */
    val oneWay: Boolean,
    var name: String = "",
    /** The layer it is drawn on: roads on different ones, as in a tunnel, pass each other by. */
    val level: Int = GROUND,
)

/**
 * Reads the roads and their names out of one of Apple's road tiles, which are FlatBuffers. The
 * renderer reads the same tiles in tile.cpp. A damaged tile gives nothing.
 */
object RoadTile {
    fun read(data: ByteArray, zoom: Int): List<Piece> = try {
        if (data.isEmpty()) emptyList() else Reading(ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN), zoom).pieces()
    } catch (e: IndexOutOfBoundsException) {
        emptyList()
    } catch (e: IllegalArgumentException) {
        emptyList()
    }

    private class Table(val b: ByteBuffer, val at: Int) {
        /** Where field [i] is, or 0 if it is absent. */
        fun field(i: Int): Int {
            val v = at - b.getInt(at)
            val slot = 4 + 2 * i
            if (slot >= b.getShort(v).toInt() and 0xffff) return 0
            val offset = b.getShort(v + slot).toInt() and 0xffff
            return if (offset == 0) 0 else at + offset
        }

        fun byte(i: Int) = field(i).let { if (it == 0) 0 else b.get(it).toInt() and 0xff }
        fun int(i: Int) = field(i).let { if (it == 0) 0 else b.getInt(it) }
        fun long(i: Int) = field(i).let { if (it == 0) 0L else b.getLong(it) }
        fun follow(from: Int) = from + b.getInt(from)
        fun table(i: Int) = field(i).let { if (it == 0) null else Table(b, follow(it)) }
        /** Where the elements of a list start. */
        fun start(i: Int) = field(i).let { if (it == 0) 0 else follow(it) + 4 }
        fun count(i: Int, each: Int = 1): Int {
            val n = if (field(i) == 0) 0 else b.getInt(follow(field(i)))
            require(n >= 0 && n.toLong() * each <= b.limit())
            return n
        }

        fun tables(i: Int): List<Table> {
            val first = start(i)
            return List(count(i, 4)) { Table(b, follow(first + 4 * it)) }
        }

        fun text(i: Int): String {
            val bytes = ByteArray(count(i))
            val first = start(i)
            for (k in bytes.indices) bytes[k] = b.get(first + k)
            return String(bytes)
        }
    }

    private class Reading(val b: ByteBuffer, val zoom: Int) {
        private val top = Table(b, b.getInt(0))
        private val styles = HashMap<Long, Table>()

        fun pieces(): List<Piece> {
            for (entry in top.tables(2)) {
                val style = entry.table(1) ?: continue
                if (style.field(0) != 0) styles[style.long(0)] = style
            }
            val points = top.table(1)?.tables(2).orEmpty()
            val out = ArrayList<Piece>()
            for (road in top.tables(3)) {
                val ref = road.tables(4).minByOrNull { abs(it.byte(0) - zoom) } ?: continue
                val style = styles[ref.long(1)] ?: continue
                val kind = RoadClass.of(style.byte(2), style.byte(1)) ?: continue
                val list = points.getOrNull(road.byte(0)) ?: continue
                val count = road.int(2)
                require(count >= 0 && count <= b.limit() / 4)
                val from = list.start(0) + 4 * road.long(1).toInt()
                val oneWay = road.byte(7) == 1
                // The minor ways, on the layer below, do meet the roads.
                val level = style.byte(2).let { if (it == 4) GROUND else it }
                var lastX = 0
                var lastY = 0
                var jumped = false
                for (i in 0 until count) {
                    val raw = b.getInt(from + 4 * i)
                    val x = (raw and 0x7fff) - 8191
                    val y = EXTENT - ((raw ushr 16 and 0x7fff) - 8191)
                    // As the renderer has it, what is between two flagged points is not there.
                    val jump = raw < 0
                    if (i > 0 && (x != lastX || y != lastY) && !(jump && jumped))
                        out += Piece(lastX, lastY, x, y, kind, oneWay, level = level)
                    lastX = x
                    lastY = y
                    jumped = jump
                }
            }
            name(out)
            return out
        }

        /** A name is written along its road, but doesn't say which road that is. */
        private fun name(pieces: List<Piece>) {
            if (pieces.isEmpty()) return
            val grid = HashMap<Int, MutableList<Piece>>()
            fun cell(x: Int, y: Int) = (x shr CELL) * 1000 + (y shr CELL)
            for (p in pieces) {
                for (cx in (minOf(p.x0, p.x1) - NEAR_ROAD shr CELL)..(maxOf(p.x0, p.x1) + NEAR_ROAD shr CELL)) {
                    for (cy in (minOf(p.y0, p.y1) - NEAR_ROAD shr CELL)..(maxOf(p.y0, p.y1) + NEAR_ROAD shr CELL)) {
                        grid.getOrPut(cx * 1000 + cy) { ArrayList() } += p
                    }
                }
            }
            for (t in top.tables(8)) {
                val text = readable(t.text(14).trim())
                if (text.isEmpty()) continue
                val curves = t.tables(5).minByOrNull { abs(it.byte(0) - zoom) } ?: continue
                val first = curves.start(1)
                for (c in 0 until curves.count(1, 16)) {
                    val at = first + 16 * c
                    fun x(k: Int) = b.getShort(at + 4 * k).toFloat()
                    fun y(k: Int) = (EXTENT - b.getShort(at + 4 * k + 2)).toFloat()
                    for (s in floatArrayOf(0.2f, 0.5f, 0.8f)) {
                        val u = 1 - s
                        fun along(v: (Int) -> Float) = u * u * u * v(0) + 3 * u * u * s * v(1) + 3 * u * s * s * v(2) + s * s * s * v(3)
                        fun slope(v: (Int) -> Float) = u * u * (v(1) - v(0)) + 2 * u * s * (v(2) - v(1)) + s * s * (v(3) - v(2))
                        val px = along(::x)
                        val py = along(::y)
                        // A street's name often lies along its pavement, so the road beside that is
                        // looked for apart from it, and further off.
                        val among = grid[cell(px.toInt(), py.toInt())].orEmpty()
                        val (paths, roads) = among.partition { it.kind == RoadClass.Path }
                        nearest(roads, NEAR_ROAD, px, py, slope(::x), slope(::y))?.name = text
                        nearest(paths, NEAR, px, py, slope(::x), slope(::y))?.name = text
                    }
                }
            }
            spread(pieces)
        }

        private fun nearest(among: List<Piece>, within: Int, x: Float, y: Float, tx: Float, ty: Float): Piece? {
            var best: Piece? = null
            var least = within.toFloat()
            for (p in among) {
                val dx = (p.x1 - p.x0).toFloat()
                val dy = (p.y1 - p.y0).toFloat()
                val along = (((x - p.x0) * dx + (y - p.y0) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
                val away = hypot(p.x0 + along * dx - x, p.y0 + along * dy - y)
                if (away >= least || abs(tx * dx + ty * dy) < ALIGNED * hypot(tx, ty) * hypot(dx, dy)) continue
                best = p
                least = away
            }
            return best
        }

        /** A name stands in a few places only. It holds for as long as the road goes straight on. */
        private fun spread(pieces: List<Piece>) {
            val at = HashMap<Long, MutableList<Piece>>()
            fun key(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)
            for (p in pieces) {
                at.getOrPut(key(p.x0, p.y0)) { ArrayList(2) } += p
                at.getOrPut(key(p.x1, p.y1)) { ArrayList(2) } += p
            }
            val queue = ArrayDeque(pieces.filter { it.name.isNotEmpty() })
            while (queue.isNotEmpty()) {
                val from = queue.removeFirst()
                for (end in 0..1) {
                    val x = if (end == 0) from.x0 else from.x1
                    val y = if (end == 0) from.y0 else from.y1
                    for (next in at[key(x, y)].orEmpty()) {
                        if (next.name.isNotEmpty() || next.kind != from.kind || next.oneWay != from.oneWay) continue
                        val ax = (from.x1 - from.x0).toFloat()
                        val ay = (from.y1 - from.y0).toFloat()
                        val bx = (next.x1 - next.x0).toFloat()
                        val by = (next.y1 - next.y0).toFloat()
                        if (abs(ax * bx + ay * by) < ALIGNED * hypot(ax, ay) * hypot(bx, by)) continue
                        next.name = from.name
                        queue += next
                    }
                }
            }
        }
    }

    /** The tiles have street names in capitals, which a voice would spell out. */
    fun readable(name: String): String {
        if (name.none { it.isLetter() } || name.any { it.isLowerCase() }) return name
        val out = StringBuilder(name.lowercase())
        for (i in out.indices) {
            val starts = i == 0 || out[i - 1] == ' ' || out[i - 1] == '-' || out[i - 1] == '/' ||
                // As in O'Farrell, but not as in Macy's.
                out[i - 1] == '\'' && (i == 2 || i > 2 && out[i - 3] == ' ')
            if (starts) out.setCharAt(i, out[i].uppercaseChar())
        }
        return out.toString()
    }

    /** The side of the cells that pieces are sorted into, as a power of two. */
    private const val CELL = 9
    /** How far a name can be from its path, and from its road, in the units of a tile. */
    private const val NEAR = 60
    private const val NEAR_ROAD = 100
    /** The cosine of the most that two directions of one road differ. */
    private const val ALIGNED = 0.9f
}
