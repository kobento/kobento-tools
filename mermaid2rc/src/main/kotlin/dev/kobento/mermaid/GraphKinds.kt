package dev.kobento.mermaid

// The kinds drawn as boxes and lines, read into a Flowchart (laid out and drawn as one): state
// diagrams, class diagrams, entity-relationship diagrams, requirement diagrams, C4 diagrams and
// architecture diagrams. Each reads its own syntax; what it does not draw (clicks, links, styles
// it has no use for) it leaves without failing.

/** What every reader shares: where it is, its errors, a flowchart being made, its limits. */
internal abstract class Reader(val lines: List<String>, val first: Int) {
    val errors = ArrayList<MermaidError>()
    var no = first + 1
    fun err(msg: String) { if (errors.size < 20) errors.add(MermaidError(no, msg)) }

    /** The lines after the first, each with its number (comments and blank lines left out). */
    fun body(): kotlin.sequences.Sequence<Pair<Int, String>> = sequence {
        for (i in first + 1 until lines.size) {
            no = i + 1
            val t = lines[i].substringBefore("%%").trim()
            if (t.isEmpty()) continue
            yield(i to t)
            if (errors.size >= 20) break
        }
    }

    /** The words after the kind on the first line. */
    val headRest: String get() = lines[first].trim().substringAfter(' ', "").trim()

    abstract fun read(): Parsed
}

/** A flowchart made by a reader: nodes and groups by id, within the limits. */
internal open class GraphReader(lines: List<String>, first: Int, dir: Direction) : Reader(lines, first) {
    var f = Flowchart(dir)
    val groupsById = HashMap<String, Group>()
    val open = ArrayList<Group>()
    val classDefs = HashMap<String, Style>()

    fun node(id: String, label: String? = null, shape: Shape? = null, group: Group? = open.lastOrNull()): Node? {
        val n = f.nodes[id] ?: run {
            if (f.nodes.size >= Limits.NODES) { err("too many nodes (more than ${Limits.NODES})"); return null }
            Node(id, id, Shape.RECT, no).also { f.nodes[id] = it }
        }
        if (label != null) n.label = label
        if (shape != null) n.shape = shape
        if (group != null && n.group == null) { n.group = group; group.nodes.add(id) }
        return n
    }

    fun edge(e: Edge) {
        if (f.edges.size >= Limits.EDGES) { err("too many edges (more than ${Limits.EDGES})"); return }
        f.edges.add(e)
    }

    fun group(id: String, title: String, parent: Group? = open.lastOrNull()): Group? {
        groupsById[id]?.let { return it }
        if ((parent?.depth ?: -1) + 1 >= Limits.DEPTH) { err("nested too deep (more than ${Limits.DEPTH})"); return null }
        val g = Group(id, title, parent, no)
        (parent?.groups ?: f.groups).add(g)
        groupsById[id] = g
        return g
    }

    fun direction(t: String): Boolean {
        if (!t.startsWith("direction ")) return false
        val d = when (t.removePrefix("direction").trim().uppercase()) { "LR" -> Direction.LR; "RL" -> Direction.RL; "BT" -> Direction.BT; else -> Direction.TB }
        // (Only the diagram's own: a group's is not followed.)
        if (open.isEmpty()) f = f.turned(d)
        return true
    }

    /** classDef, class, style, :::: what all of these kinds share. */
    fun styling(t: String): Boolean {
        val word = t.split(Regex("""\s+""")).first()
        when (word) {
            "classDef" -> {
                val p = t.removePrefix("classDef").trim().split(Regex("""\s+"""), limit = 2)
                if (p.size == 2) for (n in p[0].split(',')) classDefs[n.trim()] = Mermaid.style(p[1])
            }
            "class", "cssClass" -> {
                val p = t.removePrefix(word).trim().split(Regex("""\s+"""))
                if (p.size >= 2) for (id in p[0].removeSurrounding("\"").split(',')) f.nodes[id.trim()]?.classes?.add(p[1].removeSurrounding("\""))
                else return false
            }
            "style" -> {
                val p = t.removePrefix("style").trim().split(Regex("""\s+"""), limit = 2)
                if (p.size == 2) f.nodes[p[0]]?.let { it.style = it.style.over(Mermaid.style(p[1])) }
            }
            "click", "link", "callback", "accTitle", "accDescr", "accTitle:", "accDescr:" -> {}
            else -> return false
        }
        return true
    }

