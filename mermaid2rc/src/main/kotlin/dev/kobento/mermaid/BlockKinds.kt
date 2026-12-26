package dev.kobento.mermaid

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// Mind maps, block diagrams and packet diagrams: trees and grids.

// ── Mind maps ──

class Mindmap : Diagram() {
    class Item(val text: String, val shape: Shape?, val children: MutableList<Item> = ArrayList())
    var root: Item? = null
}

internal class MindmapReader(lines: List<String>, first: Int) : Reader(lines, first) {
    private fun item(t: String): Mindmap.Item {
        // id[text] (rounded) ((circle)) ))bang(( )cloud( {{hexagon}}, or plain words.
        val forms = listOf(
            Triple("((", "))", Shape.CIRCLE), Triple("))", "((", Shape.CIRCLE), Triple(")", "(", Shape.ROUND), Triple("{{", "}}", Shape.HEXAGON),
            Triple("[", "]", Shape.RECT), Triple("(", ")", Shape.ROUND),
        )
        for ((open, close, shape) in forms) {
            val i = t.indexOf(open)
            if (i < 0 || !t.endsWith(close) || i + open.length > t.length - close.length) continue
            val id = t.substring(0, i)
            if (id.isNotEmpty() && !Regex("""[\w-]+""").matches(id)) continue
            return Mindmap.Item(Mermaid.label(t.substring(i + open.length, t.length - close.length)), shape)
        }
        return Mindmap.Item(Mermaid.label(t), null)
    }

    override fun read(): Parsed {
        val d = Mindmap()
        val tree = indentTree(this, Limits.NODES)
        fun build(n: Indented): Mindmap.Item? {
            if (n.text.startsWith("::icon(") || n.text.startsWith(":::")) return null
            val me = item(n.text)
            for (c in n.children) build(c)?.let { child -> me.children.add(child) }
            return me
        }
        val roots = tree.mapNotNull { build(it) }
        if (roots.size > 1) { no = tree[1].line; err("a mind map has one root") }
        d.root = roots.firstOrNull()
        if (errors.isEmpty() && d.root == null) err("no root")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }
}

