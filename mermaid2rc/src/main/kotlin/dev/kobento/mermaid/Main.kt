package dev.kobento.mermaid

import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.creation.RemoteComposeWriter
import java.io.File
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

/** [source] as a RemoteCompose document of its own, at most [width] wide; its bytes, or the errors. */
fun mermaidToRc(source: String, width: Float = 800f, em: Float = 16f, theme: Theme = Theme.LIGHT, metrics: Metrics = Metrics.AWT): Pair<ByteArray?, List<MermaidError>> {
    val r = MermaidLayout.layout(source, width, em, metrics)
    val scene = r.scene ?: return null to r.errors
    val w = kotlin.math.ceil(scene.w).toInt().coerceAtLeast(1)
    val h = kotlin.math.ceil(scene.h).toInt().coerceAtLeast(1)
    val writer = RemoteComposeWriter(w, h, "Mermaid diagram", Services)
    writer.rcPaint.setColor(theme.of(Paint(Ink.BACK))).setStyle(0).commit()
    writer.drawRect(0f, 0f, w.toFloat(), h.toFloat())
    RcRender.draw(scene, writer, 0f, 0f, theme, metrics)
    return writer.encodeToByteArray() to emptyList()
}

/** mermaid2rc IN.mmd OUT.rc [--width 800] [--em 16] [--dark] [--square]: IN may be "-" (the standard input); a ```mermaid block in it is taken. */
fun main(args: Array<String>) {
    val files = args.filter { !it.startsWith("--") && args.getOrNull(args.indexOf(it) - 1)?.let { p -> p == "--width" || p == "--em" } != true }
    if (files.size != 2) {
        System.err.println("usage: mermaid2rc IN.mmd OUT.rc [--width 800] [--em 16] [--dark] [--square]")
        exitProcess(2)
    }
    fun opt(name: String) = args.indexOf(name).takeIf { it >= 0 }?.let { args.getOrNull(it + 1)?.toFloatOrNull() }
    val text = if (files[0] == "-") System.`in`.readBytes().decodeToString() else File(files[0]).readText()
    // (A Markdown file: its first ```mermaid block.)
    val source = Regex("""```mermaid[^\n]*\n(.*?)\n```""", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1) ?: text
    Drawing.curves = "--square" !in args
    val (bytes, errors) = mermaidToRc(source, opt("--width") ?: 800f, opt("--em") ?: 16f, if ("--dark" in args) Theme.DARK else Theme.LIGHT)
    if (bytes == null) {
        for (e in errors) System.err.println("${files[0]}:${e.line}: ${e.message}")
        exitProcess(1)
    }
    File(files[1]).writeBytes(bytes)
    println("${files[1]}: ${bytes.size} bytes")
}