    fun finish(): Parsed {
        for (n in f.nodes.values) {
            var st = classDefs["default"] ?: Style()
            for (c in n.classes) classDefs[c]?.let { st = st.over(it) }
            n.style = st.over(n.style)
        }
        if (open.isNotEmpty()) { no = open.last().line; err("“${open.last().title.ifEmpty { open.last().id }}” is not closed: a “}” is missing") }
        return Parsed(if (errors.isEmpty()) f else null, errors)
    }

    override fun read(): Parsed = finish()
}

// ── State diagrams ──

internal class StateReader(lines: List<String>, first: Int) : GraphReader(lines, first, Direction.TB) {
    init { f.kind = GraphKind.STATE }
    private var notes = 0
    private var noteOpen: Triple<String, String, StringBuilder>? = null

    /** A state's id; [*]: the start or the end of the scope it is in. */
    private fun state(raw: String, asStart: Boolean): Node? {
        var s = raw.trim()
        val cls = Regex(""":::([\w-]+)$""").find(s)?.also { s = s.removeSuffix(it.value) }?.groupValues?.get(1)
        val n = if (s == "[*]") {
            val scope = open.lastOrNull()?.id ?: ""
            if (asStart) node("[*]start$scope", "", Shape.START) else node("[*]end$scope", "", Shape.STOP)
        } else node(s, null, if (f.nodes[s] == null) Shape.ROUND else null)
        if (cls != null) n?.classes?.add(cls)
        return n
    }

    override fun read(): Parsed {
        for ((_, t) in body()) {
            noteOpen?.let { (side, of, text) ->
                if (t == "end note") { addNote(side, of, text.toString().trim()); noteOpen = null } else text.append(t).append('\n')
                return@let
            } ?: line(t)
        }
        // (A composite state is its box: the state of the same name is not drawn besides; edges to it go to the box.)
        for (id in groupsById.keys) f.nodes[id]?.let { n -> if (n.shape == Shape.ROUND) { f.nodes.remove(id); n.group?.nodes?.remove(id) } }
        return finish()
    }

    private fun addNote(side: String, of: String, text: String) {
        val target = state(of, false) ?: return
        val id = "note${++notes}"
        val n = node(id, Mermaid.label(text), Shape.NOTE, target.group) ?: return
        n.label = Mermaid.label(text)
        // (Beside it: a dotted line between, in the order that puts the note on the side asked.)
        if (side == "left") edge(Edge(id, target.id, "", Line.DOTTED, Head.NONE, Head.NONE, 1, no)) else edge(Edge(target.id, id, "", Line.DOTTED, Head.NONE, Head.NONE, 1, no))
    }

    private fun line(t: String) {
        if (direction(t) || styling(t)) return
        if (t == "}") { if (open.isEmpty()) err("“}” with nothing open") else open.removeAt(open.size - 1); return }
        if (t == "--") return // (A composite state's regions: drawn as one.)
        if (t.startsWith("note ")) {
            val m = Regex("""^note\s+(left|right)\s+of\s+(\S+)\s*(?::(.*))?$""").matchEntire(t) ?: run { err("a note is “note right of S : text”"); return }
            if (m.groupValues[3].isNotBlank() || t.contains(':')) addNote(m.groupValues[1], m.groupValues[2], m.groupValues[3])
            else noteOpen = Triple(m.groupValues[1], m.groupValues[2], StringBuilder())
            return
        }
        if (t.startsWith("state ")) {
            val rest = t.removePrefix("state").trim()
            val composite = rest.endsWith("{")
            val body = rest.removeSuffix("{").trim()
            // state "Words" as S ; state S <<fork>> ; state S {
            val m = Regex("""^"([^"]*)"\s+as\s+(\S+)$""").matchEntire(body)
            val (id, label) = if (m != null) m.groupValues[2] to Mermaid.label(m.groupValues[1]) else body.substringBefore(" <<").trim() to null
            val kind = Regex("""<<(\w+)>>""").find(body)?.groupValues?.get(1)?.lowercase()
            if (composite) {
                val g = group(id, label ?: id) ?: return
                open.add(g)
                return
            }
            val shape = when (kind) { "fork", "join" -> Shape.FORK; "choice" -> Shape.DIAMOND; else -> Shape.ROUND }
            val n = node(id, label, shape) ?: return
            if (kind == "choice" || kind == "fork" || kind == "join") n.label = ""
            return
        }
        // A → B : label
        val arrow = Regex("""^(.+?)\s*-->\s*(.+?)\s*(?::(.*))?$""").matchEntire(t)
        if (arrow != null) {
            val a = state(arrow.groupValues[1], true) ?: return
            val b = state(arrow.groupValues[2], false) ?: return
            edge(Edge(a.id, b.id, Mermaid.label(arrow.groupValues[3]), Line.SOLID, Head.ARROW, Head.NONE, 1, no))
            return
        }
        // S : description
        val desc = Regex("""^([^\s:]+)\s*:\s*(.*)$""").matchEntire(t)
        if (desc != null) {
            val n = state(desc.groupValues[1], false) ?: return
            val d = Mermaid.label(desc.groupValues[2])
            n.label = if (n.label == n.id) d else n.label + "\n" + d
            return
        }
        if (Regex("""^[\w.-]+(:::[\w-]+)?$""").matches(t)) { state(t, false); return }
        err("not understood: “${t.take(60)}”")
    }
}