internal fun layoutMindmap(d: Mindmap, em: Float, m: Metrics): Scene {
    val root = d.root!!
    val marks = ArrayList<Mark>()
    val gapX = em * 2.6f
    val gapY = em * 0.5f
    class Placed(val item: Mindmap.Item, val lines: List<String>, val w: Float, val h: Float, val depth: Int) {
        var x = 0f; var y = 0f; var span = 0f
        val kids = ArrayList<Placed>()
    }
    fun size(it: Mindmap.Item, depth: Int): Placed {
        val s = if (depth == 0) em * 1.1f else if (depth == 1) em else em * 0.88f
        val ls = wrap(it.text, s, em * 11f, m, depth <= 1)
        var w = widest(ls, s, m, depth <= 1) + em * 1.4f
        var h = ls.size * s * LINE + em * 0.8f
        if (it.shape == Shape.CIRCLE || (depth == 0 && it.shape == null)) { val dd = max(w, h); w = dd; h = dd }
        val p = Placed(it, ls, w, h, depth)
        for (c in it.children) p.kids.add(size(c, depth + 1))
        return p
    }
    val top = size(root, 0)
    // (Each subtree as tall as its children together, or itself.)
    fun span(p: Placed): Float { p.span = max(p.h, p.kids.sumOf { span(it).toDouble() }.toFloat() + gapY * (p.kids.size - 1).coerceAtLeast(0)); return p.span }
    // The root's children: half to the right, half to the left, the halves about as tall.
    val right = ArrayList<Placed>(); val left = ArrayList<Placed>()
    var rh = 0f; var lh = 0f
    for (k in top.kids) { val s = span(k); if (rh <= lh) { right.add(k); rh += s + gapY } else { left.add(k); lh += s + gapY } }
    fun place(p: Placed, x: Float, yTop: Float, dir: Int) {
        p.x = x; p.y = yTop + p.span / 2
        var y = yTop + (p.span - (p.kids.sumOf { it.span.toDouble() }.toFloat() + gapY * (p.kids.size - 1).coerceAtLeast(0))) / 2
        for (k in p.kids) {
            place(k, x + dir * (p.w / 2 + gapX + k.w / 2), y, dir)
            y += k.span + gapY
        }
    }
    fun side(list: List<Placed>, dir: Int) {
        val total = list.sumOf { it.span.toDouble() }.toFloat() + gapY * (list.size - 1).coerceAtLeast(0)
        var y = -total / 2
        for (k in list) { place(k, dir * (top.w / 2 + gapX + k.w / 2), y, dir); y += k.span + gapY }
    }
    side(right, 1); side(left, -1)
    top.x = 0f; top.y = 0f
    val branch = HashMap<Placed, Int>()
    for ((i, k) in top.kids.withIndex()) { fun tag(p: Placed) { branch[p] = i; p.kids.forEach { tag(it) } }; tag(k) }
    val edges = ArrayList<Mark>(); val nodes = ArrayList<Mark>()
    fun draw(p: Placed) {
        val c = branch[p]
        for (k in p.kids) {
            val dir = if (k.x > p.x) 1 else -1
            val sx = p.x + dir * p.w / 2; val ex = k.x - dir * k.w / 2
            val mx = (sx + ex) / 2
            edges.add(Stroke(floatArrayOf(sx, p.y, mx, p.y, mx, k.y, ex, k.y), true, Paint(Ink.series(branch[k]!!)), max(em * 0.08f, em * (0.3f - 0.07f * k.depth)), false, Head.NONE, Head.NONE))
            draw(k)
        }
        val s = if (p.depth == 0) em * 1.1f else if (p.depth == 1) em else em * 0.88f
        val fill = when { c == null -> Paint(Ink.NODE); p.depth == 1 -> Paint(Ink.series(c)); else -> Paint(Ink.series(c), alpha = 0.3f) }
        val shape = p.item.shape ?: if (p.depth == 0) Shape.CIRCLE else Shape.ROUND
        nodes.add(Figure(shape, p.x - p.w / 2, p.y - p.h / 2, p.w, p.h, fill, if (c == null) Paint(Ink.NODE_LINE) else Paint(Ink.series(c)), em * 0.07f))
        nodes.add(Words(p.lines, p.x, p.y - p.lines.size * s * LINE / 2, s, Paint(if (p.depth == 1) Ink.ON_C else Ink.TEXT), bold = p.depth <= 1))
    }
    draw(top)
    marks.addAll(edges); marks.addAll(nodes)
    return normalized(marks, em, m)
}

// ── Block diagrams ──

class BlockDiagram : Diagram() {
    class Block(val id: String, var label: String, var shape: Shape, val span: Int, val space: Boolean, val children: MutableList<Block> = ArrayList(), var columns: Int = -1) {
        var style = Style()
        val container get() = children.isNotEmpty() || columns > 0
    }
    val root = Block("", "", Shape.RECT, 1, false)
    val edges = ArrayList<Edge>()
}

internal class BlockReader(lines: List<String>, first: Int) : Reader(lines, first) {
    private val all = HashMap<String, BlockDiagram.Block>()
    private var count = 0

    private fun shaped(s: String): Pair<Shape, String>? {
        // (Block arrows <["Label"]>(right): drawn as a hexagon.)
        Regex("""^<\["?(.*?)"?]>\(\w+\)$""").matchEntire(s)?.let { return Shape.HEXAGON to it.groupValues[1] }
        for ((open, close, shape) in SHAPES) if (s.startsWith(open) && s.endsWith(close) && s.length >= open.length + close.length)
            return shape to s.substring(open.length, s.length - close.length)
        return null
    }

