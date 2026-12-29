// Draws the map to a picture on a computer, with the app's own code and Apple's live tiles.
//   preview out.png lat lon zoom [bearing tilt look width height density]
import com.darwinmaps.app.apple.AppleTiles
import com.darwinmaps.app.map.*
import java.awt.*
import java.awt.font.TextAttribute
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import kotlinx.coroutines.*
import okhttp3.OkHttpClient

fun picture(image: BufferedImage): Picture {
    val out = ByteBuffer.allocateDirect(image.width * image.height * 4)
    for (y in 0 until image.height) for (x in 0 until image.width) {
        val c = image.getRGB(x, y); val a = c ushr 24
        for (s in intArrayOf(16, 8, 0)) out.put(((c shr s and 0xff) * a / 255).toByte())
        out.put(a.toByte())
    }
    return Picture(image.width, image.height, out)
}
fun read(data: ByteArray) = ImageIO.read(ByteArrayInputStream(data))?.let(::picture)

object AwtPainter : Painter {
    private val g = BufferedImage(1, 1, 2).createGraphics()
    // Close to what phones have, in the weights that this computer can draw.
    private fun font(size: Float, spacing: Float, face: Int) = Font(if (face and Painter.NARROW != 0) "Avenir Next Condensed" else "Helvetica Neue", 0, 1).deriveFont(mapOf(TextAttribute.SIZE to size, TextAttribute.TRACKING to spacing,
        TextAttribute.WEIGHT to if (face and Painter.BOLD != 0) TextAttribute.WEIGHT_BOLD else TextAttribute.WEIGHT_REGULAR,
        TextAttribute.POSTURE to if (face and Painter.ITALIC != 0) TextAttribute.POSTURE_OBLIQUE else TextAttribute.POSTURE_REGULAR))
    override fun measure(text: String, size: Float, spacing: Float, face: Int) = font(size, spacing, face).getStringBounds(text, g.fontRenderContext).width.toFloat()
    override fun paint(text: String, size: Float, spacing: Float, halo: Float, face: Int, color: Int, haloColor: Int, align: Int): Picture {
        val lines = text.split('\n'); val f = font(size, spacing, face); val pad = halo.toInt() + 2; val step = size * Painter.LINE
        val image = BufferedImage((lines.maxOf { measure(it, size, spacing, face) } + 2 * pad).toInt() + 1, (lines.size * step + 2 * pad).toInt() + 1, 2)
        val d = image.createGraphics(); d.font = f; d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        fun c(v: Int) = Color(v and 0xff, v shr 8 and 0xff, v shr 16 and 0xff, v ushr 24)
        for ((stroke, paint) in listOf(true to haloColor, false to color)) for ((i, line) in lines.withIndex()) {
            val room = image.width - 2 * pad - measure(line, size, spacing, face)
            val shape = java.awt.font.TextLayout(line, f, d.fontRenderContext).getOutline(java.awt.geom.AffineTransform.getTranslateInstance(
                (pad + room * (align + 1) / 2).toDouble(), (pad + i * step + size * 0.92f).toDouble()))
            d.color = c(paint); if (stroke) { d.stroke = BasicStroke(2 * halo, 1, 1); d.draw(shape) } else d.fill(shape)
        }
        return picture(image)
    }
}