// ── Class diagrams ──

internal class ClassReader(lines: List<String>, first: Int) : GraphReader(lines, first, Direction.TB) {
    init { f.kind = GraphKind.CLASS }
    private val fields = HashMap<String, MutableList<String>>()
    private val methods = HashMap<String, MutableList<String>>()
    private var inClass: String? = null
    private var notes = 0

    private fun cls(raw: String): Node? {
        var s = raw.trim()
        var label: String? = null
        Regex("""\["([^"]*)"]$""").find(s)?.let { label = Mermaid.label(it.groupValues[1]); s = s.removeSuffix(it.value) }
        val cl = Regex(""":::([\w-]+)$""").find(s)?.also { s = s.removeSuffix(it.value) }?.groupValues?.get(1)
        // (Generics: Name~T~ shown Name<T>.)
        val id = s.substringBefore('~').trim().removeSurrounding("`")
        if (id.isEmpty()) { err("a class needs a name"); return null }
        val n = node(id, label ?: (if (s.contains('~')) id + "<" + s.substringAfter('~').removeSuffix("~").replace("~", "<").replace(",", ", ") + ">" else null)) ?: return null
        if (cl != null) n.classes.add(cl)
        fields.getOrPut(id) { ArrayList() }; methods.getOrPut(id) { ArrayList() }
        return n
    }

    private fun member(id: String, raw: String) {
        val m = raw.trim().removeSuffix("$").removeSuffix("*").trim()
        if (m.isEmpty()) return
        if (m.startsWith("<<") && m.endsWith(">>")) { f.nodes[id]?.caption = "«" + m.removeSurrounding("<<", ">>") + "»"; return }
        val shown = m.replace('~', '<').let { s -> var k = 0; s.map { c -> if (c == '<' && k++ % 2 == 1) '>' else c }.joinToString("") }
        // (A method has brackets; its return type after them.)
        if ('(' in m) methods[id]!!.add(shown) else fields[id]!!.add(shown)
    }

    override fun read(): Parsed {
        for ((_, t) in body()) line(t)
        if (inClass != null) err("class “$inClass” is not closed: a “}” is missing")
        for (n in f.nodes.values) {
            if (n.shape == Shape.NOTE) continue
            val fs = fields[n.id].orEmpty(); val ms = methods[n.id].orEmpty()
            if (fs.isNotEmpty() || ms.isNotEmpty()) { n.sections.add(fs); n.sections.add(ms) }
        }
        return finish()
    }

