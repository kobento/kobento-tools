package dev.kobento.mermaid

import java.awt.Font
import java.awt.font.FontRenderContext
import kotlin.math.max
import kotlin.math.min

// A diagram laid out: what is drawn and where, in its own units, with nothing of how it is drawn.
// Colours are roles the renderer's theme gives (or a colour the source gave, kept as it is).

/** What a colour is for: the theme says what it is. */
enum class Ink {
    BACK, NODE, NODE_LINE, EDGE, TEXT, SOFT, GROUP, GROUP_LINE, NOTE, NOTE_LINE, FRAME, LABEL_BACK, ACTOR,
    /** Lines a chart is measured by. */
    GRID,
    /** Colours that tell apart what a chart or a plan shows (slices, series, branches, sections): in turn. */
    C0, C1, C2, C3, C4, C5, C6, C7,
    /** Words on those colours. */
    ON_C,
    /** Each of those colours made light: a ground (a node, a section, a field) in that family. */
    T0, T1, T2, T3, T4, T5, T6, T7,
    /** Words (and lines) on that light ground: the family's colour, readable on it. */
    K0, K1, K2, K3, K4, K5, K6, K7,
    /** Each family between its colour and its light ground: a flow, a light bar, a second shade. */
    L0, L1, L2, L3, L4, L5, L6, L7;

    companion object {
        val SERIES = listOf(C0, C1, C2, C3, C4, C5, C6, C7)
        val TINTS = listOf(T0, T1, T2, T3, T4, T5, T6, T7)
        val INKS = listOf(K0, K1, K2, K3, K4, K5, K6, K7)
        val LIGHTS = listOf(L0, L1, L2, L3, L4, L5, L6, L7)
        private fun at(i: Int) = ((i % SERIES.size) + SERIES.size) % SERIES.size
        /** The [i]th of the series' colours (round again after the last). */
        fun series(i: Int) = SERIES[at(i)]
        /** The [i]th family's light ground. */
        fun tint(i: Int) = TINTS[at(i)]
        /** Words on the [i]th family's light ground. */
        fun ink(i: Int) = INKS[at(i)]
        /** The [i]th family, half light. */
        fun light(i: Int) = LIGHTS[at(i)]
    }
}

/**
 * The families of colour, by what they say (a diagram's roles, not its order): [BLUE] the main
 * thing, [TEAL] stores and success, [AMBER] decisions and notes, [PURPLE] queues and interfaces,
 * [RED] failure, [SLATE] what is around. In this order they are also the series' colours.
 */
object Hue {
    const val BLUE = 0; const val TEAL = 1; const val AMBER = 2; const val PURPLE = 3; const val RED = 4; const val SLATE = 5
    /** In turn, for things told apart by their order (entities, branches, sections): the lively ones first, slate last. */
    val TURN = intArrayOf(BLUE, PURPLE, TEAL, AMBER, RED, SLATE, 6, 7)
    fun turn(i: Int) = TURN[((i % TURN.size) + TURN.size) % TURN.size]
}

/** A colour: a role of the theme's, or one the source gave ([argb]). */
data class Paint(val ink: Ink, val argb: Int? = null, val alpha: Float = 1f)

sealed class Mark
/** A shape [w] × [h] at [x], [y] (its corner). */
class Figure(val shape: Shape, val x: Float, val y: Float, val w: Float, val h: Float, val fill: Paint, val stroke: Paint, val width: Float, val dashed: Boolean = false) : Mark()
/** A line through [points] (x, y, x, y…), straight between them, or [curved]: cubic curves, each from a point by two control points to the next (1 + 3n points); heads at its ends. */
/** A line through [points] (x, y, x, y…; [curved]: as cubic Béziers, 3n+1 points); [connector]: an edge between boxes (curved when [Drawing.curves]). */
class Stroke(val points: FloatArray, val curved: Boolean, val paint: Paint, val width: Float, val dashed: Boolean, val head: Head, val tail: Head, val connector: Boolean = false) : Mark() {
    /** The points it is drawn through: its curve flattened, or its square route made smooth. */
    val drawn: FloatArray get() = if (Drawing.curves && connector && !curved && points.size >= 6) flatten(smooth(points), true) else flatten(points, curved)
}

