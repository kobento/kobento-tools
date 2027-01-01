package dev.kobento.mermaid

// The Mermaid this reads, as a typed diagram, with no drawing in it. Flowcharts and the kinds
// drawn as boxes and lines (state, class, entity-relationship, requirement, C4, architecture) are
// read into a Flowchart; the others into their own types (see Kinds.kt). Bounded: a source too long, too many nodes, edges, participants
// or messages, or groups too deep, is refused with an error, so that laying it out never hangs.

/** What is wrong with a source: its line (from 1, in the source given) and what. */
data class MermaidError(val line: Int, val message: String) {
    override fun toString() = "line $line: $message"
}

/** A diagram read, or why it could not be. */
class Parsed(val diagram: Diagram?, val errors: List<MermaidError>) {
    val ok get() = diagram != null && errors.isEmpty()
}

/** The limits a source is held to. */
object Limits {
    const val SOURCE = 40_000
    const val LINES = 2_000
    const val NODES = 250
    const val EDGES = 500
    const val PARTICIPANTS = 40
    const val MESSAGES = 400
    const val DEPTH = 12
    const val LABEL = 400
}

sealed class Diagram {
    /** Its title (from its front matter, or its own title line): drawn over it. */
    var title = ""
}

// ── Flowcharts ──

enum class Direction { TB, BT, LR, RL }
enum class Shape {
    RECT, ROUND, STADIUM, DIAMOND, CIRCLE, HEXAGON, SUBROUTINE, CYLINDER, PARALLELOGRAM,
    /** A state diagram's start (a dot), its end (a dot in a ring), a fork or a join (a bar). */
    START, STOP, FORK,
    /** A note (in the notes' colour), a document (a wavy foot), a person (C4: a head over a box). */
    NOTE, DOCUMENT, PERSON,
}
enum class Line { SOLID, DOTTED, THICK, INVISIBLE }
enum class Head {
    NONE, ARROW, CROSS, CIRCLE, OPEN,
    /** UML: inheritance (a hollow triangle), composition (a filled diamond), aggregation (a hollow one). */
    TRIANGLE, DIAMOND, DIAMOND_OPEN,
    /** Entity-relationship ends: exactly one, zero or one, one or more, zero or more. */
    ONE, ZERO_ONE, MANY, ZERO_MANY,
}

/** Colours a node or a group is given (ARGB; null: the theme's). */
data class Style(val fill: Int? = null, val stroke: Int? = null, val color: Int? = null, val strokeWidth: Float? = null) {
    fun over(o: Style) = Style(o.fill ?: fill, o.stroke ?: stroke, o.color ?: color, o.strokeWidth ?: strokeWidth)
}

class Node(val id: String, var label: String, var shape: Shape, val line: Int) {
    var style = Style()
    /** Its family of colour ([Hue]), when what it is says so (-1: from where it is in the graph). */
    var hue = -1
    /** Filled with its family's colour (else its light ground). */
    var solid = false
    /** Small words over its label (a stereotype: «interface», a C4 kind, a requirement's type). */
    var caption = ""
    /** Parts under its label, each a line across first (a class's fields and methods, an entity's attributes); a line's cells split by tabs are set in columns. */
    val sections = ArrayList<List<String>>()
    /** Its outline dashed. */
    var dashed = false
    val classes = ArrayList<String>()
    /** The group it is in (null: none), innermost. */
    var group: Group? = null
}

class Edge(val from: String, val to: String, val label: String, val line: Line, val head: Head, val tail: Head, val length: Int, val src: Int,
           /** Words at its start and at its end (a class diagram's multiplicities). */
           val startText: String = "", val endText: String = "") {
    /** Its colour and width (linkStyle). */
    var style = Style()
    /** The sides it leaves and comes into (an architecture diagram's L, R, T, B: "RL", "BT"; "" unsaid). */
    var sides = ""
}

class Group(val id: String, val title: String, val parent: Group?, val line: Int) {
    val nodes = ArrayList<String>()
    val groups = ArrayList<Group>()
    var style = Style()
    /** Its outline dashed (a C4 boundary). */
    var dashed = false
    val depth: Int get() = (parent?.depth ?: -1) + 1
}

/** What a graph is a diagram of: how its nodes are coloured and drawn follows from it. */
enum class GraphKind { FLOW, STATE, CLASS, ER, REQUIREMENT, C4, ARCHITECTURE }