    private fun line(t: String) {
        inClass?.let { id ->
            if (t == "}") inClass = null else member(id, t)
            return
        }
        if (direction(t) || (!t.startsWith("class ") && styling(t))) return
        if (t == "}") { if (open.isEmpty()) err("“}” with nothing open") else open.removeAt(open.size - 1); return }
        if (t.startsWith("namespace ")) {
            val id = t.removePrefix("namespace").removeSuffix("{").trim()
            group(id, id)?.let { open.add(it) }
            return
        }
        if (t.startsWith("class ")) {
            val rest = t.removePrefix("class").trim()
            val body = rest.removeSuffix("{").trim()
            val n = cls(body) ?: return
            if (rest.endsWith("{")) inClass = n.id
            return
        }
        if (t.startsWith("<<")) {
            Regex("""^<<(.+)>>\s*(\S+)$""").matchEntire(t)?.let { cls(it.groupValues[2])?.caption = "«" + it.groupValues[1] + "»"; return }
        }
        if (t.startsWith("note")) {
            val m = Regex("""^note(?:\s+for\s+(\S+))?\s+"(.*)"$""").matchEntire(t) ?: run { err("a note is “note for C \"text\"”"); return }
            val id = "note${++notes}"
            node(id, Mermaid.label(m.groupValues[2].replace("\\n", "\n")), Shape.NOTE)
            if (m.groupValues[1].isNotEmpty()) cls(m.groupValues[1])?.let { edge(Edge(id, it.id, "", Line.DOTTED, Head.NONE, Head.NONE, 1, no)) }
            return
        }
        val r = RELATION.matchEntire(t)
        if (r != null) {
            val a = cls(r.groupValues[1]) ?: return
            val b = cls(r.groupValues[7]) ?: return
            fun head(s: String) = when (s) { "<|", "|>" -> Head.TRIANGLE; "*" -> Head.DIAMOND; "o" -> Head.DIAMOND_OPEN; "<", ">" -> Head.ARROW; "()" -> Head.CIRCLE; else -> Head.NONE }
            edge(Edge(a.id, b.id, Mermaid.label(r.groupValues[8]), if (r.groupValues[4] == "..") Line.DOTTED else Line.SOLID, head(r.groupValues[5]), head(r.groupValues[3]), 1, no,
                Mermaid.label(r.groupValues[2]), Mermaid.label(r.groupValues[6])))
            return
        }
        // Name : member
        Regex("""^([^\s:]+)\s*:\s*(.+)$""").matchEntire(t)?.let { m -> cls(m.groupValues[1])?.let { member(it.id, m.groupValues[2]) }; return }
        if (Regex("""^[\w.`-]+(~[^~]*~)?$""").matches(t)) { cls(t); return }
        err("not understood: “${t.take(60)}”")
    }

    companion object {
        /** A relation: A "1" <|-- "*" B : label. Groups: from, its multiplicity, its end, the line, the other end, its multiplicity, to, label. */
        val RELATION = Regex("""^(\S+?)\s*(?:"([^"]*)"\s*)?(<\||\*|o|<|\(\))?(--|\.\.)(\|>|\*|o|>|\(\))?\s*(?:"([^"]*)"\s*)?(\S+?)\s*(?::\s*(.*))?$""")
    }
}

// ── Entity-relationship diagrams ──

internal class ErReader(lines: List<String>, first: Int) : GraphReader(lines, first, Direction.TB) {
    init { f.kind = GraphKind.ER }
    private var inEntity: Node? = null
    private val rows = HashMap<String, MutableList<String>>()

    private fun entity(raw: String): Node? {
        var s = raw.trim()
        var label: String? = null
        Regex("""\["?([^"\]]*)"?]$""").find(s)?.let { label = Mermaid.label(it.groupValues[1]); s = s.removeSuffix(it.value).trim() }
        val cl = Regex(""":::([\w-]+)$""").find(s)?.also { s = s.removeSuffix(it.value) }?.groupValues?.get(1)
        val id = s.removeSurrounding("\"")
        if (id.isEmpty()) { err("an entity needs a name"); return null }
        val n = node(id, label) ?: return null
        if (cl != null) n.classes.add(cl)
        rows.getOrPut(id) { ArrayList() }
        return n
    }

    override fun read(): Parsed {
        for ((_, t) in body()) line(t)
        if (inEntity != null) err("entity “${inEntity!!.id}” is not closed: a “}” is missing")
        for (n in f.nodes.values) rows[n.id]?.takeIf { it.isNotEmpty() }?.let { n.sections.add(it) }
        return finish()
    }

