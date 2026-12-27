package com.darwinmaps.app.map

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Many small things in one file, each under a number. It only ever grows at its end, so that
 * whatever was written before the phone went off is still there.
 */
class Pack(private val file: File) {
    private var open: RandomAccessFile? = null
    // Numbers, and where in the file each one's bytes are: the start, and in the low 24 bits how many.
    private var keys = LongArray(1024)
    private var spots = LongArray(1024)
    private var count = 0
    @Volatile var bytes = file.length()
        private set
    /** Going through a large file takes a moment, so it waits until something is looked for. */
    private var known = false

    private fun know() {
        if (known) return
        known = true
        if (bytes > 0) try {
            scan(reach())
        } catch (e: IOException) {
            // As good as empty.
        }
    }

    private fun reach(): RandomAccessFile = open ?: RandomAccessFile(file.also { it.parentFile?.mkdirs() }, "rw").also { open = it }

    /** Finds everything again. What was only half written is cut off. */
    private fun scan(from: RandomAccessFile) {
        val size = from.length()
        val head = ByteBuffer.allocate(HEAD)
        var at = 0L
        while (at + HEAD <= size) {
            head.clear()
            if (from.channel.read(head, at) < HEAD) break
            head.flip()
            val key = head.getLong()
            val length = head.getInt()
            if (length !in 0..MOST || at + HEAD + length > size) break
            note(key, at + HEAD, length)
            at += HEAD + length
        }
        if (at < size) from.setLength(at)
        bytes = at
    }

    private fun slot(key: Long): Int {
        // Numbers of neighbouring tiles are alike, and must not end up side by side.
        var i = ((key * -0x61c8864680b583ebL) ushr 20).toInt() and keys.size - 1
        while (spots[i] != 0L && keys[i] != key) i = i + 1 and keys.size - 1
        return i
    }

    private fun note(key: Long, at: Long, length: Int) {
        if (count * 2 > keys.size) {
            val old = keys
            val were = spots
            keys = LongArray(old.size * 2)
            spots = LongArray(old.size * 2)
            for (i in old.indices) if (were[i] != 0L) slot(old[i]).let { keys[it] = old[i]; spots[it] = were[i] }
        }
        val i = slot(key)
        if (spots[i] == 0L) count++
        keys[i] = key
        spots[i] = at shl 24 or length.toLong()
    }

    @Synchronized operator fun contains(key: Long): Boolean {
        know()
        return spots[slot(key)] != 0L
    }

    @Synchronized operator fun get(key: Long): ByteArray? {
        know()
        val spot = spots[slot(key)]
        if (spot == 0L) return null
        val out = ByteBuffer.allocate((spot and 0xffffff).toInt())
        return try {
            val channel = reach().channel
            while (out.hasRemaining()) if (channel.read(out, (spot ushr 24) + out.position()) < 0) return null
            out.array()
        } catch (e: IOException) {
            null
        }
    }

    @Synchronized fun put(key: Long, data: ByteArray) {
        if (data.size > MOST) throw IOException("Too large to keep")
        know()
        val record = ByteBuffer.allocate(HEAD + data.size).putLong(key).putInt(data.size).put(data)
        record.flip()
        val channel = reach().channel
        var at = bytes
        while (record.hasRemaining()) at += channel.write(record, at)
        note(key, bytes + HEAD, data.size)
        bytes = at
    }

    @Synchronized fun close() {
        open?.close()
        open = null
    }

    fun delete() {
        close()
        synchronized(this) {
            known = true
            spots.fill(0)
            count = 0
            bytes = 0
            file.delete()
        }
    }

    private companion object {
        const val HEAD = 12
        const val MOST = 0xffffff
    }
}

fun squeeze(data: ByteArray): ByteArray {
    if (data.isEmpty()) return data
    val deflater = Deflater(6)
    try {
        deflater.setInput(data)
        deflater.finish()
        val out = ByteArrayOutputStream(data.size / 4)
        val part = ByteArray(16_384)
        while (!deflater.finished()) out.write(part, 0, deflater.deflate(part))
        return out.toByteArray()
    } finally {
        deflater.end()
    }
}

/** Null if it was not made by [squeeze]. */
fun unsqueeze(data: ByteArray): ByteArray? {
    if (data.isEmpty()) return data
    val inflater = Inflater()
    try {
        inflater.setInput(data)
        val out = ByteArrayOutputStream(data.size * 4)
        val part = ByteArray(16_384)
        while (!inflater.finished()) {
            val n = inflater.inflate(part)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
            out.write(part, 0, n)
        }
        return out.toByteArray()
    } catch (e: DataFormatException) {
        return null
    } finally {
        inflater.end()
    }
}

/**
 * What must be known to make one tile out of another that is nearly the same, as the night's
 * is to the day's: pieces to copy, each after some bytes of its own.
 */
object Difference {
    private const val BLOCK = 16

    private fun hash(data: ByteArray, at: Int): Int {
        var h = 0
        for (i in at until at + BLOCK) h = h * 31 + data[i]
        return h * -0x61c88647
    }

    private fun ByteArrayOutputStream.number(value: Int) {
        var left = value
        while (left > 127) {
            write(left and 127 or 128)
            left = left ushr 7
        }
        write(left)
    }

    fun make(from: ByteArray, to: ByteArray): ByteArray {
        val bits = 32 - Integer.numberOfLeadingZeros((from.size / 4).coerceIn(255, 0xfffff))
        val table = IntArray(1 shl bits) { -1 }
        // Everything in a tile starts at every fourth byte.
        for (at in from.size / 4 * 4 - BLOCK downTo 0 step 4) table[hash(from, at) ushr 32 - bits] = at
        val out = ByteArrayOutputStream()
        out.number(to.size)
        var own = 0
        var at = 0
        // Where the last copied piece would go on, which is the likeliest place for the next.
        var next = 0
        fun copy(start: Int, length: Int) {
            out.number(at - own)
            out.write(to, own, at - own)
            out.number(start)
            out.number(length)
            at += length
            own = at
            next = start + length
        }
        fun same(start: Int): Int {
            var n = 0
            while (start + n < from.size && at + n < to.size && from[start + n] == to[at + n]) n++
            return n
        }
        while (at + BLOCK <= to.size) {
            val ahead = next + at - own
            val straight = if (ahead <= from.size - BLOCK) same(ahead) else 0
            if (straight >= BLOCK) { copy(ahead, straight); continue }
            val found = table[hash(to, at) ushr 32 - bits]
            val length = if (found >= 0) same(found) else 0
            if (length >= BLOCK) copy(found, length) else at++
        }
        at = to.size
        out.number(at - own)
        out.write(to, own, at - own)
        return out.toByteArray()
    }

    /** Null if [how] can't be right. */
    fun apply(from: ByteArray, how: ByteArray): ByteArray? {
        var at = 0
        fun number(): Int {
            var value = 0
            var shift = 0
            while (true) {
                val b = how[at++].toInt()
                value = value or (b and 127 shl shift)
                if (b >= 0) return value
                shift += 7
            }
        }
        return try {
            val size = number()
            if (size !in 0..0x4000000) return null
            val out = ByteArray(size)
            var done = 0
            while (true) {
                val own = number()
                how.copyInto(out, done, at, at + own)
                at += own
                done += own
                if (done == size && at == how.size) return out
                val start = number()
                val length = number()
                from.copyInto(out, done, start, start + length)
                done += length
            }
            @Suppress("UNREACHABLE_CODE") null
        } catch (e: IndexOutOfBoundsException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
