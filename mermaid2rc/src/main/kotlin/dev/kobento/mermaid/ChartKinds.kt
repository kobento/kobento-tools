package dev.kobento.mermaid

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// Charts: pie, quadrant, XY (bars and lines), radar, sankey and treemap. Each is read into its own
// type, then laid out into a scene.

// ── Shared ──

/** Numbers for an axis from [lo] to [hi]: round ones, about [count] of them. */
internal fun ticks(lo: Double, hi: Double, count: Int = 5): List<Double> {
    if (!(hi > lo)) return listOf(lo)
    val raw = (hi - lo) / count
    val mag = 10.0.pow(floor(log10(raw)))
    val step = listOf(1.0, 2.0, 2.5, 5.0, 10.0).map { it * mag }.first { it >= raw }
    val out = ArrayList<Double>()
    var v = ceil(lo / step - 1e-9) * step
    while (v <= hi + step * 1e-6 && out.size < 50) { out.add(if (abs(v) < step * 1e-9) 0.0 else v); v += step }
    return out
}

/** A number as an axis shows it: no needless decimals. */
internal fun num(v: Double): String {
    if (abs(v - Math.rint(v)) < 1e-9 && abs(v) < 1e15) return Math.rint(v).toLong().toString()
    val s = "%.4f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.')
    return s
}

/** "quoted" or not: the text. */
internal fun unq(s: String) = s.trim().removeSurrounding("\"").removeSurrounding("'")

/** A tree written by indentation: each line's text, its line number and its children. */
internal class Indented(val text: String, val line: Int, val indent: Int) {
    val children = ArrayList<Indented>()
}

/** The lines of [r]'s body as a tree by their indentation (the roots: the least indented). */
internal fun indentTree(r: Reader, limit: Int): List<Indented> {
    val roots = ArrayList<Indented>()
    val stack = ArrayList<Indented>()
    var count = 0
    for (i in r.first + 1 until r.lines.size) {
        r.no = i + 1
        val raw = r.lines[i].substringBefore("%%")
        if (raw.isBlank()) continue
        if (++count > limit) { r.err("too many items (more than $limit)"); break }
        val indent = raw.length - raw.trimStart().length + raw.takeWhile { it == ' ' || it == '\t' }.count { it == '\t' } * 3
        val n = Indented(raw.trim(), i + 1, indent)
        while (stack.isNotEmpty() && stack.last().indent >= indent) stack.removeAt(stack.size - 1)
        if (stack.isEmpty()) roots.add(n) else stack.last().children.add(n)
        if (stack.size >= Limits.DEPTH) { r.err("nested too deep (more than ${Limits.DEPTH})"); break }
        stack.add(n)
    }
    return roots
}

private fun box(x: Float, y: Float, w: Float, h: Float, fill: Paint, stroke: Paint = fill, width: Float = 0f, shape: Shape = Shape.RECT) = Figure(shape, x, y, w, h, fill, stroke, width)
private fun line(vararg p: Float, paint: Paint, width: Float, dashed: Boolean = false) = Stroke(p, false, paint, width, dashed, Head.NONE, Head.NONE)

// ── Pie ──

class Pie : Diagram() {
    val slices = ArrayList<Pair<String, Double>>()
    var showData = false
}

internal class PieReader(lines: List<String>, first: Int) : Reader(lines, first) {
    override fun read(): Parsed {
        val d = Pie()
        d.showData = "showData" in lines[first]
        Regex("""title\s+(.*)$""").find(lines[first])?.let { d.title = Mermaid.label(it.groupValues[1]) }
        for ((_, t) in body()) {
            if (t.startsWith("title ")) { d.title = Mermaid.label(t.removePrefix("title").trim()); continue }
            if (t == "showData" || t.startsWith("acc")) { if (t == "showData") d.showData = true; continue }
            val m = Regex("""^"([^"]*)"\s*:\s*([0-9.eE+-]+)$""").matchEntire(t) ?: run { err("a slice is “\"Label\" : 42”"); continue }
            val v = m.groupValues[2].toDoubleOrNull() ?: run { err("not a number: “${m.groupValues[2]}”"); continue }
            if (v < 0) { err("a slice cannot be negative"); continue }
            if (d.slices.size >= Limits.NODES) { err("too many slices (more than ${Limits.NODES})"); break }
            d.slices.add(Mermaid.label(m.groupValues[1]) to v)
        }
        if (errors.isEmpty() && d.slices.isEmpty()) err("a pie with no slices")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }
}