    private fun line(t: String) {
        inEntity?.let { e ->
            if (t == "}") { inEntity = null; return }
            // type name [PK, FK] ["comment"]
            val m = Regex("""^(\S+)\s+(\S+)(?:\s+((?:PK|FK|UK)(?:\s*,\s*(?:PK|FK|UK))*))?(?:\s+"([^"]*)")?$""").matchEntire(t) ?: run { err("an attribute is “type name [PK|FK|UK] [\"comment\"]”"); return }
            rows[e.id]!!.add(listOf(m.groupValues[1].replace('~', '<'), m.groupValues[2], m.groupValues[3].replace(" ", ""), m.groupValues[4]).joinToString("\t").trimEnd('\t'))
            return
        }
        if (direction(t) || styling(t)) return
        if (t.endsWith("{")) { inEntity = entity(t.removeSuffix("{")); return }
        val r = REL.matchEntire(t)
        if (r != null) {
            val a = entity(r.groupValues[1]) ?: return
            val b = entity(r.groupValues[5]) ?: return
            fun end(s: String) = when (s) { "||" -> Head.ONE; "|o", "o|" -> Head.ZERO_ONE; "}|", "|{" -> Head.MANY; "}o", "o{" -> Head.ZERO_MANY; else -> Head.NONE }
            edge(Edge(a.id, b.id, Mermaid.label(r.groupValues[6]), if (r.groupValues[3] == "..") Line.DOTTED else Line.SOLID, end(r.groupValues[4]), end(r.groupValues[2]), 1, no))
            return
        }
        if (Regex("""^"?[\w-]+"?(\[[^\]]*])?$""").matches(t)) { entity(t); return }
        err("not understood: “${t.take(60)}”")
    }

    companion object {
        /** A relation: A ||--o{ B : label. Groups: from, its end, the line (-- identifying, .. not), the other end, to, label. */
        val REL = Regex("""^(\S+)\s*(\|\||\|o|\}\||\}o)(--|\.\.)(\|\||o\||\|\{|o\{)\s*(\S+)\s*:\s*(.*)$""")
    }
}

// ── Requirement diagrams ──

internal class RequirementReader(lines: List<String>, first: Int) : GraphReader(lines, first, Direction.TB) {
    init { f.kind = GraphKind.REQUIREMENT }
    private var inBlock: Node? = null
    private val rows = HashMap<String, MutableList<String>>()

    override fun read(): Parsed {
        for ((_, t) in body()) line(t)
        if (inBlock != null) err("“${inBlock!!.id}” is not closed: a “}” is missing")
        for (n in f.nodes.values) rows[n.id]?.takeIf { it.isNotEmpty() }?.let { n.sections.add(it) }
        return finish()
    }

    private fun line(t: String) {
        inBlock?.let { b ->
            if (t == "}") { inBlock = null; return }
            val k = t.substringBefore(':').trim().lowercase()
            val v = Mermaid.label(t.substringAfter(':', "").trim())
            val name = when (k) { "id" -> "ID"; "text" -> "Text"; "risk" -> "Risk"; "verifymethod" -> "Verification"; "type" -> "Type"; "docref" -> "Doc"; else -> k }
            rows[b.id]!!.add("$name: $v")
            return
        }
        if (direction(t) || styling(t)) return
        val block = Regex("""^(requirement|functionalRequirement|interfaceRequirement|performanceRequirement|physicalRequirement|designConstraint|element)\s+(.+?)\s*\{$""").matchEntire(t)
        if (block != null) {
            val name = block.groupValues[2].removeSurrounding("\"")
            val n = node(name, name) ?: return
            n.caption = "«" + block.groupValues[1] + "»"
            // (Its colour, by its kind.)
            n.hue = when (block.groupValues[1]) {
                "requirement" -> Hue.BLUE; "functionalRequirement" -> Hue.TEAL; "interfaceRequirement" -> Hue.AMBER; "performanceRequirement" -> Hue.PURPLE
                "physicalRequirement" -> Hue.RED; "designConstraint" -> Hue.SLATE; else -> Hue.TEAL
            }
            rows.getOrPut(name) { ArrayList() }
            inBlock = n
            return
        }
        // a - satisfies -> b ; b <- copies - a
        val fwd = Regex("""^(\S+)\s+-\s*(\w+)\s*->\s+(\S+)$""").matchEntire(t)
        val back = Regex("""^(\S+)\s+<-\s*(\w+)\s*-\s+(\S+)$""").matchEntire(t)
        val (a, kind, b) = when {
            fwd != null -> Triple(fwd.groupValues[1], fwd.groupValues[2], fwd.groupValues[3])
            back != null -> Triple(back.groupValues[3], back.groupValues[2], back.groupValues[1])
            else -> { err("not understood: “${t.take(60)}”"); return }
        }
        node(a); node(b)
        edge(Edge(a, b, kind, if (kind == "contains") Line.SOLID else Line.DOTTED, Head.ARROW, Head.NONE, 1, no))
    }
}