fun dot(size: Int) = picture(BufferedImage(size, size, 2).also { val g = it.createGraphics(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.color = Color.WHITE; g.fillOval(0, 0, size, size); g.color = Color(0x007aff); g.fillOval(size / 6, size / 6, size - size / 3, size - size / 3) })

fun main(a: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val n = a.drop(1).map { it.toDoubleOrNull() }
    fun arg(i: Int, or: Double) = n.getOrNull(i) ?: or
    val look = a.getOrElse(6) { "light" }
    val w = arg(6, 1080.0).toInt(); val h = arg(7, 1920.0).toInt()
    val camera = Camera(Mercator.x(arg(1, 0.0)), Mercator.y(arg(0, 0.0)), arg(2, 2.0), arg(3, 0.0), arg(4, 0.0), if (arg(4, 0.0) > 0) h * 0.2 else 0.0, w, h, arg(8, 2.6).toFloat()).valid()
    val folder = File(System.getProperty("java.io.tmpdir"), "darwin-preview"); val files = DiskCache(folder, 500L shl 20)
    val apple = AppleTiles(OkHttpClient(), File(folder, "apple"), TileNames::style); val scope = CoroutineScope(SupervisorJob()); val errors = ConcurrentHashMap<String, Int>()
    val dark = look != "light"
    val icons = ConcurrentHashMap<String, Picture>(); val asked = ConcurrentHashMap.newKeySet<String>()
    // With a folder of kept maps, there is nothing else: as on a phone without a connection.
    val offline = System.getProperty("offline")?.let { Offline(File(it)) }
    lateinit var map: NativeMap
    lateinit var store: TileStore
    map = NativeMap(AwtPainter, { name, _ ->
        icons[name] ?: null.also { if (asked.add(name)) scope.launch(Dispatchers.IO) {
            try { val data = if (offline != null) offline.picture(name, dark) ?: ByteArray(0) else files.read("$dark/$name") ?: apple.picture(name, dark).also { files.write("$dark/$name", it) }; icons[name] = (if (data.isEmpty()) null else read(data)) ?: Picture.NONE }
            catch (e: Exception) { icons[name] = Picture.NONE; errors.merge(e.toString(), 1, Int::plus) }
            map.refresh()
        } }
    }, { dot((22 * camera.density).toInt()) }, { store.want(it) })
    store = TileStore(scope, if (offline == null) files else DiskCache(File(folder, "none"), 0), {
        if (offline != null) throw java.io.IOException("No connection")
        if (it.kind == Kind.Satellite) apple.satellite(it.z, it.x, it.y) else apple.vector(it.kind.path, it.z, it.x, it.y)
    }, { key, data -> if (key.kind == Kind.Satellite) map.ground(key, read(data) ?: Picture.NONE) else map.tile(key, data) }, {}, { errors.merge(it.toString(), 1, Int::plus) }, offline = offline, ready = apple::ready)
    val route = System.getProperty("route")?.split(' ')?.map { p -> p.split(',').map { it.toDouble() } }
    map.look(camera); map.style(dark, look == "satellite", System.getProperty("nolabels") == null, System.getProperty("driving") != null)
    if (System.getProperty("bare") == null) map.markers(listOf(Marker(camera.x, camera.y, "dot")))
    map.trails(route?.let { r ->
        val x = Mercator.x(r[0][1]); val y = Mercator.y(r[0][0])
        listOf(Trail(x, y, r.flatMap { listOf((Mercator.x(it[1]) - x).toFloat(), (Mercator.y(it[0]) - y).toFloat()) }.toFloatArray(), rgba(0x1a7dff), 7f, rgba(0x0a55c8), 1.5f))
    }.orEmpty())
    val end = System.currentTimeMillis() + 25_000; var quiet = 0; var p: ByteArray? = null
    while (System.currentTimeMillis() < end && quiet < 8) {
        p = map.picture(w, h); checkNotNull(p)
        quiet = if (scope.coroutineContext[Job]!!.children.any { it.isActive }) 0 else quiet + 1; Thread.sleep(30)
    }
    val t = System.nanoTime(); repeat(20) { map.picture(w, h) }
    println("${"%.1f".format((System.nanoTime() - t) / 120e6)} ms a frame, errors $errors")
    val image = BufferedImage(w, h, 1); val o = p!!
    for (y in 0 until h) for (x in 0 until w) { val i = (y * w + x) * 4; image.setRGB(x, y, (o[i].toInt() and 0xff shl 16) or (o[i + 1].toInt() and 0xff shl 8) or (o[i + 2].toInt() and 0xff)) }
    ImageIO.write(image, "png", File(a[0])); map.close(); System.exit(0)
}