    override fun read(): Parsed {
        val d = BlockDiagram()
        val stack = arrayListOf(d.root)
        val classDefs = HashMap<String, Style>()
        val classes = ArrayList<Pair<String, String>>()
        for ((_, t) in body()) {
            when {
                t.startsWith("columns") -> { stack.last().columns = t.removePrefix("columns").trim().let { if (it == "auto") -1 else it.toIntOrNull()?.coerceIn(1, 40) ?: run { err("columns is a number"); -1 } }; continue }
                t == "end" -> { if (stack.size <= 1) err("“end” with no block open") else stack.removeAt(stack.size - 1); continue }
                t.startsWith("classDef ") -> { val p = t.removePrefix("classDef").trim().split(Regex("""\s+"""), limit = 2); if (p.size == 2) classDefs[p[0]] = Mermaid.style(p[1]); continue }
                t.startsWith("class ") -> { val p = t.removePrefix("class").trim().split(Regex("""\s+""")); if (p.size == 2) for (id in p[0].split(',')) classes.add(id to p[1]); continue }
                t.startsWith("style ") -> { val p = t.removePrefix("style").trim().split(Regex("""\s+"""), limit = 2); if (p.size == 2) all[p[0]]?.let { it.style = it.style.over(Mermaid.style(p[1])) }; continue }
                t.startsWith("block") && (t == "block" || t.startsWith("block:")) -> {
                    val p = t.removePrefix("block").removePrefix(":").split(':')
                    val id = p.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "block${count}"
                    val b = BlockDiagram.Block(id, "", Shape.RECT, p.getOrNull(1)?.toIntOrNull() ?: 1, false)
                    if (!add(stack.last(), b)) break
                    stack.add(b)
                    continue
                }
            }
            items(t, stack.last(), d)
        }
        for ((id, c) in classes) all[id]?.let { b -> classDefs[c]?.let { b.style = b.style.over(it) } }
        if (stack.size > 1) err("a block is not closed: an “end” is missing")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }

    private fun add(parent: BlockDiagram.Block, b: BlockDiagram.Block): Boolean {
        if (++count > Limits.NODES) { err("too many blocks (more than ${Limits.NODES})"); return false }
        parent.children.add(b)
        if (!b.space) all[b.id] = b
        return true
    }

    /** A line of blocks and edges: a b:2 c["Text"] space:2 a --> b. */
    private fun items(t: String, parent: BlockDiagram.Block, d: BlockDiagram) {
        val tokens = Regex("""("[^"]*"|\S)+?(?:\["[^"]*"]|\[[^\]]*]|\(\([^)]*\)\)|\([^)]*\)|\{\{[^}]*}}|\{[^}]*}|<\[[^\]]*]>\(\w+\))?(?::\d+)?(?=\s|$)|-->|---|-\.->|==>""")
        val parts = tokens.findAll(t).map { it.value }.toList()
        var i = 0
        var last: String? = null
        while (i < parts.size) {
            val p = parts[i]
            if (p == "-->" || p == "---" || p == "-.->" || p == "==>" || p.startsWith("--")) {
                // An edge: from the block before to the one after (a label between bars, or -- text --> : left).
                val to = parts.getOrNull(i + 1) ?: run { err("an arrow points to nothing"); return }
                val target = block(to, parent) ?: return
                val from = last ?: run { err("an arrow from nothing"); return }
                if (d.edges.size >= Limits.EDGES) { err("too many edges"); return }
                d.edges.add(Edge(from, target, "", if (p.contains('.')) Line.DOTTED else Line.SOLID, if (p.endsWith(">")) Head.ARROW else Head.NONE, Head.NONE, 1, no))
                last = target
                i += 2
                continue
            }
            last = block(p, parent) ?: return
            i++
        }
    }

    /** A block written in a line: its id, its shape and label, its span; made if new. Its id. */
    private fun block(s: String, parent: BlockDiagram.Block): String? {
        var t = s
        var span = 1
        Regex(""":(\d+)$""").find(t)?.let { span = it.groupValues[1].toInt().coerceIn(1, 40); t = t.removeSuffix(it.value) }
        if (t == "space") { add(parent, BlockDiagram.Block("space${count}", "", Shape.RECT, span, true)); return "space" }
        val id = Regex("""^[\w.-]+""").find(t)?.value ?: run { err("not understood: “$s”"); return null }
        val rest = t.substring(id.length)
        all[id]?.let { b -> if (rest.isNotEmpty()) shaped(rest)?.let { b.shape = it.first; b.label = Mermaid.label(it.second) }; return id }
        val (shape, label) = if (rest.isEmpty()) Shape.RECT to id else shaped(rest)?.let { it.first to Mermaid.label(it.second) } ?: run { err("not understood: “$s”"); return null }
        if (!add(parent, BlockDiagram.Block(id, label, shape, span, false))) return null
        return id
    }