// ── C4 diagrams ──

internal class C4Reader(lines: List<String>, first: Int) : GraphReader(lines, first, Direction.TB) {
    init { f.kind = GraphKind.C4 }
    private var containers = 0
    /** Arguments of a call: split at commas outside quotes, quotes taken off; named ones ($tags=…) left out. */
    private fun args(s: String): List<String> {
        val out = ArrayList<String>()
        val b = StringBuilder()
        var q = false
        for (c in s) {
            if (c == '"') { q = !q; continue }
            if (c == ',' && !q) { out.add(b.toString().trim()); b.setLength(0); continue }
            b.append(c)
        }
        out.add(b.toString().trim())
        return out.filter { !it.startsWith("$") }
    }

    override fun read(): Parsed {
        for ((_, t) in body()) line(t)
        return finish()
    }

    private fun line(t: String) {
        if (t == "}") { if (open.isEmpty()) err("“}” with nothing open") else open.removeAt(open.size - 1); return }
        if (t.startsWith("title ")) { f.title = Mermaid.label(t.removePrefix("title").trim()); return }
        if (styling(t)) return
        val m = Regex("""^(\w+)\s*\((.*)\)\s*(\{)?$""").matchEntire(t) ?: run { err("not understood: “${t.take(60)}”"); return }
        val fn = m.groupValues[1]
        val a = args(m.groupValues[2])
        val opens = m.groupValues[3] == "{"
        fun arg(i: Int) = Mermaid.label(a.getOrElse(i) { "" })
        when {
            fn.endsWith("Boundary") || fn == "Deployment_Node" || fn == "Node" || fn == "Node_L" || fn == "Node_R" -> {
                val kind = when (fn) {
                    "Enterprise_Boundary" -> "Enterprise"; "System_Boundary" -> "System"; "Container_Boundary" -> "Container"
                    "Boundary" -> arg(2); else -> arg(2)
                }
                val g = group(arg(0), arg(1) + if (kind.isNotEmpty()) " / $kind" else "") ?: return
                if (opens) open.add(g)
            }
            fn.startsWith("Rel") || fn == "BiRel" -> {
                var from = arg(0); var to = arg(1)
                if (fn == "Rel_Back") { from = arg(1); to = arg(0) }
                node(from, group = null); node(to, group = null)
                val tech = arg(3)
                edge(Edge(from, to, arg(2) + if (tech.isNotEmpty()) "\n$tech" else "", Line.SOLID, Head.ARROW, if (fn == "BiRel") Head.ARROW else Head.NONE, 1, no))
            }
            fn.startsWith("Update") || fn == "AddElementTag" || fn == "AddRelTag" || fn == "LAYOUT_TOP_DOWN" || fn == "LAYOUT_LEFT_RIGHT" || fn.startsWith("SHOW_") -> {}
            else -> {
                val ext = fn.contains("_Ext")
                val base = fn.removeSuffix("_Ext")
                val (kind, techAt, descAt) = when {
                    base.startsWith("Person") -> Triple("Person", -1, 2)
                    base.startsWith("System") -> Triple(if (ext) "External system" else "Software system", -1, 2)
                    base.startsWith("Container") -> Triple("Container", 2, 3)
                    base.startsWith("Component") -> Triple("Component", 2, 3)
                    else -> { err("“$fn” is not a C4 element"); return }
                }
                val shape = when {
                    base.startsWith("Person") -> Shape.PERSON
                    base.endsWith("Db") -> Shape.CYLINDER
                    base.endsWith("Queue") -> Shape.STADIUM
                    else -> Shape.RECT
                }
                val tech = if (techAt >= 0) arg(techAt) else ""
                val n = node(arg(0), arg(1), shape) ?: return
                n.caption = kind + if (tech.isNotEmpty()) " · $tech" else ""
                val desc = arg(descAt)
                if (desc.isNotEmpty()) n.label = arg(1) + "\n" + desc
                // (Its colour: what is outside amber, a store teal, a queue purple, containers in turn blue and purple.)
                n.hue = when {
                    ext -> Hue.AMBER
                    shape == Shape.CYLINDER -> Hue.TEAL
                    shape == Shape.STADIUM -> Hue.PURPLE
                    base.startsWith("Container") || base.startsWith("Component") -> if (containers++ % 2 == 0) Hue.BLUE else Hue.PURPLE
                    else -> Hue.BLUE
                }
                n.shape = Shape.RECT
            }
        }
    }
}

