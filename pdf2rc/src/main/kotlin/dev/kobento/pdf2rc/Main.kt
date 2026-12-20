package dev.kobento.pdf2rc

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import java.io.File
import javax.imageio.ImageIO
import kotlin.system.exitProcess

/**
 * pdf2rc IN.pdf OUT.rc [--width N] [--first N] [--pages N] [--reference REF.png]
 *
 * --reference: also PDFBox's own picture of the first page converted, at the same width, to
 * compare a render of OUT.rc with (rc2image OUT.rc out.png).
 */
fun main(args: Array<String>) {
    val files = ArrayList<String>()
    var width = 1200
    var first = 0
    var pages = 50
    var reference: String? = null
    var i = 0
    while (i < args.size) {
        when (val a = args[i++]) {
            "--width" -> width = args[i++].toInt()
            "--first" -> first = args[i++].toInt() - 1
            "--pages" -> pages = args[i++].toInt()
            "--reference" -> reference = args[i++]
            else -> files.add(a)
        }
    }
    if (files.size != 2) {
        System.err.println("usage: pdf2rc IN.pdf OUT.rc [--width N] [--first N] [--pages N] [--reference REF.png]")
        exitProcess(2)
    }
    // (PDFBox says a great deal about fonts it stands in for: only what is wrong.)
    java.util.logging.Logger.getLogger("org.apache").level = java.util.logging.Level.SEVERE
    PDDocument.load(File(files[0])).use { pdf ->
        if (first !in 0 until pdf.numberOfPages) { System.err.println("pdf2rc: no page ${first + 1} (${pdf.numberOfPages} pages)"); exitProcess(2) }
        val r = Pdf2Rc.convert(pdf, width, first, pages)
        File(files[1]).writeBytes(r.bytes)
        println("${files[1]}: ${r.width}x${r.height} px, ${r.bytes.size} bytes. ${r.stats}")
        reference?.let {
            val scale = width / Pdf2Rc.size(pdf.getPage(first)).first
            ImageIO.write(PDFRenderer(pdf).renderImage(first, scale, ImageType.RGB), "png", File(it))
        }
    }
}
