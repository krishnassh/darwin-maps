// Apple's icons for kinds of places, drawn from the packs that the iPhone downloads. Nothing of Apple's is
// part of this app: the packs are fetched like tiles are.

package com.darwinmaps.app.apple

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.hypot

/** Across a drawn icon, in pixels: three for each dp that it takes on the map. */
const val ICON_SIZE = 54

/** What the tiles call the attribute that says what kind a place is. */
private const val KIND = 6
/** Which of a pack's many ways of drawing an icon: the largest, with the colours of iOS now. */
private const val DETAIL = 8
private const val PALETTE = 10
private const val STYLE = 4

private fun bytes(data: ByteArray) = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)

private fun inflate(data: ByteArray, from: Int): ByteArray {
    val inflater = Inflater()
    try {
        inflater.setInput(data, from, data.size - from)
        val out = ByteArrayOutputStream()
        val part = ByteArray(1 shl 16)
        while (!inflater.finished()) {
            val got = inflater.inflate(part)
            if (got == 0 && !inflater.finished()) throw IOException("A pack is cut short")
            out.write(part, 0, got)
        }
        return out.toByteArray()
    } finally {
        inflater.end()
    }
}

/** How many bytes the stream at [from] takes. */
private fun compressed(data: ByteArray, from: Int): Int {
    val inflater = Inflater()
    try {
        inflater.setInput(data, from, data.size - from)
        val part = ByteArray(1 shl 14)
        while (!inflater.finished() && inflater.inflate(part) > 0) Unit
        return inflater.bytesRead.toInt()
    } finally {
        inflater.end()
    }
}

private fun ByteArray.indexOfStream(from: Int): Int {
    var i = from
    while (i < size - 1 && !(this[i] == 0x78.toByte() && this[i + 1] == 0x9c.toByte())) i++
    return i
}

/** Where each section of a pack begins, by its kind. Each starts with a head of 16 bytes. */
private fun sections(pack: ByteArray): Map<Int, Int> {
    val head = bytes(pack)
    return List(head.getShort(0x40).toInt()) { 0x42 + it * 10 }
        .associate { head.getShort(it).toInt() to head.getLong(it + 2).toInt() + 16 }
}

/** A picture with four bytes to each pixel: red, green, blue and alpha. */
private class Image(val width: Int, val height: Int, val pixels: ByteArray)

private fun readPng(data: ByteArray, from: Int, length: Int): Image {
    val buffer = ByteBuffer.wrap(data, from, length)
    buffer.position(from + 8)
    var width = 0
    var height = 0
    val packed = ByteArrayOutputStream()
    while (buffer.remaining() >= 12) {
        val size = buffer.int
        val type = buffer.int
        val next = buffer.position() + size + 4
        if (type == 0x49484452) { // IHDR
            width = buffer.int
            height = buffer.int
            if (buffer.short.toInt() != 0x0806) throw IOException("An icon sheet of an unknown sort")
        } else if (type == 0x49444154) packed.write(data, buffer.position(), size) // IDAT
        buffer.position(next)
    }
    val raw = inflate(packed.toByteArray(), 0)
    val row = width * 4
    if (raw.size < (row + 1) * height) throw IOException("An icon sheet is cut short")
    val out = ByteArray(row * height)
    for (y in 0 until height) {
        val filter = raw[y * (row + 1)].toInt()
        for (x in 0 until row) {
            val at = y * row + x
            val left = if (x >= 4) out[at - 4].toInt() and 255 else 0
            val up = if (y > 0) out[at - row].toInt() and 255 else 0
            val corner = if (x >= 4 && y > 0) out[at - row - 4].toInt() and 255 else 0
            val guess = when (filter) {
                1 -> left
                2 -> up
                3 -> (left + up) / 2
                4 -> {
                    val a = kotlin.math.abs(up - corner)
                    val b = kotlin.math.abs(left - corner)
                    val c = kotlin.math.abs(left + up - 2 * corner)
                    if (a <= b && a <= c) left else if (b <= c) up else corner
                }
                else -> 0
            }
            out[at] = (raw[y * (row + 1) + 1 + x] + guess).toByte()
        }
    }
    return Image(width, height, out)
}

private fun writePng(image: Image): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
    fun chunk(type: String, data: ByteArray) {
        val named = type.toByteArray() + data
        out.write(ByteBuffer.allocate(4).putInt(data.size).array())
        out.write(named)
        out.write(ByteBuffer.allocate(4).putInt(CRC32().apply { update(named) }.value.toInt()).array())
    }
    chunk("IHDR", ByteBuffer.allocate(13).putInt(image.width).putInt(image.height).put(8).put(6).array())
    val rows = ByteArray((image.width * 4 + 1) * image.height)
    for (y in 0 until image.height)
        image.pixels.copyInto(rows, y * (image.width * 4 + 1) + 1, y * image.width * 4, (y + 1) * image.width * 4)
    val deflater = Deflater()
    deflater.setInput(rows)
    deflater.finish()
    val packed = ByteArrayOutputStream()
    val part = ByteArray(4096)
    while (!deflater.finished()) packed.write(part, 0, deflater.deflate(part))
    deflater.end()
    chunk("IDAT", packed.toByteArray())
    chunk("IEND", ByteArray(0))
    return out.toByteArray()
}

/** The sign of one kind of place, and the colour of the disc it stands on. */
private class Icon(val sprite: Int, val red: Int, val green: Int, val blue: Int)

/** Where a sign is on the sheets. */
private class Sprite(val sheet: Int, val x: Int, val y: Int, val width: Int, val height: Int)

/**
 * The three packs: [kinds] names the icon of each kind of place, [looks] says how each icon is drawn,
 * and [signs] holds the sheets that the signs are cut from.
 */
