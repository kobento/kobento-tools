package dev.kobento.svg

import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.creation.RemoteComposeWriter
import java.io.File
import kotlin.math.ceil
import kotlin.system.exitProcess

/** What the writer asks of the platform: nothing here draws pictures or parses paths. */
object Services : RcPlatformServices {
    override fun imageToByteArray(image: Any): ByteArray? = image as? ByteArray
    override fun getImageWidth(image: Any) = 0
    override fun getImageHeight(image: Any) = 0
    override fun isAlpha8Image(image: Any) = false
    override fun pathToFloatArray(path: Any): FloatArray? = path as? FloatArray
    override fun parsePath(pathData: String): Any = throw UnsupportedOperationException("no paths")
    override fun log(category: RcPlatformServices.LogCategory, message: String) {}
}

/**
 * [svg] as a RemoteCompose document of its own: [width] wide (its own width when null; its height in
 * proportion), on [background] (ARGB; 0: none). Throws [SvgException] if it is not an SVG.
 */
fun svgToRc(svg: String, width: Float? = null, background: Int = 0, metrics: Metrics = Metrics.ESTIMATE): Pair<ByteArray, Picture> {
    val p = SvgReader.read(svg, metrics)
    val w = width ?: p.width
    val h = w * p.height / p.width
    val iw = ceil(w).toInt().coerceAtLeast(1)
    val ih = ceil(h).toInt().coerceAtLeast(1)
    val writer = RemoteComposeWriter(iw, ih, p.title ?: "SVG picture", Services)
    if ((background ushr 24) != 0) {
        writer.rcPaint.setColor(background).setStyle(0).commit()
        writer.drawRect(0f, 0f, iw.toFloat(), ih.toFloat())
    }
    p.draw(writer, 0f, 0f, w, h)
    return writer.encodeToByteArray() to p
}

/** svg2rc IN.svg OUT.rc [--width N] [--background #fff]: IN may be "-" (the standard input). */
fun main(args: Array<String>) {
    val valued = setOf("--width", "--background")
    val files = args.filterIndexed { i, a -> !a.startsWith("--") && args.getOrNull(i - 1) !in valued }
    if (files.size != 2) {
        System.err.println("usage: svg2rc IN.svg OUT.rc [--width N] [--background #ffffff]")
        exitProcess(2)
    }
    fun opt(name: String) = args.indexOf(name).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }
    val text = if (files[0] == "-") System.`in`.readBytes().decodeToString() else File(files[0]).readText()
    val (bytes, p) = try {
        svgToRc(text, opt("--width")?.toFloatOrNull(), opt("--background")?.let { Css.color(it) } ?: 0)
    } catch (e: SvgException) {
        System.err.println("${files[0]}: ${e.message}")
        exitProcess(1)
    }
    File(files[1]).writeBytes(bytes)
    println("${files[1]}: ${bytes.size} bytes, ${p.stats()}" + if (p.skipped.isEmpty()) "" else "; not drawn: " + p.skipped.entries.joinToString { "${it.key} (${it.value})" })
}
