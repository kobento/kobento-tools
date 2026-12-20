package dev.kobento.pdf2rc

import androidx.compose.remote.creation.RemoteComposeWriter
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import java.io.Writer

/**
 * Two versions of a PDF compared by their text, and shown as RemoteCompose: the pages as
 * [Pdf2Rc] draws them, with the words that left marked in red and those that came in green.
 *
 * The comparison is of the words in reading order, through the whole document (the longest run
 * of words the two share stays unmarked: Myers' algorithm), so text that only moved down a page
 * because of an insertion above it is not marked. What is not text (pictures, drawings, a
 * colour or a font changed) is not compared. The converted document itself holds no text (its
 * text is outlines), which is why this starts from the PDFs.
 */
object PdfDiff {
    /** A word, and where it is on its page: in points from the page's top left, as the page is shown. */
    class Word(val text: String, val page: Int, val x: Float, val top: Float, val width: Float, val height: Float)

    /** [pdf]'s words in reading order (of its pages from [first], at most [maxPages]). */
    fun words(pdf: PDDocument, first: Int = 0, maxPages: Int = Int.MAX_VALUE): List<Word> {
        val out = ArrayList<Word>()
        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String, positions: List<TextPosition>) {
                // (A run may hold several words, where the PDF writes its spaces.)
                var from = -1
                for (i in 0..positions.size) {
                    val space = i == positions.size || positions[i].unicode.isNullOrBlank()
                    if (!space && from < 0) from = i
                    if (space && from >= 0) { add(positions.subList(from, i)); from = -1 }
                }
            }