    companion object {
        val SHAPES = listOf(
            Triple("(((", ")))", Shape.CIRCLE), Triple("((", "))", Shape.CIRCLE), Triple("([", "])", Shape.STADIUM), Triple("[[", "]]", Shape.SUBROUTINE),
            Triple("[(", ")]", Shape.CYLINDER), Triple("{{", "}}", Shape.HEXAGON), Triple("[/", "/]", Shape.PARALLELOGRAM), Triple("[\\", "\\]", Shape.PARALLELOGRAM),
            Triple("[/", "\\]", Shape.PARALLELOGRAM), Triple("[\\", "/]", Shape.PARALLELOGRAM), Triple(">", "]", Shape.PARALLELOGRAM),
            Triple("(", ")", Shape.ROUND), Triple("[", "]", Shape.RECT), Triple("{", "}", Shape.DIAMOND),
        )
    }
}

internal fun layoutBlocks(d: BlockDiagram, em: Float, m: Metrics): Scene {
    val marks = ArrayList<Mark>()
    val boxes = HashMap<String, FloatArray>()
    val pad = em * 0.6f
    val gap = em * 0.8f
    /** A block's natural size (a container: from its grid). */
    fun natural(b: BlockDiagram.Block): Pair<Float, Float> {
        if (!b.container) {
            if (b.space) return em * 3f to em * 2.4f
            val ls = wrap(b.label, em, em * 12f, m)
            var w = widest(ls, em, m) + em * 1.8f; var h = ls.size * em * LINE + em * 1.1f
            if (b.shape == Shape.DIAMOND) { w *= 1.4f; h *= 1.5f }
            if (b.shape == Shape.CYLINDER) h += em * 0.8f
            if (b.shape == Shape.CIRCLE) { val dd = max(w, h); w = dd; h = dd }
            return w to h
        }
        val cols = if (b.columns > 0) b.columns else b.children.sumOf { it.span }.coerceAtLeast(1)
        // (A grid: every column as wide as the widest cell's share; rows as tall as their tallest.)
        val sizes = b.children.map { natural(it) }
        val colW = b.children.indices.maxOfOrNull { (sizes[it].first - gap * (b.children[it].span - 1)) / b.children[it].span } ?: em * 3f
        var row = 0; var at = 0; var rowH = 0f; var total = 0f
        for ((i, c) in b.children.withIndex()) {
            if (at + c.span > cols && at > 0) { total += rowH + gap; rowH = 0f; at = 0; row++ }
            rowH = max(rowH, sizes[i].second); at += c.span
        }
        total += rowH
        return (cols * colW + (cols - 1) * gap + (if (b === d.root) 0f else pad * 2)) to (total + if (b === d.root) 0f else pad * 2)
    }
    fun place(b: BlockDiagram.Block, x: Float, y: Float, w: Float, h: Float) {
        boxes[b.id] = floatArrayOf(x, y, w, h)
        if (!b.container) {
            if (b.space) return
            marks.add(Figure(b.shape, x, y, w, h, Paint(Ink.NODE, b.style.fill), Paint(Ink.NODE_LINE, b.style.stroke), em * 0.08f))
            val ls = wrap(b.label, em, w - em, m)
            val above = if (b.shape == Shape.CYLINDER) h * 0.24f else 0f
            marks.add(Words(ls, x + w / 2, y + above + (h - above - ls.size * em * LINE) / 2, em, Paint(Ink.TEXT, b.style.color)))
            return
        }
        val inner = if (b === d.root) 0f else pad
        if (b !== d.root) marks.add(Figure(Shape.RECT, x, y, w, h, Paint(Ink.GROUP, b.style.fill), Paint(Ink.GROUP_LINE, b.style.stroke), em * 0.06f))
        val cols = if (b.columns > 0) b.columns else b.children.sumOf { it.span }.coerceAtLeast(1)
        val colW = (w - inner * 2 - (cols - 1) * gap) / cols
        // Rows: their heights first.
        val rows = ArrayList<MutableList<BlockDiagram.Block>>()
        var at = 0
        for (c in b.children) { if (rows.isEmpty() || at + c.span > cols && at > 0) { rows.add(ArrayList()); at = 0 }; rows.last().add(c); at += c.span }
        val heights = rows.map { r -> r.maxOf { natural(it).second } }
        val extra = ((h - inner * 2 - heights.sum() - gap * (rows.size - 1)) / max(rows.size, 1)).coerceAtLeast(0f)
        var yy = y + inner
        for ((ri, r) in rows.withIndex()) {
            var c0 = 0
            for (c in r) {
                val cw = colW * c.span + gap * (c.span - 1)
                place(c, x + inner + c0 * (colW + gap), yy, cw, heights[ri] + extra)
                c0 += c.span
            }
            yy += heights[ri] + extra + gap
        }
    }
    val (w, h) = natural(d.root)
    place(d.root, 0f, 0f, w, h)
    // Edges: straight, from border to border.
    for (e in d.edges) {
        val a = boxes[e.from] ?: continue; val b = boxes[e.to] ?: continue
        val ax = a[0] + a[2] / 2; val ay = a[1] + a[3] / 2; val bx = b[0] + b[2] / 2; val by = b[1] + b[3] / 2
        fun border(r: FloatArray, cx: Float, cy: Float, dx: Float, dy: Float): Pair<Float, Float> {
            val k = min(if (abs(dx) > 1e-3f) r[2] / 2 / abs(dx) else Float.MAX_VALUE, if (abs(dy) > 1e-3f) r[3] / 2 / abs(dy) else Float.MAX_VALUE)
            return (cx + dx * k) to (cy + dy * k)
        }
        val (sx, sy) = border(a, ax, ay, bx - ax, by - ay)
        val (ex, ey) = border(b, bx, by, ax - bx, ay - by)
        marks.add(Stroke(floatArrayOf(sx, sy, ex, ey), false, Paint(Ink.EDGE), em * 0.08f, e.line == Line.DOTTED, e.head, Head.NONE))
    }
    return normalized(marks, em, m)
}