/** How edges are drawn, for every diagram: [curves] (the default), each edge between boxes a smooth curve along its route; off, square bends. */
object Drawing {
    @JvmField var curves = true
}

/**
 * A square route made smooth, as cubic Béziers (3n+1 points), leaving and arriving the way it did:
 * one bend, a quarter curve; two (out, across, in), one S; more, through the middle of each leg
 * between, its corners pulling it.
 */
fun smooth(p: FloatArray): FloatArray {
    val n = p.size / 2
    fun x(i: Int) = p[i * 2]
    fun y(i: Int) = p[i * 2 + 1]
    if (n == 4) return p.copyOf()
    val out = ArrayList<Float>()
    // (A quadratic from (ax, ay) to (bx, by) pulled by (cx, cy), as a cubic.)
    fun quad(ax: Float, ay: Float, cx: Float, cy: Float, bx: Float, by: Float) {
        if (out.isEmpty()) { out.add(ax); out.add(ay) }
        out.add(ax + (cx - ax) * 2f / 3f); out.add(ay + (cy - ay) * 2f / 3f)
        out.add(bx + (cx - bx) * 2f / 3f); out.add(by + (cy - by) * 2f / 3f)
        out.add(bx); out.add(by)
    }
    var ax = x(0); var ay = y(0)
    for (i in 1 until n - 1) {
        val last = i == n - 2
        val bx = if (last) x(n - 1) else (x(i) + x(i + 1)) / 2
        val by = if (last) y(n - 1) else (y(i) + y(i + 1)) / 2
        quad(ax, ay, x(i), y(i), bx, by)
        ax = bx; ay = by
    }
    return out.toFloatArray()
}
/** A closed shape through [points] (x, y, x, y…), filled and outlined. */
class Poly(val points: FloatArray, val fill: Paint, val stroke: Paint, val width: Float, val dashed: Boolean = false) : Mark()
/** A slice of a disc around ([cx], [cy]): from [start] degrees (0: to the right, going clockwise) through [sweep]. */
class Sector(val cx: Float, val cy: Float, val r: Float, val start: Float, val sweep: Float, val fill: Paint, val stroke: Paint, val width: Float) : Mark()
/** Lines of text, each centred on [x] (or from it: [left]), the first's top at [y]. */
/** Words: [lines] from [y] down, centred on [x] (from it, [left]); [turned], one line read upward, its middle at ([x], [y]). */
class Words(val lines: List<String>, val x: Float, val y: Float, val size: Float, val paint: Paint, val bold: Boolean = false, val italic: Boolean = false, val left: Boolean = false, val turned: Boolean = false) : Mark() {
    val lineH get() = size * LINE
}

/** A diagram laid out: [w] × [h], its marks in the order they are drawn. */
class Scene(val w: Float, val h: Float, val marks: List<Mark>, val em: Float) {
    /** What goes on the title's row, at its right (a legend): its own coordinates, from (0, 0). */
    var aside: List<Mark> = emptyList()

    /** At most [maxW] wide and [maxH] high (0: no limit): smaller in proportion if it is not; never larger. */
    fun fit(maxW: Float, maxH: Float = 0f): Scene {
        var k = 1f
        if (maxW > 0f && w > maxW) k = min(k, maxW / w)
        if (maxH > 0f && h > maxH) k = min(k, maxH / h)
        return if (k >= 1f) this else scaled(k)
    }