internal fun layoutPie(d: Pie, em: Float, m: Metrics): Scene {
    val total = d.slices.sumOf { it.second }
    val r = em * 7f
    val cx = r + em * 0.5f; val cy = r + em * 0.5f
    val marks = ArrayList<Mark>()
    var a = -90f
    val labels = ArrayList<Mark>()
    for ((i, s) in d.slices.withIndex()) {
        val sweep = if (total > 0) (s.second / total * 360).toFloat() else 360f / d.slices.size
        marks.add(Sector(cx, cy, r, a, sweep, Paint(Ink.series(i)), Paint(Ink.BACK), em * 0.1f))
        val pct = if (total > 0) s.second / total * 100 else 0.0
        if (sweep >= 14f) {
            val mid = Math.toRadians((a + sweep / 2).toDouble())
            val t = "${num(Math.round(pct * 10) / 10.0)}%"
            labels.add(Words(listOf(t), cx + (r * 0.66f * cos(mid)).toFloat(), cy + (r * 0.66f * sin(mid)).toFloat() - em * 0.55f, em * 0.85f, Paint(Ink.ON_C), bold = true))
        }
        a += sweep
    }
    marks.addAll(labels)
    // The legend: a square of each colour, its label (and its value).
    var y = cy - d.slices.size * em * 1.5f / 2
    val lx = cx + r + em * 1.5f
    for ((i, s) in d.slices.withIndex()) {
        marks.add(box(lx, y + em * 0.2f, em * 0.9f, em * 0.9f, Paint(Ink.series(i))))
        marks.add(Words(listOf(s.first + if (d.showData) " [${num(s.second)}]" else ""), lx + em * 1.4f, y, em * 0.9f, Paint(Ink.TEXT), left = true))
        y += em * 1.5f
    }
    return normalized(marks, em, m)
}

// ── Quadrant ──

class Quadrant : Diagram() {
    var xLo = ""; var xHi = ""; var yLo = ""; var yHi = ""
    val quadrants = Array(4) { "" }
    class Point(val label: String, val x: Double, val y: Double, val color: Int?, val radius: Float?)
    val points = ArrayList<Point>()
}

internal class QuadrantReader(lines: List<String>, first: Int) : Reader(lines, first) {
    override fun read(): Parsed {
        val d = Quadrant()
        val styles = HashMap<String, Pair<Int?, Float?>>()
        fun axis(s: String): Pair<String, String> = s.split("-->").let { unq(it[0]) to unq(it.getOrElse(1) { "" }) }
        for ((_, t) in body()) {
            val w = t.substringBefore(' ')
            when {
                w == "title" -> d.title = Mermaid.label(t.removePrefix("title").trim())
                w == "x-axis" -> axis(t.removePrefix("x-axis")).let { d.xLo = it.first; d.xHi = it.second }
                w == "y-axis" -> axis(t.removePrefix("y-axis")).let { d.yLo = it.first; d.yHi = it.second }
                w.startsWith("quadrant-") -> w.removePrefix("quadrant-").toIntOrNull()?.takeIf { it in 1..4 }?.let { d.quadrants[it - 1] = Mermaid.label(t.substringAfter(' ').trim()) } ?: err("quadrant-1 to quadrant-4")
                w == "classDef" -> {
                    val p = t.removePrefix("classDef").trim().split(Regex("""\s+"""), limit = 2)
                    if (p.size == 2) styles[p[0]] = Regex("""color:\s*([^,]+)""").find(p[1])?.let { Mermaid.color(it.groupValues[1]) } to Regex("""radius:\s*([0-9.]+)""").find(p[1])?.groupValues?.get(1)?.toFloatOrNull()
                }
                w.startsWith("acc") -> {}
                else -> {
                    val m = Regex("""^(.+?)(?::::([\w-]+))?\s*:\s*\[\s*([0-9.]+)\s*,\s*([0-9.]+)\s*]\s*(.*)$""").matchEntire(t) ?: run { err("a point is “Name: [0.3, 0.6]”"); continue }
                    val x = m.groupValues[3].toDouble(); val y = m.groupValues[4].toDouble()
                    if (x !in 0.0..1.0 || y !in 0.0..1.0) { err("a point's place is from 0 to 1"); continue }
                    val st = styles[m.groupValues[2]]
                    val color = Regex("""color:\s*([^,]+)""").find(m.groupValues[5])?.let { Mermaid.color(it.groupValues[1]) } ?: st?.first
                    val radius = Regex("""radius:\s*([0-9.]+)""").find(m.groupValues[5])?.groupValues?.get(1)?.toFloatOrNull() ?: st?.second
                    if (d.points.size >= Limits.NODES) { err("too many points"); break }
                    d.points.add(Quadrant.Point(Mermaid.label(unq(m.groupValues[1])), x, y, color, radius))
                }
            }
        }
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }
}

