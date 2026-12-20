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
 *
 * pdf2rc diff OLD.pdf NEW.pdf OUT.rc [--width N] [--pages N] [--inline] [--list]
 *
 * The two compared by their text ([PdfDiff]): OLD beside NEW, what left in red and what came in
 * green. --inline: NEW alone, with a red mark where words left. --list: the changes as text too.
 */
fun main(args: Array<String>) {
    if (args.firstOrNull() == "diff") return diff(args.drop(1))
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

private fun diff(args: List<String>) {
    val files = ArrayList<String>()
    var width = 2000
    var pages = 50
    var inline = false
    var list = false
    var i = 0
    while (i < args.size) {
        when (val a = args[i++]) {
            "--width" -> width = args[i++].toInt()
            "--pages" -> pages = args[i++].toInt()
            "--inline" -> inline = true
            "--list" -> list = true
            else -> files.add(a)
        }
    }
    if (files.size != 3) {
        System.err.println("usage: pdf2rc diff OLD.pdf NEW.pdf OUT.rc [--width N] [--pages N] [--inline] [--list]")
        exitProcess(2)
    }
    java.util.logging.Logger.getLogger("org.apache").level = java.util.logging.Level.SEVERE
    PDDocument.load(File(files[0])).use { old ->
        PDDocument.load(File(files[1])).use { new ->
            val r = PdfDiff.convert(old, new, width, inline, pages)
            File(files[2]).writeBytes(r.bytes)
            println("${files[2]}: ${r.width}x${r.height} px, ${r.bytes.size} bytes. ${r.removed} word(s) left, ${r.added} came. ${r.stats}")
            if (list) PdfDiff.list(old, new, pages).forEach(::println)
        }
    }
}