// ── Architecture diagrams ──

internal class ArchitectureReader(lines: List<String>, first: Int) : GraphReader(lines, first, Direction.LR) {
    init { f.kind = GraphKind.ARCHITECTURE }
    override fun read(): Parsed {
        for ((_, t) in body()) line(t)
        return finish()
    }

    private fun shapeOf(icon: String) = when (icon.lowercase()) {
        "database", "db" -> Shape.CYLINDER
        else -> Shape.RECT
    }

    private fun line(t: String) {
        if (styling(t)) return
        val g = Regex("""^group\s+([\w-]+)\s*(?:\(([^)]*)\))?\s*(?:\[([^\]]*)])?(?:\s+in\s+([\w-]+))?$""").matchEntire(t)
        if (g != null) {
            val parent = g.groupValues[4].takeIf { it.isNotEmpty() }?.let { groupsById[it] ?: group(it, it, null) }
            val gr = group(g.groupValues[1], Mermaid.label(g.groupValues[3].ifEmpty { g.groupValues[1] }), parent)
            if (gr != null && gr.parent == null && parent != null) { f.groups.remove(gr); parent.groups.add(gr) }
            return
        }
        val s = Regex("""^service\s+([\w-]+)\s*(?:\(([^)]*)\))?\s*(?:\[([^\]]*)])?(?:\s+in\s+([\w-]+))?$""").matchEntire(t)
        if (s != null) {
            val grp = s.groupValues[4].takeIf { it.isNotEmpty() }?.let { groupsById[it] ?: group(it, it, null) }
            val n = node(s.groupValues[1], Mermaid.label(s.groupValues[3].ifEmpty { s.groupValues[1] }), shapeOf(s.groupValues[2]), grp) ?: return
            // (Its icon says its colour: a disk purple, the internet and the like slate; a database is a store.)
            when (s.groupValues[2].lowercase()) { "disk" -> n.hue = Hue.PURPLE; "internet", "cloud" -> n.hue = Hue.SLATE }
            return
        }
        val j = Regex("""^junction\s+([\w-]+)(?:\s+in\s+([\w-]+))?$""").matchEntire(t)
        if (j != null) {
            node(j.groupValues[1], "", Shape.START, j.groupValues[2].takeIf { it.isNotEmpty() }?.let { groupsById[it] })
            return
        }
        // a:R --> L:b (either end may be a group: a{group}; the sides are left to the layout)
        val e = Regex("""^([\w-]+)(?:\{group\})?\s*(?::([LRTB]))?\s*(<?)(--)(>?)\s*(?:([LRTB]):)?\s*([\w-]+)(?:\{group\})?$""").matchEntire(t)
        if (e != null) {
            val a = e.groupValues[1]; val b = e.groupValues[7]
            if (f.nodes[a] == null && a !in groupsById) node(a)
            if (f.nodes[b] == null && b !in groupsById) node(b)
            val ed = Edge(a, b, "", Line.SOLID, if (e.groupValues[5] == ">") Head.ARROW else Head.NONE, if (e.groupValues[3] == "<") Head.ARROW else Head.NONE, 1, no)
            if (e.groupValues[2].isNotEmpty() && e.groupValues[6].isNotEmpty()) ed.sides = e.groupValues[2] + e.groupValues[6]
            edge(ed)
            return
        }
        err("not understood: “${t.take(60)}”")
    }
}