internal fun layoutQuadrant(d: Quadrant, em: Float, m: Metrics, maxW: Float): Scene {
    val s = if (maxW > 0f) min(em * 22f, maxW - em * 4f).coerceAtLeast(em * 12f) else em * 22f
    val x0 = em * 2f; val y0 = 0f
    val h = s / 2
    val marks = ArrayList<Mark>()
    // Quadrants: 1 top right, 2 top left, 3 bottom left, 4 bottom right.
    val at = listOf(x0 + h to y0, x0 to y0, x0 to y0 + h, x0 + h to y0 + h)
    for (q in 0..3) {
        val (qx, qy) = at[q]
        marks.add(box(qx, qy, h, h, Paint(Ink.series(q), alpha = 0.28f)))
        if (d.quadrants[q].isNotEmpty()) marks.add(Words(wrap(d.quadrants[q], em * 0.9f, h - em, m, true), qx + h / 2, qy + em * 0.5f, em * 0.9f, Paint(Ink.TEXT), bold = true))
    }
    marks.add(line(x0 + h, y0, x0 + h, y0 + s, paint = Paint(Ink.BACK), width = em * 0.1f))
    marks.add(line(x0, y0 + h, x0 + s, y0 + h, paint = Paint(Ink.BACK), width = em * 0.1f))
    marks.add(box(x0, y0, s, s, Paint(Ink.BACK, 0), Paint(Ink.GRID), em * 0.06f))
    // Axes: low and high at each end.
    marks.add(Words(listOf(d.xLo), x0, y0 + s + em * 0.4f, em * 0.8f, Paint(Ink.SOFT), left = true))
    marks.add(Words(listOf(d.xHi), x0 + s - m.width(d.xHi, em * 0.8f, false), y0 + s + em * 0.4f, em * 0.8f, Paint(Ink.SOFT), left = true))
    if (d.yLo.isNotEmpty()) marks.add(Words(listOf(d.yLo), x0 - em * 0.4f - m.width(d.yLo, em * 0.8f, false), y0 + s - em, em * 0.8f, Paint(Ink.SOFT), left = true))
    if (d.yHi.isNotEmpty()) marks.add(Words(listOf(d.yHi), x0 - em * 0.4f - m.width(d.yHi, em * 0.8f, false), y0, em * 0.8f, Paint(Ink.SOFT), left = true))
    for (p in d.points) {
        val px = x0 + (p.x * s).toFloat(); val py = y0 + ((1 - p.y) * s).toFloat()
        val r = (p.radius?.let { it * em / 16f } ?: em * 0.35f)
        marks.add(Figure(Shape.CIRCLE, px - r, py - r, r * 2, r * 2, Paint(Ink.C0, p.color), Paint(Ink.EDGE), em * 0.05f))
        marks.add(Words(listOf(p.label), px, py + r + em * 0.1f, em * 0.78f, Paint(Ink.TEXT)))
    }
    return normalized(marks, em, m)
}

// ── XY charts ──

class XyChart : Diagram() {
    var horizontal = false
    var categories: List<String> = emptyList()
    var xTitle = ""; var yTitle = ""
    var xRange: Pair<Double, Double>? = null
    var yRange: Pair<Double, Double>? = null
    /** Each series: bars or a line, its values. */
    val series = ArrayList<Pair<Boolean, List<Double>>>()
}