class IconPacks(kinds: ByteArray, looks: ByteArray, private val signs: ByteArray) {
    private val named = HashMap<Int, Int>()
    private val icons = HashMap<Int, Icon>()
    private val sprites = HashMap<Int, Sprite>()
    private val sheets = HashMap<Int, IntRange>()
    private val opened = HashMap<Int, Image>()

    init {
        try {
            val map = bytes(inflate(kinds, sections(kinds).getValue(11)))
            repeat(map.int) {
                val key = map.int
                val kind = map.int
                val icon = map.int
                if (key == KIND) named[kind] = icon
            }
            readLooks(looks)
            readSheets()
        } catch (e: RuntimeException) {
            throw IOException("The icon packs can't be read", e)
        }
    }

    private fun readLooks(pack: ByteArray) {
        val at = sections(pack)
        val index = bytes(inflate(pack, at.getValue(15)))
        var from = -1
        repeat(index.int) {
            val detail = index.get().toInt()
            val palette = index.short.toInt()
            val style = index.short.toInt()
            val offset = index.int
            if (detail == DETAIL && palette == PALETTE && style == STYLE) from = offset
        }
        if (from < 0) throw IOException("The icon pack lacks the icons wanted")
        // The ways of drawing follow the index, as far in as it says.
        val first = pack.indexOfStream(at.getValue(15) + compressed(pack, at.getValue(15)))
        val all = bytes(inflate(pack, first + from))
        repeat(all.int) {
            all.int
            val id = all.int
            all.position(all.position() + 5)
            val length = all.int
            val start = all.position()
            val sprite = all.getShort(start + 3).toInt() and 0xffff
            // The first colour of the first layer is the disc's.
            var colour = -1
            for (i in start until start + length - 9) {
                if (all.get(i).toInt() == 5 && all.get(i + 1).toInt() == 0 && (all.get(i + 2).toInt() == 5 ||
                        all.get(i + 2).toInt() == 6) && all.get(i + 3).toInt() == 0 && all.get(i + 4).toInt() == 5 &&
                    all.get(i + 5).toInt() == 0) {
                    colour = i + 6
                    break
                }
            }
            if (colour >= 0) icons[id] = Icon(sprite, all.get(colour).toInt() and 255,
                all.get(colour + 1).toInt() and 255, all.get(colour + 2).toInt() and 255)
            all.position(start + length)
        }
    }

    private fun readSheets() {
        val at = sections(signs)
        val index = bytes(inflate(signs, signs.indexOfStream(at.getValue(13) - 16)))
        repeat(index.int) {
            val id = index.int
            val sheet = index.short.toInt()
            sprites[id] = Sprite(sheet, index.float.toInt(), index.float.toInt(), index.float.toInt(), index.float.toInt())
        }
        val base = at.getValue(14)
        repeat(index.short.toInt()) {
            val sheet = index.short.toInt()
            val offset = base + index.int
            sheets[sheet] = offset until offset + index.int
        }
    }

    /**
     * The icon of a place that the tiles describe as [attributes], as "6:8,82:1": its sign in white on a disc of
     * its colour, as a PNG of [ICON_SIZE] pixels. Null if the packs have nothing for it.
     */
    @Synchronized
    fun draw(attributes: String): ByteArray? = try {
        val kind = attributes.split(',').firstOrNull { it.startsWith("$KIND:") }?.substringAfter(':')?.toIntOrNull()
        val icon = icons[named[kind]] ?: icons[named[0]]
        val sprite = icon?.let { sprites[it.sprite] }
        if (icon == null || sprite == null) null else writePng(paint(icon, sprite))
    } catch (e: RuntimeException) {
        throw IOException("The icon packs can't be read", e)
    }

    private fun paint(icon: Icon, sprite: Sprite): Image {
        val sheet = opened.getOrPut(sprite.sheet) {
            val at = sheets.getValue(sprite.sheet)
            readPng(signs, at.first, at.last - at.first + 1)
        }
        /** How white the sign is at a point of its own square. */
        fun sign(x: Float, y: Float): Float {
            val px = x.toInt()
            val py = y.toInt()
            if (x < 0 || y < 0 || px >= sprite.width || py >= sprite.height) return 0f
            val at = ((sprite.y + py) * sheet.width + sprite.x + px) * 4
            return (sheet.pixels[at].toInt() and 255) * (sheet.pixels[at + 3].toInt() and 255) / 65025f
        }
        val out = ByteArray(ICON_SIZE * ICON_SIZE * 4)
        val middle = ICON_SIZE / 2f
        val radius = middle - 1
        for (y in 0 until ICON_SIZE) for (x in 0 until ICON_SIZE) {
            var white = 0f
            for (i in 0 until 4) white += sign((x + .25f + i % 2 * .5f) * sprite.width / ICON_SIZE,
                (y + .25f + i / 2 * .5f) * sprite.height / ICON_SIZE) / 4
            val away = hypot(x + .5f - middle, y + .5f - middle)
            val cover = (radius - away + .5f).coerceIn(0f, 1f)
            // A pale ring sets the disc apart from the ground.
            val ring = (away - radius + 2.5f).coerceIn(0f, 1f) * .55f
            val pale = maxOf(white, ring)
            val at = (y * ICON_SIZE + x) * 4
            out[at] = (icon.red + (255 - icon.red) * pale).toInt().toByte()
            out[at + 1] = (icon.green + (255 - icon.green) * pale).toInt().toByte()
            out[at + 2] = (icon.blue + (255 - icon.blue) * pale).toInt().toByte()
            out[at + 3] = (255 * cover).toInt().toByte()
        }
        return Image(ICON_SIZE, ICON_SIZE, out)
    }
}