            private fun add(p: List<TextPosition>) {
                val text = p.joinToString("") { it.unicode }
                val size = p.maxOf { it.fontSizeInPt }.let { if (it > 0f) it else p.maxOf { g -> g.height } * 1.4f }
                val left = p.minOf { it.x }
                val right = p.maxOf { it.x + it.width }
                // From over its tallest letters to under those that hang.
                out.add(Word(text, currentPageNo - 1, left, p.first().y - size * 0.82f, right - left, size * 1.1f))
            }
        }
        stripper.startPage = first + 1
        stripper.endPage = minOf(pdf.numberOfPages.toLong(), first.toLong() + maxPages).toInt()
        stripper.writeText(pdf, object : Writer() {
            override fun write(c: CharArray, off: Int, len: Int) {}
            override fun flush() {}
            override fun close() {}
        })
        return out
    }

    /** Which of [a]'s words are not in [b] (in order), and which of [b]'s are not in [a]. */
    class Changes(val removed: BooleanArray, val added: BooleanArray) {
        val removedCount get() = removed.count { it }
        val addedCount get() = added.count { it }
    }

    /**
     * The shortest edit from [a] to [b] (Myers). Two texts that differ by more than [MAX_EDITS]
     * words between their common start and end are told apart there as a whole.
     */
    fun compare(a: List<String>, b: List<String>): Changes {
        val removed = BooleanArray(a.size)
        val added = BooleanArray(b.size)
        var start = 0
        while (start < a.size && start < b.size && a[start] == b[start]) start++
        var endA = a.size
        var endB = b.size
        while (endA > start && endB > start && a[endA - 1] == b[endB - 1]) { endA--; endB-- }
        val n = endA - start
        val m = endB - start
        if (n == 0 || m == 0) {
            for (i in start until endA) removed[i] = true
            for (i in start until endB) added[i] = true
            return Changes(removed, added)
        }
        val max = minOf(n + m, MAX_EDITS)
        // v[k + max]: how far along a the furthest path on diagonal k (x - y) has come; one per step, to walk back.
        val trace = ArrayList<IntArray>()
        var v = IntArray(2 * max + 2)
        var found = -1
        search@ for (d in 0..max) {
            trace.add(v.copyOf())
            for (k in -d..d step 2) {
                var x = if (k == -d || (k != d && v[k - 1 + max] < v[k + 1 + max])) v[k + 1 + max] else v[k - 1 + max] + 1
                var y = x - k
                while (x < n && y < m && a[start + x] == b[start + y]) { x++; y++ }
                v[k + max] = x
                if (x >= n && y >= m) { found = d; break@search }
            }
        }
        if (found < 0) {
            for (i in start until endA) removed[i] = true
            for (i in start until endB) added[i] = true
            return Changes(removed, added)
        }
        var x = n
        var y = m
        for (d in found downTo 1) {
            v = trace[d]
            val k = x - y
            val down = k == -d || (k != d && v[k - 1 + max] < v[k + 1 + max])
            val fromK = if (down) k + 1 else k - 1
            val fromX = v[fromK + max]
            val fromY = fromX - fromK
            // (The words shared after the step are passed over; then the step itself.)
            if (down) added[start + fromY] = true else removed[start + fromX] = true
            x = fromX
            y = fromY
        }
        return Changes(removed, added)
    }
    const val MAX_EDITS = 4000

    /** A rectangle to mark on a page, in points from its top left. */
    class Mark(val page: Int, val left: Float, val top: Float, val right: Float, val bottom: Float)

    /** The marks over the [changed] ones of [words]: one for each run of them along a line. */
    fun marks(words: List<Word>, changed: BooleanArray): List<Mark> {
        val out = ArrayList<Mark>()
        var i = 0
        while (i < words.size) {
            if (!changed[i]) { i++; continue }
            val w = words[i]
            var right = w.x + w.width
            var top = w.top
            var bottom = w.top + w.height
            var j = i + 1
            // The next ones changed too, on the same line and after it: the same mark.
            while (j < words.size && changed[j] && words[j].page == w.page && Math.abs(words[j].top - w.top) < w.height * 0.5f && words[j].x >= right - w.height * 0.3f) {
                right = words[j].x + words[j].width
                top = minOf(top, words[j].top)
                bottom = maxOf(bottom, words[j].top + words[j].height)
                j++
            }
            out.add(Mark(w.page, w.x, top, right, bottom))
            i = j
        }
        return out
    }

    /** Where words left [words] without others taking their place there: a thin mark before the word that follows them (after the last one, at the end). */
    private fun carets(words: List<Word>, gone: List<Int>): List<Mark> = gone.distinct().mapNotNull { at ->
        val w = words.getOrNull(at) ?: words.lastOrNull() ?: return@mapNotNull null
        val x = if (at < words.size) w.x - w.height * 0.12f else w.x + w.width + w.height * 0.12f
        Mark(w.page, x - w.height * 0.07f, w.top, x + w.height * 0.07f, w.top + w.height)
    }

    class Result(val bytes: ByteArray, val width: Int, val height: Int, val removed: Int, val added: Int, val stats: Stats)

    /**
     * [old] and [new] as one document [width] pixels across, their differences marked.
     * Side by side: [old] on the left with what left it in red, [new] on the right with what
     * came in green, page beside page. Otherwise ([inline]) [new] alone, with what came in
     * green and a red mark where words left with none in their place.
     */
    fun convert(old: PDDocument, new: PDDocument, width: Int, inline: Boolean = false, maxPages: Int = 50, gap: Int = 16, back: Int = 0xFF2A2D34.toInt()): Result {
        val a = words(old, 0, maxPages)
        val b = words(new, 0, maxPages)
        val changes = compare(a.map { it.text }, b.map { it.text })
        val removed = marks(a, changes.removed)
        val added = marks(b, changes.added)
        // Inline, where words left: before the word of the new one that follows them.
        val gone = ArrayList<Int>()
        if (inline) {
            var j = 0
            var replaced = false
            // (The words kept pair up in order: a's kept word i stands at b's kept word j.)
            for (i in a.indices) {
                while (j < b.size && changes.added[j]) { j++; replaced = true }
                // (Words that came where these left say so already, in green.)
                if (changes.removed[i]) { if (!replaced) gone.add(j) } else { j++; replaced = false }
            }
        }
        val pagesA = if (inline) 0 else minOf(old.numberOfPages, maxPages)
        val pagesB = minOf(new.numberOfPages, maxPages)
        val column = if (inline) width.toFloat() else (width - gap) / 2f
        val rightX = if (inline) 0f else column + gap
        // Each row: a page of each, as tall as the taller.
        val rows = maxOf(pagesA, pagesB)
        val tops = FloatArray(rows)
        var height = 0f
        fun tall(pdf: PDDocument, i: Int, count: Int) = if (i < count) Pdf2Rc.size(pdf.getPage(i)).let { (pw, ph) -> ph * column / pw } else 0f
        for (i in 0 until rows) { tops[i] = height; height += maxOf(tall(old, i, pagesA), tall(new, i, pagesB)) + gap }
        val total = Math.ceil((height - gap).coerceAtLeast(1f).toDouble()).toInt()

        val stats = Stats()
        val w = RemoteComposeWriter(width, total, "PDF, compared", Pdf2Rc.services)
        w.rcPaint.setColor(back).setStyle(RcPage.FILL).commit()
        w.drawRect(0f, 0f, width.toFloat(), total.toFloat())
        val out = RcPage(w, stats)
        fun side(pdf: PDDocument, count: Int, x: Float, marks: List<Mark>, color: Int) {
            val byPage = marks.groupBy { it.page }
            for (i in 0 until count) {
                val page = pdf.getPage(i)
                Pdf2Rc.page(w, out, page, x, tops[i], column)
                val k = column / Pdf2Rc.size(page).first
                val here = byPage[i] ?: continue
                // Over the page, see-through: the text shows under its mark.
                w.rcPaint.setColor(color).setStyle(RcPage.FILL).commit()
                for (m in here) w.drawRect(x + m.left * k, tops[i] + m.top * k, x + m.right * k, tops[i] + m.bottom * k)
                out.forgetPaint()
            }
        }
        if (!inline) side(old, pagesA, 0f, removed, REMOVED)
        side(new, pagesB, rightX, added, ADDED)
        if (inline) {
            val byPage = carets(b, gone).groupBy { it.page }
            for (i in 0 until pagesB) {
                val k = column / Pdf2Rc.size(new.getPage(i)).first
                val here = byPage[i] ?: continue
                w.rcPaint.setColor(CARET).setStyle(RcPage.FILL).commit()
                for (m in here) w.drawRect(m.left * k, tops[i] + m.top * k, m.right * k, tops[i] + m.bottom * k)
            }
        }
        return Result(w.encodeToByteArray(), width, total, changes.removedCount, changes.addedCount, stats)
    }

    /** The changes as text, one a line: the page (of the new one, or of the old one for words that only left), what left (-) and what came (+). */
    fun list(old: PDDocument, new: PDDocument, maxPages: Int = Int.MAX_VALUE): List<String> {
        val a = words(old, 0, maxPages)
        val b = words(new, 0, maxPages)
        val c = compare(a.map { it.text }, b.map { it.text })
        val out = ArrayList<String>()
        var i = 0
        var j = 0
        while (i < a.size || j < b.size) {
            val minus = ArrayList<String>()
            val plus = ArrayList<String>()
            val page = if (j < b.size && c.added[j]) "p${b[j].page + 1}" else if (i < a.size) "p${a[i].page + 1} (before)" else ""
            while (i < a.size && c.removed[i]) minus.add(a[i++].text)
            while (j < b.size && c.added[j]) plus.add(b[j++].text)
            if (minus.isNotEmpty() || plus.isNotEmpty()) out.add("$page:" + (if (minus.isEmpty()) "" else " - " + minus.joinToString(" ")) + (if (plus.isEmpty()) "" else " + " + plus.joinToString(" ")))
            // A word they share.
            if (i < a.size && j < b.size && !c.removed[i] && !c.added[j]) { i++; j++ }
            else if (i >= a.size && j < b.size && !c.added[j]) j++
            else if (j >= b.size && i < a.size && !c.removed[i]) i++
        }
        return out
    }

    const val REMOVED = 0x55FF3B30
    const val ADDED = 0x5534C759
    const val CARET = 0xE6FF3B30.toInt()
}