internal class XyReader(lines: List<String>, first: Int) : Reader(lines, first) {
    private fun list(s: String): List<String> {
        val inner = s.substringAfter('[').substringBeforeLast(']')
        val out = ArrayList<String>(); val b = StringBuilder(); var q = false
        for (c in inner) { if (c == '"') { q = !q; continue }; if (c == ',' && !q) { out.add(b.toString().trim()); b.setLength(0) } else b.append(c) }
        if (b.isNotBlank()) out.add(b.toString().trim())
        return out
    }

    override fun read(): Parsed {
        val d = XyChart()
        d.horizontal = "horizontal" in lines[first]
        for ((_, t) in body()) {
            val w = t.substringBefore(' ')
            val rest = t.substringAfter(' ', "").trim()
            when (w) {
                "title" -> d.title = Mermaid.label(unq(rest))
                "x-axis", "y-axis" -> {
                    val title = Regex("""^"([^"]*)"""").find(rest)?.groupValues?.get(1) ?: rest.substringBefore('[').substringBefore(Regex("""-?[0-9.]+\s*-->""").find(rest)?.value ?: "\u0000").trim()
                    val range = Regex("""(-?[0-9.]+)\s*-->\s*(-?[0-9.]+)""").find(rest)?.let { it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }
                    if (w == "x-axis") {
                        d.xTitle = Mermaid.label(title)
                        if ('[' in rest) d.categories = list(rest).map { Mermaid.label(it) } else d.xRange = range
                    } else { d.yTitle = Mermaid.label(title); d.yRange = range }
                }
                "bar", "line" -> {
                    val vs = list(rest).map { it.toDoubleOrNull() ?: run { err("not a number: “$it”"); 0.0 } }
                    if (vs.size > Limits.MESSAGES) { err("too many values"); continue }
                    d.series.add((w == "bar") to vs)
                }
                else -> if (!w.startsWith("acc")) err("not understood: “${t.take(60)}”")
            }
        }
        if (errors.isEmpty() && d.series.isEmpty()) err("no bar or line to draw")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }
}

internal fun layoutXy(d: XyChart, em: Float, m: Metrics, maxW: Float): Scene {
    val n = d.series.maxOf { it.second.size }
    val cats = if (d.categories.isNotEmpty()) d.categories else (d.xRange?.let { (a, b) -> (0 until n).map { i -> num(a + (b - a) * i / max(n - 1, 1)) } } ?: (1..n).map { "$it" })
    val all = d.series.flatMap { it.second }
    val lo = d.yRange?.first ?: min(0.0, all.minOrNull() ?: 0.0)
    val hi = d.yRange?.second ?: (all.maxOrNull() ?: 1.0).let { if (it <= lo) lo + 1 else it * 1.05 }
    val ts = ticks(lo, hi)
    val small = em * 0.78f
    // (Along the values' axis: its length; across: one band per category.)
    val valueLen = if (d.horizontal) (if (maxW > 0f) min(maxW - em * 10f, em * 26f) else em * 26f).coerceAtLeast(em * 10f) else em * 13f
    val bandW = if (d.horizontal) em * 1.8f else max(em * 2.2f, ((if (maxW > 0f) min(maxW, em * 34f) else em * 30f) - em * 5f) / max(cats.size, 1))
    val catLen = bandW * cats.size
    val marks = ArrayList<Mark>()
    // A value's place along the values' axis, and a category's centre across.
    fun vAt(v: Double) = ((v - lo) / (hi - lo) * valueLen).toFloat()
    // (Drawn as if vertical, x across and y up; turned when horizontal.)
    fun pt(c: Float, v: Float): Pair<Float, Float> = if (d.horizontal) v to c else c to (valueLen - v)
    for (t in ts) {
        val (ax, ay) = pt(0f, vAt(t)); val (bx, by) = pt(catLen, vAt(t))
        marks.add(line(ax, ay, bx, by, paint = Paint(Ink.GRID), width = em * 0.05f))
        val s = num(t)
        if (d.horizontal) marks.add(Words(listOf(s), ax, catLen + em * 0.3f, small, Paint(Ink.SOFT)))
        else marks.add(Words(listOf(s), -em * 0.4f - m.width(s, small, false), ay - small * 0.65f, small, Paint(Ink.SOFT), left = true))
    }
    val bars = d.series.withIndex().filter { it.value.first }
    val slot = bandW * 0.7f / max(bars.size, 1)
    for ((si, s) in d.series.withIndex()) {
        val paint = Paint(Ink.series(si))
        if (s.first) {
            val k = bars.indexOfFirst { it.index == si }
            for ((i, v) in s.second.withIndex()) {
                val c0 = i * bandW + bandW * 0.15f + k * slot
                val v0 = vAt(max(lo, min(0.0, hi))); val v1 = vAt(v.coerceIn(lo, hi))
                val (x0, y0) = pt(c0, max(v0, v1)); val (x1, y1) = pt(c0 + slot * 0.92f, min(v0, v1))
                marks.add(box(min(x0, x1), min(y0, y1), abs(x1 - x0), abs(y1 - y0), paint))
            }
        } else {
            val p = s.second.withIndex().flatMap { (i, v) -> pt(i * bandW + bandW / 2, vAt(v.coerceIn(lo, hi))).toList() }.toFloatArray()
            marks.add(Stroke(p, false, paint, em * 0.14f, false, Head.NONE, Head.NONE))
            for (i in 0 until p.size / 2) marks.add(Figure(Shape.CIRCLE, p[i * 2] - em * 0.2f, p[i * 2 + 1] - em * 0.2f, em * 0.4f, em * 0.4f, paint, paint, 0f))
        }
    }
    // The categories' names under (or beside) their bands.
    for ((i, c) in cats.withIndex()) {
        val (x, y) = pt(i * bandW + bandW / 2, 0f)
        if (d.horizontal) marks.add(Words(listOf(c), x - em * 0.4f - m.width(c, small, false), y - small * 0.65f, small, Paint(Ink.SOFT), left = true))
        else marks.add(Words(wrap(c, small, bandW - em * 0.2f, m), x, y + em * 0.3f, small, Paint(Ink.SOFT)))
    }
    val (ox, oy) = pt(0f, 0f); val (ex, ey) = pt(catLen, 0f)
    marks.add(line(ox, oy, ex, ey, paint = Paint(Ink.EDGE), width = em * 0.07f))
    if (d.xTitle.isNotEmpty()) marks.add(if (d.horizontal) Words(listOf(d.xTitle), -em * 4f, -em * 1.6f, small, Paint(Ink.TEXT), bold = true, left = true) else Words(listOf(d.xTitle), catLen / 2, valueLen + em * 2.2f, small, Paint(Ink.TEXT), bold = true))
    if (d.yTitle.isNotEmpty()) marks.add(if (d.horizontal) Words(listOf(d.yTitle), valueLen / 2, catLen + em * 1.5f, small, Paint(Ink.TEXT), bold = true) else Words(listOf(d.yTitle), -em * 3f, -em * 1.6f, small, Paint(Ink.TEXT), bold = true, left = true))
    return normalized(marks, em, m)
}

// ── Radar ──

class Radar : Diagram() {
    val axes = ArrayList<Pair<String, String>>()
    /** Each curve: its name, its values by axis (in the axes' order). */
    val curves = ArrayList<Pair<String, List<Double>>>()
    var max: Double? = null
    var min = 0.0
    var circle = true
    var ticks = 5
    var legend = true
}

internal class RadarReader(lines: List<String>, first: Int) : Reader(lines, first) {
    /** id["Label"], id, … */
    private fun named(s: String): List<Pair<String, String>> = Regex("""([\w-]+)\s*(?:\["([^"]*)"])?""").findAll(s).map { it.groupValues[1] to Mermaid.label(it.groupValues[2].ifEmpty { it.groupValues[1] }) }.toList()

    override fun read(): Parsed {
        val d = Radar()
        for ((_, t) in body()) {
            val w = t.substringBefore(' ')
            val rest = t.substringAfter(' ', "").trim()
            when (w) {
                "title" -> d.title = Mermaid.label(rest)
                "axis" -> d.axes.addAll(named(rest))
                "curve" -> {
                    // curve a["A"]{1, 2, 3} or curve a{x: 1, y: 2}; several, comma-separated.
                    for (c in Regex("""([\w-]+)\s*(?:\["([^"]*)"])?\s*\{([^}]*)}""").findAll(rest)) {
                        val parts = c.groupValues[3].split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        val vals = if (parts.all { ':' in it }) {
                            val byAxis = parts.associate { it.substringBefore(':').trim() to (it.substringAfter(':').trim().toDoubleOrNull() ?: 0.0) }
                            d.axes.map { byAxis[it.first] ?: 0.0 }
                        } else parts.map { it.toDoubleOrNull() ?: run { err("not a number: “$it”"); 0.0 } }
                        d.curves.add(Mermaid.label(c.groupValues[2].ifEmpty { c.groupValues[1] }) to vals)
                    }
                }
                "max" -> d.max = rest.toDoubleOrNull()
                "min" -> d.min = rest.toDoubleOrNull() ?: 0.0
                "graticule" -> d.circle = rest != "polygon"
                "ticks" -> d.ticks = rest.toIntOrNull()?.coerceIn(1, 10) ?: 5
                "showLegend" -> d.legend = rest != "false"
                else -> if (!w.startsWith("acc")) err("not understood: “${t.take(60)}”")
            }
        }
        if (errors.isEmpty() && d.axes.size < 3) err("a radar needs three axes or more")
        if (d.axes.size > Limits.PARTICIPANTS) err("too many axes")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }
}

internal fun layoutRadar(d: Radar, em: Float, m: Metrics): Scene {
    val r = em * 8f
    val n = d.axes.size
    val hi = d.max ?: (d.curves.flatMap { it.second }.maxOrNull() ?: 1.0).let { if (it <= d.min) d.min + 1 else it }
    val marks = ArrayList<Mark>()
    fun at(i: Int, k: Float): Pair<Float, Float> { val a = -Math.PI / 2 + 2 * Math.PI * i / n; return (r * k * cos(a)).toFloat() to (r * k * sin(a)).toFloat() }
    for (t in 1..d.ticks) {
        val k = t / d.ticks.toFloat()
        if (d.circle) marks.add(Figure(Shape.CIRCLE, -r * k, -r * k, r * k * 2, r * k * 2, Paint(Ink.BACK, 0), Paint(Ink.GRID), em * 0.05f))
        else marks.add(Poly((0 until n).flatMap { at(it, k).toList() }.toFloatArray(), Paint(Ink.BACK, 0), Paint(Ink.GRID), em * 0.05f))
    }
    for (i in 0 until n) {
        val (x, y) = at(i, 1f)
        marks.add(line(0f, 0f, x, y, paint = Paint(Ink.GRID), width = em * 0.05f))
        val (lx, ly) = at(i, 1.12f)
        val text = d.axes[i].second
        val tw = m.width(text, em * 0.85f, false)
        marks.add(Words(listOf(text), lx - tw / 2 + (if (abs(lx) > em) (if (lx > 0) tw / 2 else -tw / 2) else 0f), ly - em * 0.55f, em * 0.85f, Paint(Ink.TEXT), left = true))
    }
    for ((ci, c) in d.curves.withIndex()) {
        val pts = (0 until n).flatMap { i -> at(i, ((c.second.getOrElse(i) { d.min } - d.min) / (hi - d.min)).toFloat().coerceIn(0f, 1f)).toList() }.toFloatArray()
        marks.add(Poly(pts, Paint(Ink.series(ci), alpha = 0.25f), Paint(Ink.series(ci)), em * 0.12f))
    }
    if (d.legend && d.curves.isNotEmpty()) {
        var y = -r
        for ((ci, c) in d.curves.withIndex()) {
            marks.add(box(r + em * 3f, y + em * 0.2f, em * 0.9f, em * 0.9f, Paint(Ink.series(ci))))
            marks.add(Words(listOf(c.first), r + em * 4.4f, y, em * 0.9f, Paint(Ink.TEXT), left = true))
            y += em * 1.5f
        }
    }
    return normalized(marks, em, m)
}

// ── Sankey ──

class Sankey : Diagram() {
    val flows = ArrayList<Triple<String, String, Double>>()
}

internal class SankeyReader(lines: List<String>, first: Int) : Reader(lines, first) {
    /** A line of CSV: commas outside quotes split it ("" a quote). */
    private fun csv(s: String): List<String> {
        val out = ArrayList<String>(); val b = StringBuilder(); var q = false; var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' && q && i + 1 < s.length && s[i + 1] == '"' -> { b.append('"'); i++ }
                c == '"' -> q = !q
                c == ',' && !q -> { out.add(b.toString().trim()); b.setLength(0) }
                else -> b.append(c)
            }
            i++
        }
        out.add(b.toString().trim())
        return out
    }

    override fun read(): Parsed {
        val d = Sankey()
        for ((_, t) in body()) {
            val p = csv(t)
            if (p.size != 3) { err("a flow is “source,target,value”"); continue }
            val v = p[2].toDoubleOrNull() ?: run { err("not a number: “${p[2]}”"); continue }
            if (v < 0) { err("a flow cannot be negative"); continue }
            if (d.flows.size >= Limits.EDGES) { err("too many flows (more than ${Limits.EDGES})"); break }
            d.flows.add(Triple(p[0], p[1], v))
        }
        if (errors.isEmpty() && d.flows.isEmpty()) err("no flows")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }
}

internal fun layoutSankey(d: Sankey, em: Float, m: Metrics, maxW: Float): Scene {
    val names = LinkedHashSet<String>()
    for ((a, b) in d.flows) { names.add(a); names.add(b) }
    val ins = HashMap<String, Double>(); val outs = HashMap<String, Double>()
    for ((a, b, v) in d.flows) { outs[a] = (outs[a] ?: 0.0) + v; ins[b] = (ins[b] ?: 0.0) + v }
    // Columns: each node after the deepest of those flowing to it (cycles: as met).
    val col = HashMap<String, Int>()
    for (n in names) col[n] = 0
    repeat(names.size) { for ((a, b) in d.flows) if (a != b && col[b]!! < col[a]!! + 1 && col[a]!! + 1 < names.size) col[b] = col[a]!! + 1 }
    // (Those that flow nowhere: in the last column.)
    val last = col.values.max()
    for (n in names) if ((outs[n] ?: 0.0) == 0.0) col[n] = last
    val value = names.associateWith { max(ins[it] ?: 0.0, outs[it] ?: 0.0) }
    val columns = (0..last).map { c -> names.filter { col[it] == c } }
    val height = em * 16f
    val gap = em * 0.8f
    val scale = columns.minOf { c -> if (c.isEmpty()) Double.MAX_VALUE else (height - gap * (c.size - 1)) / c.sumOf { value[it]!! }.coerceAtLeast(1e-9) }.toFloat()
    val labelW = names.maxOf { m.width(it, em * 0.85f, false) } + em
    val colW = em * 1.0f
    val span = ((if (maxW > 0f) max(maxW, em * 20f) else em * 36f) - labelW * 2) / max(last, 1)
    val x = HashMap<String, Float>(); val y = HashMap<String, Float>()
    for ((c, list) in columns.withIndex()) {
        var at = 0f
        for (n in list) { x[n] = c * span; y[n] = at; at += value[n]!!.toFloat() * scale + gap }
    }
    val marks = ArrayList<Mark>()
    val outAt = HashMap<String, Float>(); val inAt = HashMap<String, Float>()
    val color = names.withIndex().associate { it.value to Ink.series(it.index) }
    for ((a, b, v) in d.flows) {
        val h = v.toFloat() * scale
        val y0 = y[a]!! + (outAt[a] ?: 0f); outAt[a] = (outAt[a] ?: 0f) + h
        val y1 = y[b]!! + (inAt[b] ?: 0f); inAt[b] = (inAt[b] ?: 0f) + h
        val x0 = x[a]!! + colW; val x1 = x[b]!!
        val mid = (x0 + x1) / 2
        val top = flatten(floatArrayOf(x0, y0, mid, y0, mid, y1, x1, y1), true)
        val bottom = flatten(floatArrayOf(x1, y1 + h, mid, y1 + h, mid, y0 + h, x0, y0 + h), true)
        marks.add(Poly(top + bottom, Paint(color[a]!!, alpha = 0.4f), Paint(color[a]!!), 0f))
    }
    for (n in names) {
        val h = value[n]!!.toFloat() * scale
        marks.add(box(x[n]!!, y[n]!!, colW, max(h, em * 0.15f), Paint(color[n]!!)))
        val c = col[n]!!
        val tx = if (c == last && last > 0) x[n]!! - em * 0.4f - m.width(n, em * 0.85f, false) else x[n]!! + colW + em * 0.4f
        marks.add(Words(listOf(n), tx, y[n]!! + h / 2 - em * 0.55f, em * 0.85f, Paint(Ink.TEXT), left = true))
    }
    return normalized(marks, em, m)
}

// ── Treemap ──

class Treemap : Diagram() {
    class Item(val name: String, val value: Double?, val children: List<Item>) {
        val total: Double get() = value ?: children.sumOf { it.total }
    }
    val roots = ArrayList<Item>()
}

internal class TreemapReader(lines: List<String>, first: Int) : Reader(lines, first) {
    override fun read(): Parsed {
        val d = Treemap()
        fun item(n: Indented): Treemap.Item? {
            no = n.line
            val m = Regex("""^"([^"]*)"\s*(?::\s*([0-9.eE+-]+))?\s*(?::::[\w-]+)?$""").matchEntire(n.text) ?: run { err("an item is “\"Name\": 12” or a section “\"Name\"”"); return null }
            return Treemap.Item(Mermaid.label(m.groupValues[1]), m.groupValues[2].toDoubleOrNull(), n.children.mapNotNull { item(it) })
        }
        val tree = indentTree(this, Limits.NODES)
        for (n in tree) {
            if (n.text.startsWith("classDef") || n.text.startsWith("title") || n.text.startsWith("acc")) { if (n.text.startsWith("title")) d.title = Mermaid.label(n.text.removePrefix("title").trim()); continue }
            item(n)?.let { d.roots.add(it) }
        }
        if (errors.isEmpty() && d.roots.isEmpty()) err("no items")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }
}

internal fun layoutTreemap(d: Treemap, em: Float, m: Metrics, maxW: Float): Scene {
    val w = if (maxW > 0f) min(maxW, em * 34f) else em * 34f
    val h = em * 20f
    val marks = ArrayList<Mark>()
    val head = em * 1.5f
    /** [items] in the rectangle, split along its longer side in turn (slice and dice, by their totals). */
    fun place(items: List<Treemap.Item>, x: Float, y: Float, w: Float, h: Float, depth: Int, color: Int) {
        val total = items.sumOf { it.total }.coerceAtLeast(1e-9)
        var at = 0f
        val across = w >= h
        for ((i, it) in items.withIndex()) {
            val k = (it.total / total).toFloat()
            val (ix, iy, iw, ih) = if (across) listOf(x + at, y, w * k, h) else listOf(x, y + at, w, h * k)
            at += if (across) w * k else h * k
            val c = if (depth == 0) i else color
            if (it.children.isEmpty()) {
                marks.add(box(ix, iy, iw, ih, Paint(Ink.series(c), alpha = 0.55f + 0.15f * (depth % 3)), Paint(Ink.BACK), em * 0.08f))
                if (iw > em * 1.6f && ih > em * 1.6f) {
                    // (Smaller words in a narrow one.)
                    // (Words that fit: smaller in a narrow one, as small as its longest word needs, not less than half.)
                    val longest = it.name.split(' ').maxOf { w -> m.width(w, em * 0.8f, true) }
                    val ts = (em * 0.8f * ((iw - em * 0.4f) / longest).coerceAtMost(1f)).coerceAtLeast(em * 0.45f)
                    val ls = wrap(it.name, ts, iw - em * 0.3f, m, true).take(max(1, ((ih - em * 1.3f) / (ts * LINE)).toInt()))
                    marks.add(Words(ls, ix + iw / 2, iy + ih / 2 - (ls.size + 1) * ts * LINE / 2, ts, Paint(Ink.ON_C), bold = true))
                    marks.add(Words(listOf(num(it.total)), ix + iw / 2, iy + ih / 2 + (ls.size - 1) * ts * LINE / 2, ts * 0.94f, Paint(Ink.ON_C)))
                }
            } else {
                marks.add(box(ix, iy, iw, ih, Paint(Ink.series(c), alpha = 0.22f), Paint(Ink.BACK), em * 0.1f))
                if (iw > em * 3f) marks.add(Words(listOf(it.name), ix + em * 0.4f, iy + em * 0.25f, em * 0.85f, Paint(Ink.TEXT), bold = true, left = true))
                val pad = em * 0.25f
                place(it.children, ix + pad, iy + head, iw - pad * 2, (ih - head - pad).coerceAtLeast(em * 0.5f), depth + 1, c)
            }
        }
    }
    place(d.roots, 0f, 0f, w, h, 0, 0)
    return normalized(marks, em, m)
}
