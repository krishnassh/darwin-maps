package com.darwinmaps.app.lookaround

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecList
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * A HEIC file of a single picture, taken apart into what a video decoder takes: an HEVC frame
 * and its parameter sets, both as byte streams with start codes.
 */
class Heic(val width: Int, val height: Int, val config: ByteArray, val frame: ByteArray) {
    companion object {
        private val START = byteArrayOf(0, 0, 0, 1)

        fun parse(file: ByteArray): Heic {
            val data = ByteBuffer.wrap(file)

            /** Where the contents of a box are, among those that lie from [from] to [to]. */
            fun box(name: String, from: Int, to: Int): IntRange {
                var at = from
                while (at + 8 <= to) {
                    val size = data.getInt(at)
                    if (size < 8 || size > to - at) break
                    if (String(file, at + 4, 4, Charsets.US_ASCII) == name) return at + 8 until at + size
                    at += size
                }
                throw IOException("Not a HEIC picture: no $name")
            }

            try {
                val meta = box("meta", 0, file.size)
                // A full box: its version comes first.
                val properties = box("iprp", meta.first + 4, meta.last + 1)
                val all = box("ipco", properties.first, properties.last + 1)
                val extent = box("ispe", all.first, all.last + 1)
                val hevc = box("hvcC", all.first, all.last + 1)
                val content = box("mdat", 0, file.size)

                val config = ByteArrayOutputStream()
                val lengthSize = (file[hevc.first + 21].toInt() and 3) + 1
                var at = hevc.first + 23
                repeat(file[hevc.first + 22].toInt() and 0xFF) {
                    val count = data.getShort(at + 1).toInt() and 0xFFFF
                    at += 3
                    repeat(count) {
                        val length = data.getShort(at).toInt() and 0xFFFF
                        config.write(START)
                        config.write(file, at + 2, length)
                        at += 2 + length
                    }
                }

                val frame = ByteArrayOutputStream()
                at = content.first
                while (at + lengthSize <= content.last + 1) {
                    var length = 0
                    repeat(lengthSize) { length = length shl 8 or (file[at++].toInt() and 0xFF) }
                    frame.write(START)
                    frame.write(file, at, length)
                    at += length
                }
                return Heic(
                    data.getInt(extent.first + 4), data.getInt(extent.first + 8), config.toByteArray(), frame.toByteArray())
            } catch (e: IndexOutOfBoundsException) {
                throw IOException("Not a whole HEIC picture")
            }
        }
    }
}

/**
 * Turns a HEIC file into a bitmap. Where the phone can't read such files itself, as before
 * Android 9, its video decoder, which every phone since Android 5 has, is given the frame.
 */
internal fun decodeHeic(file: ByteArray): Bitmap =
    BitmapFactory.decodeByteArray(file, 0, file.size) ?: decodeAsVideo(Heic.parse(file))

private fun decodeAsVideo(picture: Heic): Bitmap {
    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, picture.width, picture.height)
    val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format)
        ?: throw IOException("This phone can't show pictures of this size")
    format.setByteBuffer("csd-0", ByteBuffer.wrap(picture.config))
    format.setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatYUV420Flexible)
    format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, picture.frame.size)
    val codec = MediaCodec.createByCodecName(name)
    try {
        codec.configure(format, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var sent = false
        val end = System.nanoTime() + 5_000_000_000
        while (System.nanoTime() < end) {
            if (!sent) {
                val input = codec.dequeueInputBuffer(10_000)
                if (input >= 0) {
                    codec.getInputBuffer(input)!!.put(picture.frame)
                    codec.queueInputBuffer(input, 0, picture.frame.size, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    sent = true
                }
            }
            val output = codec.dequeueOutputBuffer(info, 10_000)
            if (output >= 0) {
                codec.getOutputImage(output)?.use { return bitmap(it) }
                codec.releaseOutputBuffer(output, false)
            }
        }
        throw IOException("The picture can't be decoded")
    } catch (e: IllegalStateException) {
        throw IOException("The picture can't be decoded")
    } finally {
        codec.release()
    }
}

/** Full-range YUV, as in JPEG, to RGB. */
private fun bitmap(image: Image): Bitmap {
    if (image.format != ImageFormat.YUV_420_888) throw IOException("The picture can't be decoded")
    val crop = image.cropRect
    val (luma, blue, red) = image.planes
    val y = luma.buffer
    val u = blue.buffer
    val v = red.buffer
    val result = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
    val row = IntArray(crop.width())
    for (line in 0 until crop.height()) {
        val top = crop.top + line
        for (column in 0 until crop.width()) {
            val left = crop.left + column
            val bright = y.get(top * luma.rowStride + left * luma.pixelStride).toInt() and 0xFF
            val cb = (u.get(top / 2 * blue.rowStride + left / 2 * blue.pixelStride).toInt() and 0xFF) - 128
            val cr = (v.get(top / 2 * red.rowStride + left / 2 * red.pixelStride).toInt() and 0xFF) - 128
            row[column] = rgb(bright, cb, cr)
        }
        result.setPixels(row, 0, row.size, 0, line, row.size, 1)
    }
    return result
}

internal fun rgb(y: Int, cb: Int, cr: Int): Int {
    val red = (y + (91881 * cr shr 16)).coerceIn(0, 255)
    val green = (y - (22554 * cb + 46802 * cr shr 16)).coerceIn(0, 255)
    val blue = (y + (116130 * cb shr 16)).coerceIn(0, 255)
    return 0xFF shl 24 or (red shl 16) or (green shl 8) or blue
}