    fun scaled(k: Float): Scene = Scene(w * k, h * k, marks.map { m ->
        when (m) {
            is Figure -> Figure(m.shape, m.x * k, m.y * k, m.w * k, m.h * k, m.fill, m.stroke, m.width * k, m.dashed)
            is Stroke -> Stroke(FloatArray(m.points.size) { m.points[it] * k }, m.curved, m.paint, m.width * k, m.dashed, m.head, m.tail, m.connector)
            is Words -> Words(m.lines, m.x * k, m.y * k, m.size * k, m.paint, m.bold, m.italic, m.left, m.turned)
            is Poly -> Poly(FloatArray(m.points.size) { m.points[it] * k }, m.fill, m.stroke, m.width * k, m.dashed)
            is Sector -> Sector(m.cx * k, m.cy * k, m.r * k, m.start, m.sweep, m.fill, m.stroke, m.width * k)
        }
    }, em * k)

    /** Moved by ([dx], [dy]). */
    fun moved(dx: Float, dy: Float): List<Mark> = marks.map { shift(it, dx, dy) }
}

/** The line height of words, in their size. */
const val LINE = 1.3f

/** How wide words are, at a size: what the host draws with. */
fun interface Metrics {
    fun width(text: String, size: Float, bold: Boolean): Float

    companion object {
        /** This computer's sans serif (the host's own, when it has one, is better). */
        val AWT: Metrics = object : Metrics {
            private val frc = FontRenderContext(null, true, true)
            private val plain = Font(Font.SANS_SERIF, Font.PLAIN, 100)
            private val bold = Font(Font.SANS_SERIF, Font.BOLD, 100)
            override fun width(text: String, size: Float, bold: Boolean) =
                if (text.isEmpty()) 0f else ((if (bold) this.bold else plain).getStringBounds(text, frc).width / 100.0).toFloat() * size
        }
        /** Without fonts: a width a letter (for tests that must not depend on a computer's fonts). */
        val FIXED = Metrics { text, size, _ -> text.length * size * 0.55f }
    }
}

/** [text] in lines at most [maxW] wide (its own line breaks kept; a word too long for a line, cut). */
internal fun wrap(text: String, size: Float, maxW: Float, m: Metrics, bold: Boolean = false): List<String> {
    val out = ArrayList<String>()
    for (para in text.split('\n')) {
        var line = ""
        for (word in para.split(' ').filter { it.isNotEmpty() }) {
            val tried = if (line.isEmpty()) word else "$line $word"
            if (m.width(tried, size, bold) <= maxW || line.isEmpty() && m.width(word, size, bold) <= maxW) { line = tried; continue }
            if (line.isNotEmpty()) out.add(line)
            // (A word wider than a line: cut where it fits.)
            var w = word
            while (m.width(w, size, bold) > maxW && w.length > 1) {
                var k = w.length - 1
                while (k > 1 && m.width(w.substring(0, k), size, bold) > maxW) k--
                out.add(w.substring(0, k))
                w = w.substring(k)
            }
            line = w
        }
        out.add(line)
        if (out.size > 40) break
    }
    return out
}

/** How wide the widest of [lines] is. */
internal fun widest(lines: List<String>, size: Float, m: Metrics, bold: Boolean = false) = lines.maxOfOrNull { m.width(it, size, bold) } ?: 0f

/** Laid out once for a source, a width, a size of words and the metrics: kept (the last [most]). */
class SceneCache(private val most: Int = 64) {
    private val kept = object : LinkedHashMap<String, Result>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Result>?) = size > most
    }

    /** A scene, or the errors that kept it from being one. */
    class Result(val scene: Scene?, val errors: List<MermaidError>)

    @Synchronized
    fun get(source: String, maxW: Float, em: Float, metrics: Metrics, key: String = ""): Result {
        val k = "${source.hashCode()}|${source.length}|$maxW|$em|$key|${System.identityHashCode(metrics)}"
        kept[k]?.let { return it }
        return MermaidLayout.layout(source, maxW, em, metrics).also { kept[k] = it }
    }
}

