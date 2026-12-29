package com.darwinmaps.app.map

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.text.TextPaint
import android.view.Choreographer
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.VelocityTracker
import android.view.ViewConfiguration
import com.darwinmaps.app.apple.AppleTiles
import com.darwinmaps.app.apple.StatusException
import com.darwinmaps.app.apple.discIn
import com.darwinmaps.app.apple.flatIcon
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun Bitmap.toPicture(): Picture {
    val pixels = ByteBuffer.allocateDirect(width * height * 4)
    copyPixelsToBuffer(pixels)
    return Picture(width, height, pixels)
}

fun decode(data: ByteArray): Picture? {
    val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
    val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: return null
    return bitmap.toPicture().also { bitmap.recycle() }
}

/** Writing by Android. Used by the thread that places names alone. */
private class CanvasPainter(inter: Typeface) : Painter {
    // By how the face is made up. What Inter lacks, the phone's own type has.
    private val pens = Array(8) { face ->
        TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = inter
            fontVariationSettings = "'wght' ${if (face and Painter.BOLD != 0) 640 else 500}"
            textSkewX = if (face and Painter.ITALIC != 0) -0.2f else 0f
            textScaleX = if (face and Painter.NARROW != 0) 0.84f else 1f
            strokeJoin = Paint.Join.ROUND
        }
    }

    private fun pen(size: Float, spacing: Float, face: Int) = pens[face and 7].apply {
        textSize = size
        // Inter is a little wider than Apple's type.
        letterSpacing = spacing - 0.012f
    }

    override fun measure(text: String, size: Float, spacing: Float, face: Int) = pen(size, spacing, face).measureText(text)

    override fun paint(
        text: String, size: Float, spacing: Float, halo: Float, face: Int, color: Int, haloColor: Int, align: Int,
    ): Picture {
        val lines = text.split('\n')
        val pen = pen(size, spacing, face)
        val pad = ceil(halo) + 1
        val step = size * Painter.LINE
        val width = ceil(lines.maxOf { pen.measureText(it) } + 2 * pad).toInt().coerceAtMost(2000)
        val bitmap = Bitmap.createBitmap(width, ceil(lines.size * step + 2 * pad).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        pen.strokeWidth = 2 * halo
        for (edge in listOf(true, false)) {
            val c = if (edge) haloColor else color
            if (c ushr 24 == 0) continue
            // Android has red highest.
            pen.color = (c and 0xff00ff00.toInt()) or (c and 0xff shl 16) or (c shr 16 and 0xff)
            pen.style = if (edge) Paint.Style.STROKE else Paint.Style.FILL
            lines.forEachIndexed { i, line ->
                val room = width - 2 * pad - pen.measureText(line)
                canvas.drawText(line, pad + room * (align + 1) / 2, pad + i * step + size * 0.92f, pen)
            }
        }
        return bitmap.toPicture().also { bitmap.recycle() }
    }
}