class Flowchart(val direction: Direction) : Diagram() {
    val nodes = LinkedHashMap<String, Node>()
    val edges = ArrayList<Edge>()
    val groups = ArrayList<Group>()
    var kind = GraphKind.FLOW

    /** The same graph, going another way. */
    fun turned(d: Direction) = Flowchart(d).also { it.nodes.putAll(nodes); it.edges.addAll(edges); it.groups.addAll(groups); it.kind = kind; it.title = title }
}

// ── Sequence diagrams ──

class Participant(val id: String, var label: String, val actor: Boolean)

enum class Arrow { SOLID, DOTTED }

sealed class Step(val line: Int)
class Message(val from: String, val to: String, val text: String, val arrow: Arrow, val head: Head, line: Int, val tail: Head = Head.NONE) : Step(line)
/** A participant's activation begun ([on]) or ended. */
class Activation(val who: String, val on: Boolean, line: Int) : Step(line)
enum class Side { LEFT, RIGHT, OVER }
class Note(val side: Side, val over: List<String>, val text: String, line: Int) : Step(line)
/** A frame opened (loop, alt, opt, par, critical, break, rect), a part of one begun (else, and, option), or one closed. */
class FrameStart(val kind: String, val text: String, line: Int) : Step(line)
class FramePart(val kind: String, val text: String, line: Int) : Step(line)
class FrameEnd(line: Int) : Step(line)

/** Participants in a box: its title, its colour (null: the theme's). */
class SeqBox(val title: String, val color: Int?, val members: MutableList<String> = ArrayList())

class Sequence : Diagram() {
    val participants = LinkedHashMap<String, Participant>()
    val steps = ArrayList<Step>()
    val boxes = ArrayList<SeqBox>()
    var autonumber = false
}

object Mermaid {
    /** [source] (what is inside a ```mermaid block) read. */
    fun parse(source: String): Parsed {
        if (source.length > Limits.SOURCE) return Parsed(null, listOf(MermaidError(1, "too long: more than ${Limits.SOURCE} characters")))
        val raw = source.split('\n')
        if (raw.size > Limits.LINES) return Parsed(null, listOf(MermaidError(Limits.LINES + 1, "too long: more than ${Limits.LINES} lines")))
        // Front matter (--- … ---, before the diagram): its title kept, the rest left; its lines left blank (the numbers of the others kept).
        var lines = raw
        var title = ""
        val open = lines.indexOfFirst { it.isNotBlank() }
        if (open >= 0 && lines[open].trim() == "---") {
            val close = (open + 1 until lines.size).firstOrNull { lines[it].trim() == "---" }
                ?: return Parsed(null, listOf(MermaidError(open + 1, "front matter is not closed: a “---” is missing")))
            for (i in open + 1 until close) Regex("""^title:\s*(.*)$""").matchEntire(lines[i].trim())?.let { title = label(it.groupValues[1].trim().removeSurrounding("'")) }
            lines = lines.mapIndexed { i, l -> if (i in open..close) "" else l }
        }
        // The first line that says something says what it is.
        val first = lines.indexOfFirst { val t = it.trim(); t.isNotEmpty() && !t.startsWith("%%") }
        if (first < 0) return Parsed(null, listOf(MermaidError(1, "empty: no diagram")))
        val head = lines[first].trim()
        val word = head.split(Regex("""[\s:]+""")).first()
        val p = when (word) {
            "flowchart", "graph", "flowchart-elk" -> Flow(lines, first).read()
            "sequenceDiagram" -> Seq(lines, first).read()
            else -> Kinds.read(word, lines, first) ?: Parsed(null, listOf(MermaidError(first + 1, "“$word” is not a kind of diagram Mermaid draws (${Kinds.NAMES.joinToString(", ")})")))
        }
        if (title.isNotEmpty()) p.diagram?.let { if (it.title.isEmpty()) it.title = title }
        return p
    }

