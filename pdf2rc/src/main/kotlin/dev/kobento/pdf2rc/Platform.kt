package dev.kobento.pdf2rc

import org.apache.pdfbox.pdmodel.graphics.image.PDImage
import java.awt.geom.Path2D
import java.awt.geom.PathIterator
import java.awt.geom.Point2D
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** What PDFBox names with this platform's own types (here: Java's; on Android, PdfBox-Android's). */
typealias Pt = Point2D
typealias Wind = Int

object Platform {
    fun pt(x: Float, y: Float): Pt = Point2D.Float(x, y)
    fun x(p: Pt) = p.x.toFloat()
    fun y(p: Pt) = p.y.toFloat()
    fun evenOdd(w: Wind) = w == Path2D.WIND_EVEN_ODD

    /** A glyph's outline as PDFBox gives it, as ours. */
    fun outline(path: java.awt.geom.GeneralPath): PathBuf {
        val out = PathBuf()
        val c = FloatArray(6)
        val i = path.getPathIterator(null)
        while (!i.isDone) {
            when (i.currentSegment(c)) {
                PathIterator.SEG_MOVETO -> out.moveTo(c[0], c[1])
                PathIterator.SEG_LINETO -> out.lineTo(c[0], c[1])
                PathIterator.SEG_QUADTO -> out.quadTo(c[0], c[1], c[2], c[3])
                PathIterator.SEG_CUBICTO -> out.cubicTo(c[0], c[1], c[2], c[3], c[4], c[5])
                PathIterator.SEG_CLOSE -> out.close()
            }
            i.next()
        }
        return out
    }

    /** [image] as a PNG file's bytes, with its size; null if it cannot be read. */
    fun png(image: PDImage): Triple<ByteArray, Int, Int>? {
        val b = image.image ?: return null
        val out = ByteArrayOutputStream()
        if (!ImageIO.write(b, "png", out)) return null
        return Triple(out.toByteArray(), b.width, b.height)
    }
}
