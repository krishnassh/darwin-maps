package com.darwinmaps.app.apple

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** Writes a protocol buffers message. */
class Pb {
    private val out = ByteArrayOutputStream()

    private fun varint(value: Long) {
        var left = value
        while (left and 0x7f.inv().toLong() != 0L) {
            out.write(left.toInt() and 0x7f or 0x80)
            left = left ushr 7
        }
        out.write(left.toInt())
    }

    private fun tag(field: Int, wire: Int) = varint((field shl 3 or wire).toLong())

    fun int(field: Int, value: Long) {
        tag(field, 0)
        varint(value)
    }

    fun int(field: Int, value: Int) = int(field, value.toLong())

    fun double(field: Int, value: Double) {
        tag(field, 1)
        val bits = value.toRawBits()
        for (i in 0 until 8) out.write((bits ushr 8 * i).toInt())
    }

    fun bytes(field: Int, value: ByteArray) {
        tag(field, 2)
        varint(value.size.toLong())
        out.write(value)
    }

    fun string(field: Int, value: String) = bytes(field, value.toByteArray())

    fun message(field: Int, fill: Pb.() -> Unit = {}) = bytes(field, Pb().apply(fill).done())

    fun done(): ByteArray = out.toByteArray()
}

/** One field of a message as it was read: a number, or the bytes of a longer one. */
class PbField(val number: Int, val wire: Int, val value: Long, val data: ByteArray, val from: Int, val to: Int) {
    val double get() = Double.fromBits(value)
    val string get() = String(data, from, to - from)
    fun fields() = readProto(data, from, to)
}

/** The fields of a message, in the order they were written. */
fun readProto(data: ByteArray, from: Int = 0, to: Int = data.size): List<PbField> {
    val fields = ArrayList<PbField>()
    var at = from
    fun varint(): Long {
        var value = 0L
        var shift = 0
        while (true) {
            if (at >= to || shift > 63) throw IOException("Broken message")
            val byte = data[at++].toInt()
            value = value or ((byte and 0x7f).toLong() shl shift)
            if (byte >= 0) return value
            shift += 7
        }
    }
    fun fixed(bytes: Int): Long {
        if (to - at < bytes) throw IOException("Broken message")
        var value = 0L
        for (i in 0 until bytes) value = value or ((data[at++].toLong() and 0xff) shl 8 * i)
        return value
    }
    while (at < to) {
        val tag = varint()
        val number = (tag ushr 3).toInt()
        val wire = (tag and 7).toInt()
        var value = 0L
        var start = at
        var end = at
        when (wire) {
            0 -> value = varint()
            1 -> value = fixed(8)
            5 -> value = fixed(4)
            2 -> {
                val length = varint()
                if (length < 0 || length > to - at) throw IOException("Broken message")
                start = at
                at += length.toInt()
                end = at
            }
            else -> throw IOException("Broken message")
        }
        fields += PbField(number, wire, value, data, start, end)
    }
    return fields
}

/**
 * The names and types of the fields that are read, one message to a line: "Name 1=muid:u 4=component*:Component".
 * A type is u (an ID, which JSON keeps as text), i (a number), t (true or false), d, s, or the name of a
 * message. A star marks a list. Fields not named are skipped.
 */
class ProtoSchema(text: String) {
    private class Kind(val name: String, val type: String, val many: Boolean)

    private val messages = text.trimIndent().lines().associate { line ->
        val parts = line.split(' ')
        parts[0] to parts.drop(1).associate { part ->
            val name = part.substringAfter('=').substringBefore(':')
            part.substringBefore('=').toInt() to
                Kind(name.removeSuffix("*"), part.substringAfter(':'), name.endsWith('*'))
        }
    }

    fun read(type: String, fields: List<PbField>): JSONObject {
        val known = messages.getValue(type)
        val out = JSONObject()
        for (field in fields) {
            val kind = known[field.number] ?: continue
            fun put(value: Any) {
                if (!kind.many) out.put(kind.name, value)
                else (out.optJSONArray(kind.name) ?: JSONArray().also { out.put(kind.name, it) }).put(value)
            }
            fun number(value: Long): Any = when (kind.type) {
                "u" -> java.lang.Long.toUnsignedString(value)
                "t" -> value != 0L
                else -> value
            }
            when (kind.type) {
                "s" -> if (field.wire == 2) put(field.string)
                "d" -> if (field.wire == 1 && field.double.isFinite()) put(field.double)
                "u", "i", "t" -> if (field.wire == 0) put(number(field.value))
                else if (field.wire == 2) {
                    // A packed list of numbers.
                    var value = 0L
                    var shift = 0
                    for (i in field.from until field.to) {
                        val byte = field.data[i].toInt()
                        value = value or ((byte and 0x7f).toLong() shl shift)
                        shift += 7
                        if (byte >= 0) {
                            put(number(value))
                            value = 0
                            shift = 0
                        }
                    }
                }
                else -> if (field.wire == 2) put(read(kind.type, field.fields()))
            }
        }
        return out
    }
}
