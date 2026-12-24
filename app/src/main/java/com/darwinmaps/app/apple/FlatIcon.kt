package com.darwinmaps.app.apple

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** The shade halfway up each kind of icon that Apple sends by day, and the flat colours of its app, by day and night. */
private val FLAT = listOf(
    intArrayOf(0xfc7c21, 0xff9b3b, 0xf6883d), intArrayOf(0xf2a409, 0xffba00, 0xefa116), intArrayOf(0x9456d7, 0xb889ff, 0xa992fe),
    intArrayOf(0x29b24b, 0x47bf38, 0x3bb183), intArrayOf(0x2974ea, 0x3b92f0, 0x65a1fd), intArrayOf(0x11afcb, 0x00c8f6, 0x35abe0),
    intArrayOf(0x6279d1, 0x7b87fe, 0x8b9bf2), intArrayOf(0xe22951, 0xff6a6c, 0xf3757b), intArrayOf(0xd44aa0, 0xff7fb9, 0xe180c5),
    intArrayOf(0x825c44, 0xb57040, 0xba8b72), intArrayOf(0x2fac79, 0x2ac59c, 0x3bb1a0), intArrayOf(0x7f8390, 0xa6a5a3, 0x9ba7b5),
)

/** The sign on a flat disc: white by day, nearly black by night. */
fun signColor(dark: Boolean) = if (dark) 0xff0d0d16.toInt() else -1

/**
 * Makes one of Apple's shaded day icons flat, as in its app: the sign it has, on one colour that
 * fills a square of [size] pixels. Null for pictures of landmarks, which are not a sign on a disc.
 */
fun flatIcon(pixels: IntArray, width: Int, size: Int, dark: Boolean): IntArray? {
    if (width >= 100 || pixels.size < width * width) return null
    val (left, top, disc) = discIn(pixels, width)
    val radius = disc / 2f
    val cx = left + radius
    val cy = top + radius
    fun part(c: Int, shift: Int) = c shr shift and 255
    fun apart(a: Int, b: Int): Float {
        val r = part(a, 16) - part(b, 16)
        val g = part(a, 8) - part(b, 8)
        val u = part(a, 0) - part(b, 0)
        return sqrt((r * r + g * g + u * u).toFloat())
    }
    fun pixel(x: Float, y: Int) = pixels[y * width + x.toInt().coerceIn(0, width - 1)]
    val shade = pixel(cx - radius * 0.9f, cy.toInt())
    val flat = FLAT.minBy { apart(it[0], shade) }[if (dark) 2 else 1]
    // How far each pixel is from the shade that the disc has at its height.
    val sign = FloatArray(width * width)
    for (y in 0 until width) {
        val dy = y + 0.5f - cy
        if (abs(dy) > radius * 0.8f) continue
        val here = pixel(cx - sqrt(radius * radius - dy * dy) * 0.9f, y)
        for (x in 0 until width) if (hypot(x + 0.5f - cx, dy) < radius * 0.82f) sign[y * width + x] = apart(pixels[y * width + x], here)
    }
    val most = sign.max().takeIf { it > 40 } ?: return null
    val ink = signColor(dark)
    // Larger than it came, its edge is drawn anew so that it stays sharp.
    val crisp = (size / disc.toFloat()).coerceIn(1f, 3f)
    return IntArray(size * size) {
        val x = (left + (it % size + 0.5f) * disc / size - 0.5f).coerceIn(0f, width - 1.001f)
        val y = (top + (it / size + 0.5f) * disc / size - 0.5f).coerceIn(0f, width - 1.001f)
        val at = y.toInt() * width + x.toInt()
        val u = x - x.toInt()
        val v = y - y.toInt()
        val cover = ((sign[at] * (1 - u) + sign[at + 1] * u) * (1 - v) +
            (sign[at + width] * (1 - u) + sign[at + width + 1] * u) * v) / most
        val much = ((cover - 0.5f) * crisp + 0.5f).coerceIn(0f, 1f)
        fun mixed(shift: Int) = (part(flat, shift) + (part(ink, shift) - part(flat, shift)) * much).toInt() shl shift
        0xff shl 24 or mixed(16) or mixed(8) or mixed(0)
    }
}