// ── Packets ──

class Packet : Diagram() {
    class Field(val from: Int, val to: Int, val label: String)
    val fields = ArrayList<Field>()
}

internal class PacketReader(lines: List<String>, first: Int) : Reader(lines, first) {
    override fun read(): Parsed {
        val d = Packet()
        var next = 0
        for ((_, t) in body()) {
            if (t.startsWith("title ")) { d.title = Mermaid.label(t.removePrefix("title").trim()); continue }
            if (t.startsWith("acc")) continue
            // 0-15: "Source Port" ; 16: "Flag" ; +8: "Next"
            val m = Regex("""^(?:(\d+)(?:-(\d+))?|\+(\d+))\s*:\s*"([^"]*)"$""").matchEntire(t) ?: run { err("a field is “0-15: \"Name\"”, “16: \"Bit\"” or “+8: \"Name\"”"); continue }
            val (a, b) = if (m.groupValues[3].isNotEmpty()) next to next + m.groupValues[3].toInt() - 1 else m.groupValues[1].toInt() to (m.groupValues[2].toIntOrNull() ?: m.groupValues[1].toInt())
            if (b < a) { err("a field ends before it begins"); continue }
            if (b > 65_535 || d.fields.size >= Limits.NODES) { err("too many bits or fields"); break }
            d.fields.add(Packet.Field(a, b, Mermaid.label(m.groupValues[4])))
            next = b + 1
        }
        if (errors.isEmpty() && d.fields.isEmpty()) err("no fields")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }
}

internal fun layoutPacket(d: Packet, em: Float, m: Metrics): Scene {
    val bits = 32
    val bw = em * 1.25f
    val rowH = em * 2.4f
    val marks = ArrayList<Mark>()
    for ((i, f) in d.fields.withIndex()) {
        // (A field over rows: a piece on each.)
        var a = f.from
        while (a <= f.to) {
            val row = a / bits
            val b = min(f.to, (row + 1) * bits - 1)
            val x = (a % bits) * bw; val y = row * (rowH + em * 0.9f) + em * 0.9f
            val w = (b - a + 1) * bw
            marks.add(Figure(Shape.RECT, x, y, w, rowH, Paint(Ink.series(i), alpha = 0.45f), Paint(Ink.NODE_LINE), em * 0.06f))
            val ls = wrap(f.label, em * 0.78f, w - em * 0.3f, m).take(2)
            marks.add(Words(ls, x + w / 2, y + (rowH - ls.size * em * 0.78f * LINE) / 2, em * 0.78f, Paint(Ink.TEXT)))
            marks.add(Words(listOf("$a"), x + em * 0.1f, y - em * 0.85f, em * 0.6f, Paint(Ink.SOFT), left = true))
            if (b > a) marks.add(Words(listOf("$b"), x + w - em * 0.1f - m.width("$b", em * 0.6f, false), y - em * 0.85f, em * 0.6f, Paint(Ink.SOFT), left = true))
            a = b + 1
        }
    }
    return normalized(marks, em, m)
}
