package com.darwinmaps.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.IOException

/**
 * Pictures of one's own for saved places. A place that has one says so in place of the name of its
 * icon, so that lists, cards and pins show it as they would any icon.
 */
object Photos {
    private const val PREFIX = "photo:"
    private const val SIDE = 256

    fun isPhoto(icon: String) = icon.startsWith(PREFIX)

    private fun folder(context: Context) = File(context.filesDir, "photos")
    private fun file(context: Context, icon: String) = File(folder(context), icon.removePrefix(PREFIX))

    fun load(context: Context, icon: String): Bitmap? = BitmapFactory.decodeFile(file(context, icon).path)

    /** Keeps a small square cut out of a picture, and returns its icon name, or null if it can't be read. */
    fun keep(context: Context, uri: Uri): String? = try {
        val whole = read(context, uri)
        whole?.let {
            val side = minOf(it.width, it.height)
            val square = Bitmap.createBitmap(it, (it.width - side) / 2, (it.height - side) / 2, side, side)
            val small = Bitmap.createScaledBitmap(square, SIDE, SIDE, true)
            val name = "${System.currentTimeMillis()}.jpg"
            folder(context).mkdirs()
            File(folder(context), name).outputStream().use { out -> small.compress(Bitmap.CompressFormat.JPEG, 90, out) }
            PREFIX + name
        }
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    private fun read(context: Context, uri: Uri): Bitmap? {
        // This one turns a photo the way it was taken.
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(sample(info.size.width, info.size.height))
            }
        }
        fun open(options: BitmapFactory.Options) =
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(bounds)
        return open(BitmapFactory.Options().apply { inSampleSize = sample(bounds.outWidth, bounds.outHeight) })
    }

    /** How much smaller a large picture can be read and still fill the square. */
    private fun sample(width: Int, height: Int) = (minOf(width, height) / SIDE).coerceAtLeast(1)

    /** Deletes the pictures that no place uses any more. */
    fun sweep(context: Context, used: Collection<String>) {
        val names = used.filter(::isPhoto).map { it.removePrefix(PREFIX) }.toSet()
        folder(context).listFiles()?.filter { it.name !in names }?.forEach { it.delete() }
    }
}