/** The map on the screen. Everything public is for the main thread. */
@SuppressLint("ViewConstructor")
class MapSurface(
    context: Context,
    private val apple: AppleTiles,
    private val scope: CoroutineScope,
    language: String,
    image: (String) -> Picture,
    private val offline: Offline,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private val density = resources.displayMetrics.density

    var onCamera: (Camera) -> Unit = {}
    /** The fingers took hold of the map. */
    var onGesture: () -> Unit = {}
    var onTap: (Float, Float) -> Unit = { _, _ -> }
    var onHold: (Float, Float) -> Unit = { _, _ -> }
    var onZoomIn: (Float, Float) -> Unit = { _, _ -> }
    var onZoomOut: (Float, Float) -> Unit = { _, _ -> }
    /** The size is known, for the first time or anew. */
    var onSized: () -> Unit = {}
    var onArrived: () -> Unit = {}
    var onFailed: () -> Unit = {}
    /** The fingers let go of the map, and it has come to rest. */
    var onStill: () -> Unit = {}
    /** The picture on the screen has changed. */
    var onFrame: () -> Unit = {}

    private var view = Camera(0.5, 0.42, 2.0, density = density)

    /** Setting it ends whatever motion the fingers left behind. */
    var camera: Camera
        get() = view
        set(value) {
            glide.stop()
            move(value)
        }

    private fun move(to: Camera) {
        view = to.copy(width = maxOf(1, width), height = maxOf(1, height), density = density).valid()
        map?.look(view)
        onCamera(view)
    }

    /** Reading tiles gives way to moving the map, or it stutters whenever new ones come. */
    private val readers = ThreadPoolExecutor(3, 3, 5, TimeUnit.SECONDS, LinkedBlockingQueue()) { work ->
        Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND / 2)
            work.run()
        }
    }.apply { allowCoreThreadTimeOut(true) }

    private val tiles: TileStore = TileStore(
        scope, DiskCache(context.cacheDir.resolve("vmp4"), 250L shl 20),
        { key ->
            if (key.kind == Kind.Satellite) apple.satellite(key.z, key.x, key.y)
            else apple.vector(key.kind.path, key.z, key.x, key.y)
        },
        ::deliver,
        { post { onArrived() } },
        { post { onFailed() } },
        readers.asCoroutineDispatcher(),
        offline,
        apple::ready,
    )
    private val pictureFiles = DiskCache(context.cacheDir.resolve("pictures-$language"), 20L shl 20)
    private val pictures = ConcurrentHashMap<String, Picture>()
    private val asked = ConcurrentHashMap.newKeySet<String>()

    /** Null on a phone without Vulkan. */
    // Last of these, as its threads begin at once and ask for what is above.
    private val map: NativeMap? = try {
        NativeMap(CanvasPainter(context.resources.getFont(com.darwinmaps.app.R.font.inter)), ::picture, image, ::want)
    } catch (e: IllegalStateException) {
        null
    }
    /** Whether this phone can draw the map at all. */
    val works get() = map != null

    private fun deliver(key: TileKey, data: ByteArray): Boolean {
        val map = map ?: return true
        if (key.kind != Kind.Satellite) return map.tile(key, data)
        // There is no picture of some ground, and that is no failure.
        map.ground(key, if (data.isEmpty()) Picture.NONE else decode(data) ?: return false)
        return true
    }

    private fun want(keys: LongArray) = tiles.want(keys)

    fun style(dark: Boolean, satellite: Boolean, labels: Boolean, driving: Boolean) {
        map?.style(dark, satellite, labels, driving)
    }
    fun markers(list: List<Marker>) { map?.markers(list) }
    fun trails(list: List<Trail>) { map?.trails(list) }

    private var surface: Surface? = null

    init {
        surfaceTextureListener = this
        // Or phones fall back to 60 frames a second once the finger is off the glass.
        if (Build.VERSION.SDK_INT >= 35) requestedFrameRate = REQUESTED_FRAME_RATE_CATEGORY_HIGH
        map?.look(view)
        scope.launch {
            try {
                apple.ready()
            } catch (e: IOException) {
                // The first tile will try again, and say if it fails.
            }
        }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        shrink(texture, width, height)
        val fresh = Surface(texture)
        surface = fresh
        // The first picture of the buttons and sheets is the hardest for the graphics chip. The map
        // starts once it is there, as the two would only hold each other up.
        var frames = 0
        Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
            override fun doFrame(now: Long) {
                if (surface !== fresh) return
                if (++frames < 3) Choreographer.getInstance().postFrameCallback(this) else map?.drawOn(fresh)
            }
        })
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        shrink(texture, width, height)
        map?.resize()
    }

    /** The sharpest screens have more pixels than can be told apart, and drawing them all costs frames. */
    private fun shrink(texture: SurfaceTexture, width: Int, height: Int) {
        val part = MOST_PIXELS.toFloat() / minOf(width, height)
        if (part < 1) texture.setDefaultBufferSize((width * part).roundToInt(), (height * part).roundToInt())
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        map?.drawOn(null)
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = onFrame()

    fun close() {
        glide.stop()
        // This waits for the map's threads, which may be waiting for this one to show a frame.
        map?.let { thread { it.close() } }
        readers.shutdown()
    }

    /** One of Apple's pictures, or null while it is on its way. Called by the thread that places names. */
    private fun picture(name: String, dark: Boolean): Picture? {
        val key = "$dark/$name"
        pictures.remove(key)?.let {
            // The map keeps it from here on.
            asked.remove(key)
            return it
        }
        if (!asked.add(key)) return null
        scope.launch(Dispatchers.IO) {
            try {
                val data = pictureFiles.read(key) ?: offline.picture(name, dark) ?: apple.picture(name, dark).also { pictureFiles.write(key, it) }
                pictures[key] = decode(data) ?: Picture.NONE
            } catch (e: IOException) {
                if (e is StatusException && (e.status == 400 || e.status == 404)) {
                    pictures[key] = Picture.NONE // Apple has none by that name.
                } else {
                    // Without a connection, asking again on every pass over the names would never stop.
                    delay(PICTURE_PATIENCE)
                    asked.remove(key)
                }
            }
            map?.refresh()
        }
        return null
    }

    /** Apple's icon for a kind of place, large, or null if it has none or can't be reached. */
    suspend fun icon(name: String, dark: Boolean): Bitmap? = withContext(Dispatchers.IO) {
        val picture = "poi/17/$name"
        suspend fun whole(dark: Boolean): Bitmap? {
            val key = "$dark/$picture"
            val data = pictureFiles.read(key) ?: offline.picture(picture, dark) ?: apple.picture(picture, dark).also { pictureFiles.write(key, it) }
            return BitmapFactory.decodeByteArray(data, 0, data.size)
        }
        fun pixels(of: Bitmap) = IntArray(of.width * of.height).also { of.getPixels(it, 0, of.width, 0, 0, of.width, of.height) }
        try {
            // The one for the day has the clearer colours. Both become the same flat icon.
            val day = whole(false) ?: return@withContext null
            flatIcon(pixels(day), day.width, FLAT_ICON, dark)?.let {
                return@withContext Bitmap.createBitmap(it, FLAT_ICON, FLAT_ICON, Bitmap.Config.ARGB_8888)
            }
            val own = if (dark) whole(true) ?: day else day
            val (left, top, size) = discIn(pixels(own), own.width)
            Bitmap.createBitmap(own, left, top, size, size)
        } catch (e: IOException) {
            null
        }
    }

    fun retry() = tiles.retryNow()

    /** Which of Apple's places is at a point of the screen. */
    fun placeAt(x: Float, y: Float): Found? = map?.find(x, y)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        move(view)
        onSized()
    }

    // MARK: Fingers

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var held: Pair<Double, Double>? = null
    private var moved = false
    /** This touch stopped the map while it was still moving, which is all it was for. */
    private var caught = false
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var fingers = 0
    /** Zooming with one finger, after a double tap. */
    private var quick = false
    private var quickY = 0f
    // Of the two fingers, as last seen.
    private var midX = 0f
    private var midY = 0f
    private var span = 0f
    private var angle = 0f
    private var turned = 0f
    private var turning = false
    private var pinching = false
    private var tilting = false
    private var startSpan = 0f
    private var startY = 0f

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (!caught) onTap(e.x, e.y)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            quick = true
            quickY = e.y
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (!moved && fingers == 1 && !quick) onHold(e.x, e.y)
        }
    })

    /**
     * What the map goes on doing once it is let go of. It slows down like a scrolling list on
     * the iPhone, which keeps 998 thousandths of its speed for each millisecond.
     */
    private inner class Glide : Choreographer.FrameCallback {
        private var x = 0f
        private var y = 0f
        // Pixels, zooms and degrees for each second.
        private var across = 0f
        private var down = 0f
        private var zoom = 0f
        private var turn = 0f
        private var last = 0L
        var running = false
            private set

        fun start(x: Float, y: Float, across: Float, down: Float, zoom: Float = 0f, turn: Float = 0f) {
            this.x = x
            // Near the horizon a finger's width is a long way.
            this.y = if (view.tilt > 1) maxOf(y, height * 0.4f) else y
            this.across = across
            this.down = down
            this.zoom = zoom
            this.turn = turn
            last = 0
            Choreographer.getInstance().removeFrameCallback(this)
            if (moving()) {
                running = true
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                running = false
                onStill()
            }
        }

        fun stop() {
            running = false
            Choreographer.getInstance().removeFrameCallback(this)
            across = 0f
            down = 0f
            zoom = 0f
            turn = 0f
        }

        private fun moving() = hypot(across, down) > 12 * density || abs(zoom) > 0.03f || abs(turn) > 2

        override fun doFrame(now: Long) {
            // The first frame moves on as well, or the map would stop for a moment.
            val millis = if (last == 0L) 1000f / (display?.refreshRate ?: 60f) else ((now - last) / 1e6f).coerceIn(0f, 50f)
            last = now
            // The way covered while the speed falls from what it was to what it is now.
            fun part(keep: Float) = (1 - keep) / SLOWING / 1000
            val keep = exp(-SLOWING * millis)
            val brisk = exp(-3 * SLOWING * millis)
            val at = view.unproject(x.toDouble(), y.toDouble())
            move(view.copy(zoom = view.zoom + zoom * part(brisk) / 3, bearing = view.bearing + turn * part(brisk) / 3).valid()
                .holding(at, (x + across * part(keep)).toDouble(), (y + down * part(keep)).toDouble()))
            across *= keep
            down *= keep
            zoom *= brisk
            turn *= brisk
            if (moving()) Choreographer.getInstance().postFrameCallback(this)
            else {
                running = false
                onStill()
            }
        }
    }

    private val glide = Glide()
    private var speed: VelocityTracker? = null
    private val fastest = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
    // How fast two fingers were zooming and turning, and when they last did.
    private var zooming = 0f
    private var spinning = 0f
    private var pinchedAt = 0L

    private fun letGo(x: Float, y: Float) {
        val tracker = speed ?: return
        tracker.computeCurrentVelocity(1000, fastest)
        if (quick) return glide.start(downX, downY, 0f, 0f, (tracker.yVelocity / (QUICK * density)).coerceIn(-9f, 9f))
        // After a pinch the last finger leaves the screen in any direction.
        if (SystemClock.uptimeMillis() - pinchedAt < 120) glide.start(midX, midY, 0f, 0f, zooming.coerceIn(-9f, 9f), spinning.coerceIn(-500f, 500f))
        else if (hypot(tracker.xVelocity, tracker.yVelocity) > 60 * density) glide.start(x, y, tracker.xVelocity, tracker.yVelocity)
        else onStill()
    }

    private fun took() {
        if (!moved) onGesture()
        moved = true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        taps.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            speed?.recycle()
            speed = VelocityTracker.obtain()
        }
        speed?.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                caught = glide.running
                glide.stop()
                tilting = false
                pinchedAt = 0
                zooming = 0f
                spinning = 0f
                moved = false
                fingers = 1
                downX = event.x
                downY = event.y
                downAt = SystemClock.uptimeMillis()
                held = null
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                fingers = maxOf(fingers, event.pointerCount)
                quick = false
                if (event.pointerCount == 2) twoFingers(event)
            }
            MotionEvent.ACTION_MOVE ->
                if (event.pointerCount >= 2) pinch(event) else if (quick) quickZoom(event) else drag(event)
            MotionEvent.ACTION_POINTER_UP -> {
                held = null
                // What is left of the fingers starts anew.
                speed?.clear()
            }
            MotionEvent.ACTION_UP -> {
                val brief = SystemClock.uptimeMillis() - downAt < 300
                if (quick && !moved) onZoomIn(event.x, event.y)
                else if (fingers == 2 && !moved && brief) onZoomOut(midX, midY)
                else if (moved && !tilting) letGo(event.x, event.y)
                quick = false
            }
            MotionEvent.ACTION_CANCEL -> quick = false
        }
        return true
    }

    /** The wheel of a mouse. */
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(event)
        glide.stop()
        onGesture()
        val at = camera.unproject(event.x.toDouble(), event.y.toDouble())
        move(camera.copy(zoom = camera.zoom + event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 0.4f).valid()
            .holding(at, event.x.toDouble(), event.y.toDouble()))
        return true
    }

    private fun drag(event: MotionEvent) {
        val far = hypot(event.x - downX, event.y - downY)
        if (!moved && far < slop) return
        // Holding on from where the finger began to count as moving. That is a little way back,
        // or a long way when the phone was busy, and none of it may be lost.
        if (!moved && far > 0) held = (slop / far).let {
            camera.unproject((downX + (event.x - downX) * it).toDouble(), (downY + (event.y - downY) * it).toDouble())
        }
        took()
        val at = held ?: camera.unproject(event.x.toDouble(), event.y.toDouble()).also { held = it }
        move(camera.holding(at, event.x.toDouble(), event.y.toDouble()))
    }

    private fun quickZoom(event: MotionEvent) {
        if (!moved && abs(event.y - downY) < slop) return
        took()
        val at = camera.unproject(downX.toDouble(), downY.toDouble())
        move(camera.copy(zoom = camera.zoom + (event.y - quickY) / (QUICK * density)).valid()
            .holding(at, downX.toDouble(), downY.toDouble()))
        quickY = event.y
    }

    private fun measure(event: MotionEvent) {
        val dx = event.getX(1) - event.getX(0)
        val dy = event.getY(1) - event.getY(0)
        midX = (event.getX(0) + event.getX(1)) / 2
        midY = (event.getY(0) + event.getY(1)) / 2
        span = hypot(dx, dy)
        angle = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
    }

    private fun twoFingers(event: MotionEvent) {
        measure(event)
        startSpan = span
        startY = midY
        turned = 0f
        turning = false
        pinching = false
        tilting = false
    }

    /** Whether the fingers turned by so many degrees. Close together, they do so by accident. */
    private fun turns(degrees: Float) = abs(turned) > degrees && Math.toRadians(abs(turned).toDouble()) * span / 2 > 28 * density

    private fun pinch(event: MotionEvent) {
        val x = midX
        val y = midY
        val wide = span
        val was = angle
        measure(event)
        val turn = ((angle - was) % 360 + 540) % 360 - 180
        turned += turn
        if (!moved) {
            val level = abs(((angle % 180) + 180) % 180 - 90) > 45
            when {
                abs(span - startSpan) > slop -> pinching = true
                turns(15f) -> turning = true
                // Two fingers side by side, going up or down together.
                level && abs(midY - startY) > slop -> tilting = true
                else -> return
            }
            took()
        }
        if (tilting) {
            move(camera.copy(tilt = camera.tilt - (midY - y) / (4 * density)))
            return
        }
        // Fingers always turn a little while pinching, which nobody means.
        if (!turning && turns(25f)) turning = true
        val at = camera.unproject(x.toDouble(), y.toDouble())
        val zoom = if (wide > 0 && span > 0) log2(span / wide) else 0f
        val round = if (turning) -turn else 0f
        move(camera.copy(zoom = camera.zoom + zoom, bearing = camera.bearing + round).valid()
            .holding(at, midX.toDouble(), midY.toDouble()))
        val now = SystemClock.uptimeMillis()
        val seconds = (now - pinchedAt) / 1000f
        if (seconds in 0.001f..0.1f) {
            // Evened out a little, as fingers tremble.
            zooming += (zoom / seconds - zooming) * 0.4f
            spinning += (round / seconds - spinning) * 0.4f
        }
        pinchedAt = now
    }

    private companion object {
        /** How much of the speed goes in a millisecond. */
        const val SLOWING = 0.002f
        /** How far one finger goes to zoom in once, in dp. */
        const val QUICK = 100
        /** Across the narrow side of the screen. */
        const val MOST_PIXELS = 1200
        /** Across a place's icon in the lists, in pixels. */
        const val FLAT_ICON = 216
        /** Milliseconds before a picture that couldn't be had is asked for again. */
        const val PICTURE_PATIENCE = 10_000L
    }
}