object MermaidLayout {
    /**
     * A flowchart (or a kind drawn as one) laid out; one across (LR, RL) that would have to be made
     * much smaller to fit [maxW] is laid out down the page instead when that keeps it larger: a
     * narrow column reads a tall diagram, not a tiny one.
     */
    private fun flow(d: Flowchart, em: Float, metrics: Metrics, maxW: Float): Scene {
        val s = FlowLayout(d, em, metrics).layout()
        if (maxW <= 0f || s.w <= maxW * 1.25f || (d.direction != Direction.LR && d.direction != Direction.RL)) return s
        val down = d.turned(if (d.direction == Direction.LR) Direction.TB else Direction.BT)
        val t = FlowLayout(down, em, metrics).layout()
        val k1 = min(1f, maxW / s.w); val k2 = min(1f, maxW / t.w)
        return if (k2 > k1 * 1.15f) t else s
    }

    /** [source] read and laid out within [maxW] (0: no limit), its words [em] high. */
    fun layout(source: String, maxW: Float, em: Float, metrics: Metrics): SceneCache.Result {
        val p = Mermaid.parse(source)
        val d = p.diagram ?: return SceneCache.Result(null, p.errors)
        // (A layout that trips on something: an error, never a crash for the host.)
        val s = try {
            when (d) {
                is Flowchart -> flow(d, em, metrics, maxW)
                is Sequence -> SequenceLayout(d, em, metrics, maxW).layout()
                else -> Kinds.layout(d, em, metrics, maxW)
            }
        } catch (e: RuntimeException) {
            return SceneCache.Result(null, listOf(MermaidError(1, "could not be laid out (${e.message ?: e.javaClass.simpleName})")))
        }
        // (Boxes and arrows, and a timeline, a little further under their title than a chart.)
        val gap = if (d is Flowchart && d.kind == GraphKind.FLOW || d is Timeline) 1.8f else 1.1f
        return SceneCache.Result(titled(s, d.title, metrics, gap).fit(maxW), emptyList())
    }
}

/** [p] as points along it: a [curved] one's cubic curves flattened (what a renderer with lines only draws). */
fun flatten(p: FloatArray, curved: Boolean, steps: Int = 14): FloatArray {
    val n = p.size / 2
    if (!curved || n < 4 || (n - 1) % 3 != 0) return p
    val out = ArrayList<Float>()
    out.add(p[0]); out.add(p[1])
    for (seg in 0 until (n - 1) / 3) {
        val i = seg * 3
        val x0 = p[i * 2]; val y0 = p[i * 2 + 1]
        val x1 = p[i * 2 + 2]; val y1 = p[i * 2 + 3]
        val x2 = p[i * 2 + 4]; val y2 = p[i * 2 + 5]
        val x3 = p[i * 2 + 6]; val y3 = p[i * 2 + 7]
        for (s in 1..steps) {
            val t = s / steps.toFloat(); val u = 1 - t
            out.add(u * u * u * x0 + 3 * u * u * t * x1 + 3 * u * t * t * x2 + t * t * t * x3)
            out.add(u * u * u * y0 + 3 * u * u * t * y1 + 3 * u * t * t * y2 + t * t * t * y3)
        }
    }
    return out.toFloatArray()
}