    /** A label as written: quotes taken off, <br> a new line, the entities Mermaid knows. */
    internal fun label(s: String): String {
        var t = s.trim()
        if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) t = t.substring(1, t.length - 1)
        if (t.length >= 2 && t.startsWith("`") && t.endsWith("`")) t = t.substring(1, t.length - 1)
        t = t.replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            .replace("#quot;", "\"").replace("#35;", "#").replace("#lt;", "<").replace("#gt;", ">").replace("#amp;", "&")
            .replace(Regex("""#(\d+);""")) { m -> m.groupValues[1].toIntOrNull()?.takeIf { it in 32..0x10FFFF }?.let { String(Character.toChars(it)) } ?: m.value }
            .replace("**", "").replace("__", "").replace(Regex("""(?<![\p{L}\p{N}])[*_]([^*_\n]+)[*_](?![\p{L}\p{N}])"""), "$1")
        return if (t.length > Limits.LABEL) t.take(Limits.LABEL - 1) + "…" else t
    }

    /** A colour as CSS writes it (#rgb, #rrggbb, #rrggbbaa, rgb(), rgba(), a few names); null if not one. */
    internal fun color(s: String): Int? {
        val t = s.trim().lowercase().removeSuffix("!important").trim()
        NAMED[t]?.let { return it }
        if (t.startsWith("#")) {
            val h = t.substring(1)
            if (!h.all { it in "0123456789abcdef" }) return null
            return when (h.length) {
                3 -> (0xFF shl 24) or h.map { "$it$it".toInt(16) }.let { (r, g, b) -> (r shl 16) or (g shl 8) or b }
                6 -> (0xFF000000.toInt()) or h.toInt(16)
                8 -> h.substring(0, 6).toInt(16) or (h.substring(6).toInt(16) shl 24)
                else -> null
            }
        }
        Regex("""rgba?\(([^)]*)\)""").matchEntire(t)?.let { m ->
            val p = m.groupValues[1].split(',').map { it.trim() }
            if (p.size < 3) return null
            val (r, g, b) = p.take(3).map { it.toIntOrNull()?.coerceIn(0, 255) ?: return null }
            val a = p.getOrNull(3)?.toFloatOrNull()?.let { (it.coerceIn(0f, 1f) * 255).toInt() } ?: 255
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        return null
    }

    private val NAMED = mapOf(
        "white" to 0xFFFFFFFF.toInt(), "black" to 0xFF000000.toInt(), "red" to 0xFFFF0000.toInt(), "green" to 0xFF008000.toInt(),
        "blue" to 0xFF0000FF.toInt(), "yellow" to 0xFFFFFF00.toInt(), "orange" to 0xFFFFA500.toInt(), "purple" to 0xFF800080.toInt(),
        "gray" to 0xFF808080.toInt(), "grey" to 0xFF808080.toInt(), "pink" to 0xFFFFC0CB.toInt(), "transparent" to 0,
        "lightblue" to 0xFFADD8E6.toInt(), "lightgreen" to 0xFF90EE90.toInt(), "lightgray" to 0xFFD3D3D3.toInt(), "lightgrey" to 0xFFD3D3D3.toInt(),
    )

    /** A style as classDef and style write it (fill:#f9f,stroke:#333,stroke-width:2px,color:#000); what is not understood, left. */
    internal fun style(s: String): Style {
        var st = Style()
        for (part in s.split(',', ';')) {
            val k = part.substringBefore(':').trim().lowercase()
            val v = part.substringAfter(':', "").trim()
            st = when (k) {
                "fill", "background", "background-color" -> st.copy(fill = color(v) ?: st.fill)
                "stroke", "border-color" -> st.copy(stroke = color(v) ?: st.stroke)
                "color" -> st.copy(color = color(v) ?: st.color)
                "stroke-width" -> st.copy(strokeWidth = v.removeSuffix("px").trim().toFloatOrNull()?.coerceIn(0f, 12f) ?: st.strokeWidth)
                else -> st
            }
        }
        return st
    }

    /** Statements of a line: split at semicolons not in quotes, brackets or a label between bars. */
    internal fun statements(line: String): List<String> {
        val out = ArrayList<String>()
        val b = StringBuilder()
        var quote = false
        var depth = 0
        var bar = false
        for (ch in line) {
            when {
                ch == '"' -> quote = !quote
                quote -> {}
                ch == '|' -> bar = !bar
                bar -> {}
                ch in "[({" -> depth++
                ch in "])}" -> depth = (depth - 1).coerceAtLeast(0)
                ch == ';' && depth == 0 -> { out.add(b.toString()); b.setLength(0); continue }
            }
            b.append(ch)
        }
        out.add(b.toString())
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    // ── A flowchart read ──

    private class Flow(val lines: List<String>, val first: Int) {
        val errors = ArrayList<MermaidError>()
        lateinit var f: Flowchart
        val classDefs = HashMap<String, Style>()
        /** linkStyle: the edges (by their number, as written; null: all) and their style. */
        val linkStyles = ArrayList<Pair<List<Int>?, Style>>()
        var groups = ArrayList<Group>()
        var no = 0

        fun err(msg: String) { if (errors.size < 20) errors.add(MermaidError(no, msg)) }

        fun read(): Parsed {
            no = first + 1
            val head = lines[first].trim().split(Regex("""\s+"""))
            val dir = when (head.getOrNull(1)?.uppercase()?.removeSuffix(";")) {
                null, "TB", "TD" -> Direction.TB
                "BT" -> Direction.BT
                "LR" -> Direction.LR
                "RL" -> Direction.RL
                else -> { err("unknown direction “${head[1]}” (TB, TD, BT, LR or RL)"); Direction.TB }
            }
            f = Flowchart(dir)
            // (Anything after the direction on the first line is a statement too.)
            val rest = lines[first].trim().split(Regex("""\s+"""), limit = 3).getOrNull(2)
            if (rest != null) for (s in statements(rest)) statement(s)
            for (i in first + 1 until lines.size) {
                no = i + 1
                val t = lines[i].trim()
                if (t.isEmpty() || t.startsWith("%%")) continue
                for (s in statements(t.substringBefore("%%").ifBlank { continue })) {
                    statement(s)
                    if (errors.size >= 20) break
                }
            }
            if (groups.isNotEmpty()) { no = groups.last().line; err("subgraph “${groups.last().title}” is not closed: an “end” is missing") }
            // Classes given to nodes: their styles, under what style says of each.
            for (n in f.nodes.values) {
                var st = Style()
                for (c in n.classes) classDefs[c]?.let { st = st.over(it) }
                n.style = st.over(n.style)
            }
            classDefs["default"]?.let { d -> for (n in f.nodes.values) n.style = d.over(n.style) }
            for ((which, st) in linkStyles) for ((i, e) in f.edges.withIndex()) if (which == null || i in which) e.style = e.style.over(st)
            return Parsed(if (errors.isEmpty()) f else null, errors)
        }

        fun statement(s: String) {
            val word = s.split(Regex("""\s+""")).first()
            when (word) {
                "subgraph" -> {
                    if (groups.size >= Limits.DEPTH) { err("subgraphs nested too deep (more than ${Limits.DEPTH})"); return }
                    val rest = s.removePrefix("subgraph").trim()
                    val m = Regex("""^([A-Za-z0-9_\-.]+)\s*\[(.*)]$""").matchEntire(rest)
                    val (id, title) = when {
                        m != null -> m.groupValues[1] to label(m.groupValues[2])
                        rest.isEmpty() -> "subgraph${f.groups.size + 1}" to ""
                        rest.startsWith("\"") -> "subgraph${f.groups.size + 1}" to label(rest)
                        else -> rest.split(Regex("""\s+""")).first().let { first -> (if (rest.contains(' ')) "subgraph${f.groups.size + 1}" else first) to label(rest) }
                    }
                    val g = Group(id, title, groups.lastOrNull(), no)
                    (groups.lastOrNull()?.groups ?: f.groups).add(g)
                    groups.add(g)
                }
                "end" -> if (groups.isEmpty()) err("“end” with no subgraph open") else groups.removeAt(groups.size - 1)
                "direction" -> {} // (A group's own direction: not followed.)
                "classDef" -> {
                    val p = s.removePrefix("classDef").trim().split(Regex("""\s+"""), limit = 2)
                    if (p.size < 2) { err("classDef needs a name and a style"); return }
                    val st = style(p[1])
                    for (name in p[0].split(',')) classDefs[name.trim()] = st
                }
                "class" -> {
                    val p = s.removePrefix("class").trim().split(Regex("""\s+"""))
                    if (p.size < 2) { err("class needs nodes and a class name"); return }
                    for (id in p[0].split(',')) node(id.trim())?.classes?.add(p[1])
                }
                "style" -> {
                    val p = s.removePrefix("style").trim().split(Regex("""\s+"""), limit = 2)
                    if (p.size < 2) { err("style needs a node and a style"); return }
                    val st = style(p[1])
                    val g = findGroup(f.groups, p[0])
                    if (g != null) g.style = g.style.over(st) else node(p[0])?.let { it.style = it.style.over(st) }
                }
                "linkStyle" -> {
                    val p = s.removePrefix("linkStyle").trim().split(Regex("""\s+"""), limit = 2)
                    if (p.size < 2) { err("linkStyle needs edges (their numbers, or default) and a style"); return }
                    val which = if (p[0] == "default") null else p[0].split(',').mapNotNull { it.trim().toIntOrNull() }
                    linkStyles.add(which to style(p[1]))
                }
                "click", "accTitle", "accDescr", "accTitle:", "accDescr:" -> {} // (Not drawn: left without failing.)
                else -> {
                    // (An edge's properties, by its id: e1@{ animate: true }. Not drawn.)
                    if (Regex("""^[\p{L}\p{N}_]+@\{[^}]*\}$""").matches(s) && !Regex("""\b(shape|label)\s*:""").containsMatchIn(s) && f.nodes[s.substringBefore('@')] == null) return
                    chain(s)
                }
            }
        }

        fun findGroup(gs: List<Group>, id: String): Group? {
            for (g in gs) { if (g.id == id) return g; findGroup(g.groups, id)?.let { return it } }
            return null
        }

        fun node(id: String, label: String? = null, shape: Shape? = null): Node? {
            val n = f.nodes[id] ?: run {
                if (f.nodes.size >= Limits.NODES) { err("too many nodes (more than ${Limits.NODES})"); return null }
                Node(id, id, Shape.RECT, no).also { f.nodes[id] = it }
            }
            if (label != null) n.label = label
            if (shape != null) n.shape = shape
            // (In the innermost group open where it is first named or given its shape.)
            val g = groups.lastOrNull()
            if (g != null && n.group == null) { n.group = g; g.nodes.add(id) }
            return n
        }

        /** Where a node's text ends, from [at] in [s] (after an id): its shape, its label, the index after; null if none. */
        fun shapeAt(s: String, at: Int): Triple<Shape, String, Int>? {
            for ((open, close, shape) in SHAPES) {
                if (!s.startsWith(open, at)) continue
                var i = at + open.length
                // A quoted label: to its closing quote, then the closer.
                val text: String
                if (i < s.length && s[i] == '"') {
                    val q = s.indexOf('"', i + 1)
                    if (q < 0) { err("a quote is not closed"); return null }
                    text = s.substring(i, q + 1)
                    i = q + 1
                    while (i < s.length && s[i] == ' ') i++
                    if (!s.startsWith(close, i)) continue
                    return Triple(shape, label(text), i + close.length)
                }
                val end = s.indexOf(close, i)
                if (end < 0) continue
                return Triple(shape, label(s.substring(i, end)), end + close.length)
            }
            return null
        }

        /** Nodes at [at]: one or several joined by &; each with its shape if given. The ids, and where they end. */
        fun nodesAt(s: String, start: Int): Pair<List<String>, Int>? {
            val ids = ArrayList<String>()
            var at = start
            while (true) {
                while (at < s.length && s[at] == ' ') at++
                val m = ID.find(s.substring(at)) ?: return if (ids.isEmpty()) null else ids to at
                if (m.range.first != 0) return if (ids.isEmpty()) null else ids to at
                val id = m.value
                at += id.length
                val sh = shapeAt(s, at)
                if (sh != null) { node(id, sh.second, sh.first) ?: return null; at = sh.third }
                else if (s.startsWith("@{", at)) {
                    // (Mermaid 11: A@{ shape: cyl, label: "Store" }.)
                    val close = s.indexOf('}', at)
                    if (close < 0) { err("“@{” is not closed"); return null }
                    val props = props(s.substring(at + 2, close))
                    node(id, props["label"]?.let { label(it) }, props["shape"]?.let { SHAPE_NAMES[it.lowercase()] ?: Shape.RECT }) ?: return null
                    at = close + 1
                } else node(id) ?: return null
                // A class given with it: A:::name.
                Regex("""^:::([A-Za-z0-9_\-]+)""").find(s.substring(at))?.let { c -> f.nodes[id]?.classes?.add(c.groupValues[1]); at += c.value.length }
                ids.add(id)
                while (at < s.length && s[at] == ' ') at++
                if (at < s.length && s[at] == '&') { at++; continue }
                return ids to at
            }
        }

        fun chain(s: String) {
            var (left, at) = nodesAt(s, 0) ?: run { err("not understood: “${s.take(60)}”"); return }
            while (true) {
                while (at < s.length && s[at] == ' ') at++
                if (at >= s.length) return
                var rest = s.substring(at)
                // (An edge's id before it, e1@-->: left.)
                Regex("""^[\p{L}\p{N}_]+@(?=[-=.~<xo])""").find(rest)?.let { at += it.value.length; rest = rest.substring(it.value.length) }
                val link = TEXT_LINK.find(rest)?.takeIf { it.range.first == 0 }?.let { m ->
                    Link(m.value.length, label(m.groupValues[3]), m.groupValues[2] + m.groupValues[4], m.groupValues[1], m.groupValues[5], (m.groupValues[4].count { it == '-' || it == '=' } - 1).coerceIn(1, 6))
                } ?: LINK.find(rest)?.takeIf { it.range.first == 0 }?.let { m ->
                    var n = m.value.length
                    var text = ""
                    // A label between bars after it: -->|text|.
                    val after = rest.substring(n).trimStart()
                    if (after.startsWith("|")) {
                        val close = after.indexOf('|', 1)
                        if (close < 0) { err("a label between bars is not closed"); return }
                        text = label(after.substring(1, close))
                        n = rest.length - after.length + close + 1
                    }
                    val body = m.groupValues[2]
                    Link(n, text, body, m.groupValues[1], m.groupValues[3], (if ('.' in body) body.count { it == '.' } else body.length - 1).coerceIn(1, 6))
                } ?: run { err("not understood after “${s.substring(0, at).trim().takeLast(30)}”: “${rest.take(40)}”"); return }
                at += link.length
                val (right, end) = nodesAt(s, at) ?: run { err("an arrow points to nothing: “${s.take(60)}”"); return }
                for (a in left) for (b in right) {
                    if (f.edges.size >= Limits.EDGES) { err("too many edges (more than ${Limits.EDGES})"); return }
                    val body = link.body
                    val kind = when {
                        body.startsWith("~") -> Line.INVISIBLE
                        '=' in body -> Line.THICK
                        '.' in body -> Line.DOTTED
                        else -> Line.SOLID
                    }
                    f.edges.add(Edge(a, b, link.text, kind, headOf(link.head), headOf(link.tail), link.len, no))
                }
                left = right
                at = end
            }
        }

        /** key: value, … (values quoted or not). */
        fun props(s: String): Map<String, String> {
            val out = HashMap<String, String>()
            for (m in Regex("""([A-Za-z]+)\s*:\s*("[^"]*"|[^,]*)""").findAll(s)) out[m.groupValues[1].lowercase()] = m.groupValues[2].trim().removeSurrounding("\"")
            return out
        }

        fun headOf(c: String) = when (c) { ">", "<" -> Head.ARROW; "x" -> Head.CROSS; "o" -> Head.CIRCLE; else -> Head.NONE }

        class Link(val length: Int, val text: String, val body: String, val tail: String, val head: String, val len: Int)

        companion object {
            /** Node shapes: opener, closer, shape (the longest openers first). */
            val SHAPES = listOf(
                Triple("(((", ")))", Shape.CIRCLE), Triple("((", "))", Shape.CIRCLE), Triple("([", "])", Shape.STADIUM),
                Triple("[[", "]]", Shape.SUBROUTINE), Triple("[(", ")]", Shape.CYLINDER), Triple("{{", "}}", Shape.HEXAGON),
                Triple("[/", "/]", Shape.PARALLELOGRAM), Triple("[\\", "\\]", Shape.PARALLELOGRAM), Triple("[/", "\\]", Shape.PARALLELOGRAM),
                Triple("[\\", "/]", Shape.PARALLELOGRAM), Triple("(", ")", Shape.ROUND), Triple("[", "]", Shape.RECT),
                Triple("{", "}", Shape.DIAMOND), Triple(">", "]", Shape.PARALLELOGRAM),
            )
            /** The shapes Mermaid 11 names (A@{ shape: … }): as near as drawn here. */
            val SHAPE_NAMES = mapOf(
                "rect" to Shape.RECT, "rectangle" to Shape.RECT, "proc" to Shape.RECT, "process" to Shape.RECT, "card" to Shape.RECT, "notch-rect" to Shape.RECT,
                "rounded" to Shape.ROUND, "event" to Shape.ROUND, "stadium" to Shape.STADIUM, "pill" to Shape.STADIUM, "terminal" to Shape.STADIUM,
                "fr-rect" to Shape.SUBROUTINE, "subproc" to Shape.SUBROUTINE, "subroutine" to Shape.SUBROUTINE, "subprocess" to Shape.SUBROUTINE, "framed-rectangle" to Shape.SUBROUTINE,
                "cyl" to Shape.CYLINDER, "cylinder" to Shape.CYLINDER, "database" to Shape.CYLINDER, "db" to Shape.CYLINDER, "das" to Shape.CYLINDER, "h-cyl" to Shape.CYLINDER, "lin-cyl" to Shape.CYLINDER, "disk" to Shape.CYLINDER,
                "circle" to Shape.CIRCLE, "circ" to Shape.CIRCLE, "dbl-circ" to Shape.CIRCLE, "double-circle" to Shape.CIRCLE,
                "sm-circ" to Shape.START, "start" to Shape.START, "small-circle" to Shape.START, "f-circ" to Shape.START, "junction" to Shape.START,
                "fr-circ" to Shape.STOP, "stop" to Shape.STOP, "framed-circle" to Shape.STOP,
                "diam" to Shape.DIAMOND, "diamond" to Shape.DIAMOND, "decision" to Shape.DIAMOND, "question" to Shape.DIAMOND,
                "hex" to Shape.HEXAGON, "hexagon" to Shape.HEXAGON, "prepare" to Shape.HEXAGON,
                "lean-r" to Shape.PARALLELOGRAM, "lean-l" to Shape.PARALLELOGRAM, "in-out" to Shape.PARALLELOGRAM, "out-in" to Shape.PARALLELOGRAM,
                "trap-b" to Shape.PARALLELOGRAM, "trap-t" to Shape.PARALLELOGRAM, "priority" to Shape.PARALLELOGRAM, "manual" to Shape.PARALLELOGRAM,
                "doc" to Shape.DOCUMENT, "document" to Shape.DOCUMENT, "docs" to Shape.DOCUMENT, "documents" to Shape.DOCUMENT, "st-doc" to Shape.DOCUMENT, "lin-doc" to Shape.DOCUMENT, "tag-doc" to Shape.DOCUMENT,
                "fork" to Shape.FORK, "join" to Shape.FORK, "hourglass" to Shape.FORK, "collate" to Shape.FORK,
                "comment" to Shape.NOTE, "brace" to Shape.NOTE, "brace-l" to Shape.NOTE, "brace-r" to Shape.NOTE, "braces" to Shape.NOTE, "flag" to Shape.NOTE, "paper-tape" to Shape.NOTE,
            )
            /** An id: letters, digits, _ ; - and . within it, not where an arrow begins. */
            val ID = Regex("""[\p{L}\p{N}_]+(?:[.\-](?![-.=>])[\p{L}\p{N}_]+)*""")
            /** A link: --> --- -.-> ==> --x --o <--> ~~~ (and longer). Groups: tail, body, head. */
            val LINK = Regex("""([<xo]?)(-{2,}|={2,}|-\.+-|~{3,})([>xo]?)(?=[\s|\p{L}\p{N}_"])""")
            /** A link with its text inside: -- text -->, -. text .->, == text ==>. Groups: tail, open, text, close, head. */
            val TEXT_LINK = Regex("""([<xo]?)(--|==|-\.)\s+([^|>]+?)\s+(-{2,}|={2,}|\.-+)([>xo]?)(?=[\s\p{L}\p{N}_"])""")
        }
    }

    // ── A sequence diagram read ──

    private class Seq(val lines: List<String>, val first: Int) {
        val errors = ArrayList<MermaidError>()
        val d = Sequence()
        val open = ArrayList<Pair<String, Int>>()
        var box: SeqBox? = null
        var no = 0

        fun err(msg: String) { if (errors.size < 20) errors.add(MermaidError(no, msg)) }

        fun who(id: String, label: String? = null, actor: Boolean = false): Boolean {
            val p = d.participants[id]
            if (p == null) {
                if (d.participants.size >= Limits.PARTICIPANTS) { err("too many participants (more than ${Limits.PARTICIPANTS})"); return false }
                d.participants[id] = Participant(id, label ?: id, actor)
                box?.members?.add(id)
            } else if (label != null) p.label = label
            return true
        }

        fun read(): Parsed {
            for (i in first + 1 until lines.size) {
                no = i + 1
                val t = lines[i].trim().substringBefore("%%").trim()
                if (t.isEmpty()) continue
                line(t)
                if (errors.size >= 20) break
            }
            if (open.isNotEmpty()) { no = open.last().second; err("“${open.last().first}” is not closed: an “end” is missing") }
            return Parsed(if (errors.isEmpty()) d else null, errors)
        }

        fun line(t: String) {
            val word = t.split(Regex("""\s+""")).first()
            when (word) {
                "participant", "actor" -> {
                    val rest = t.removePrefix(word).trim()
                    val m = Regex("""^(\S+?)\s+as\s+(.+)$""").matchEntire(rest)
                    if (m != null) who(m.groupValues[1], label(m.groupValues[2]), word == "actor") else if (rest.isNotEmpty()) who(rest, null, word == "actor") else err("$word needs a name")
                }
                "autonumber" -> d.autonumber = true
                "title" -> d.title = label(t.removePrefix("title").trim().removePrefix(":").trim())
                "activate", "deactivate" -> {
                    val id = t.removePrefix(word).trim()
                    if (id.isEmpty()) { err("$word needs a participant"); return }
                    if (who(id)) step(Activation(id, word == "activate", no))
                }
                "create" -> line(t.removePrefix("create").trim())
                "destroy", "links", "link", "properties", "details" -> {}
                "box" -> {
                    if (box != null) { err("a box in a box"); return }
                    val rest = t.removePrefix("box").trim()
                    // (Its colour first, if it says one: a name, #hex, rgb(…); transparent: none.)
                    val m = Regex("""^(rgba?\([^)]*\)|#[0-9a-fA-F]{3,8}|[A-Za-z]+)(?:\s+(.*))?$""").matchEntire(rest)
                    val c = m?.let { color(it.groupValues[1]) }
                    val b = if (c != null || m?.groupValues?.get(1)?.lowercase() == "transparent") SeqBox(label(m!!.groupValues[2]), c) else SeqBox(label(rest), null)
                    d.boxes.add(b)
                    box = b
                    open.add("box" to no)
                }
                "loop", "alt", "opt", "par", "critical", "break", "rect" -> {
                    if (open.size >= Limits.DEPTH) { err("frames nested too deep (more than ${Limits.DEPTH})"); return }
                    open.add(word to no)
                    step(FrameStart(word, label(t.removePrefix(word).trim()), no))
                }
                "else", "and", "option" -> {
                    if (open.isEmpty()) { err("“$word” outside a frame"); return }
                    step(FramePart(word, label(t.removePrefix(word).trim()), no))
                }
                "end" -> {
                    if (open.isEmpty()) { err("“end” with no frame open"); return }
                    val (kind, _) = open.removeAt(open.size - 1)
                    if (kind != "box") step(FrameEnd(no)) else box = null
                }
                else -> {
                    if (word.equals("note", true)) { note(t); return }
                    val m = MESSAGE.matchEntire(t) ?: run { err("not understood: “${t.take(60)}”"); return }
                    val from = m.groupValues[1].trim()
                    val arrow = m.groupValues[2]
                    val act = m.groupValues[3]
                    val to = m.groupValues[4].trim()
                    if (!who(from) || !who(to)) return
                    val head = when {
                        arrow.endsWith(">>") -> Head.ARROW
                        arrow.endsWith("x") -> Head.CROSS
                        arrow.endsWith(")") -> Head.OPEN
                        else -> Head.NONE
                    }
                    val both = arrow.startsWith("<<")
                    step(Message(from, to, label(m.groupValues[5]), if (arrow.trimStart('<').startsWith("--")) Arrow.DOTTED else Arrow.SOLID, head, no, if (both) Head.ARROW else Head.NONE))
                    // (A + after the arrow: the one it goes to is active from here; a -: the one it comes from no longer.)
                    if (act == "+") step(Activation(to, true, no)) else if (act == "-") step(Activation(from, false, no))
                }
            }
        }

        fun note(t: String) {
            val m = Regex("""^[Nn]ote\s+(left of|right of|over)\s+([^:]+):(.*)$""").matchEntire(t) ?: run { err("a note is “Note left of A: text”, “right of”, or “over A,B”"); return }
            val side = when (m.groupValues[1]) { "left of" -> Side.LEFT; "right of" -> Side.RIGHT; else -> Side.OVER }
            val over = m.groupValues[2].split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (over.isEmpty() || over.size > 2) { err("a note is over one or two participants"); return }
            for (p in over) if (!who(p)) return
            step(Note(side, over, label(m.groupValues[3]), no))
        }

        fun step(s: Step) {
            if (d.steps.size >= Limits.MESSAGES) { if (d.steps.size == Limits.MESSAGES) err("too many messages (more than ${Limits.MESSAGES})"); return }
            d.steps.add(s)
        }

        companion object {
            /** A message: from, arrow (->> -->> -> --> -x --x -) --)), to (with + or - for activation, not drawn), its text. */
            val MESSAGE = Regex("""^([^\s:<]+?)\s*(<<-->>|<<->>|-->>|->>|-->|->|--x|-x|--\)|-\))\s*([+\-]?)\s*([^\s:]+)\s*(?::(.*))?$""")
        }
    }
}