/** [marks] moved so that everything is within (margin, margin) and its size. */
internal fun normalized(marks: List<Mark>, em: Float, m: Metrics): Scene {
    var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
    fun see(x: Float, y: Float) { x0 = min(x0, x); y0 = min(y0, y); x1 = max(x1, x); y1 = max(y1, y) }
    for (mk in marks) when (mk) {
        is Figure -> { see(mk.x, mk.y); see(mk.x + mk.w, mk.y + mk.h) }
        is Stroke -> { val q = mk.drawn; for (i in 0 until q.size / 2) see(q[i * 2], q[i * 2 + 1]) }
        is Words -> if (mk.turned) {
            val w = mk.lines.maxOf { m.width(it, mk.size, mk.bold) }
            see(mk.x - mk.lineH / 2, mk.y - w / 2); see(mk.x + mk.lineH / 2, mk.y + w / 2)
        } else for ((i, l) in mk.lines.withIndex()) {
            val w = m.width(l, mk.size, mk.bold)
            val lx = if (mk.left) mk.x else mk.x - w / 2
            see(lx, mk.y + i * mk.lineH); see(lx + w, mk.y + (i + 1) * mk.lineH)
        }
        is Poly -> for (i in 0 until mk.points.size / 2) see(mk.points[i * 2], mk.points[i * 2 + 1])
        is Sector -> { see(mk.cx - mk.r, mk.cy - mk.r); see(mk.cx + mk.r, mk.cy + mk.r) }
    }
    if (x0 > x1) return Scene(em * 2, em * 2, emptyList(), em)
    val pad = em * 0.6f
    val dx = pad - x0; val dy = pad - y0
    return Scene(x1 - x0 + pad * 2, y1 - y0 + pad * 2, marks.map { shift(it, dx, dy) }, em)
}

/** [mk] moved by ([dx], [dy]). */
internal fun shift(mk: Mark, dx: Float, dy: Float): Mark = when (mk) {
    is Figure -> Figure(mk.shape, mk.x + dx, mk.y + dy, mk.w, mk.h, mk.fill, mk.stroke, mk.width, mk.dashed)
    is Stroke -> Stroke(FloatArray(mk.points.size) { i -> mk.points[i] + if (i % 2 == 0) dx else dy }, mk.curved, mk.paint, mk.width, mk.dashed, mk.head, mk.tail, mk.connector)
    is Words -> Words(mk.lines, mk.x + dx, mk.y + dy, mk.size, mk.paint, mk.bold, mk.italic, mk.left, mk.turned)
    is Poly -> Poly(FloatArray(mk.points.size) { i -> mk.points[i] + if (i % 2 == 0) dx else dy }, mk.fill, mk.stroke, mk.width, mk.dashed)
    is Sector -> Sector(mk.cx + dx, mk.cy + dy, mk.r, mk.start, mk.sweep, mk.fill, mk.stroke, mk.width)
}

/** A title over [s], from its left, after a bar of the main colour. */
internal fun titled(s: Scene, title: String, m: Metrics, gap: Float = 1.1f): Scene {
    if (title.isBlank() && s.aside.isEmpty()) return s
    val size = s.em * 1.35f
    val pad = s.em * 0.6f
    val h = size * LINE + s.em * gap
    val bar = s.em * 0.22f
    val tw = if (title.isBlank()) 0f else m.width(title, size, true)
    // (Its aside, at the right of the row, its middle on the title's.)
    val side = if (s.aside.isEmpty()) null else normalized(s.aside, s.em, m)
    val sideW = side?.let { it.w - pad * 2 } ?: 0f
    val w = max(s.w, pad + bar + s.em * 0.6f + tw + s.em * 2f + sideW + pad)
    val head = ArrayList<Mark>()
    if (title.isNotBlank()) {
        head.add(Figure(Shape.ROUND, pad, pad + size * 0.12f, bar, size * 1.05f, Paint(Ink.C0), Paint(Ink.C0), 0f))
        head.add(Words(listOf(title), pad + bar + s.em * 0.6f, pad - size * 0.05f, size, Paint(Ink.TEXT), bold = true, left = true))
    }
    if (side != null) head.addAll(side.marks.map { shift(it, w - pad - sideW - pad, pad + size * LINE / 2 - side.h / 2) })
    return Scene(w, s.h + h, head + s.moved(0f, h), s.em)
}

/** Nothing to draw: a word saying so. */
internal fun emptyScene(em: Float) = Scene(em * 4, em * 2, listOf(Words(listOf("(empty)"), em * 2, em * 0.35f, em, Paint(Ink.SOFT))), em)
