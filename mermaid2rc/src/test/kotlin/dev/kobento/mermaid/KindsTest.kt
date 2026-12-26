package dev.kobento.mermaid

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Every kind of diagram: read as it means, laid out, written; its errors by line; never a crash. */
class KindsTest {
    private val m = Metrics.FIXED

    private fun sample(name: String) = javaClass.getResource("/samples/$name.mmd")!!.readText()

    private inline fun <reified T : Diagram> read(src: String): T {
        val p = Mermaid.parse(src)
        assertTrue(p.ok, p.errors.toString())
        return assertIs<T>(p.diagram)
    }

    private fun scene(src: String, maxW: Float = 900f): Scene {
        val r = MermaidLayout.layout(src, maxW, 16f, m)
        assertTrue(r.errors.isEmpty(), r.errors.toString())
        return assertNotNull(r.scene)
    }

    private fun words(s: Scene) = s.marks.filterIsInstance<Words>().flatMap { it.lines }

    private fun firstError(src: String): MermaidError {
        val p = Mermaid.parse(src)
        assertFalse(p.ok, "expected an error in:\n$src")
        return p.errors.first()
    }

    @Test fun `every sample is read, laid out within its width, and written as a document`() {
        val names = listOf("arch_flow", "seq4", "state", "class", "er", "gantt", "pie", "quadrant", "xy", "timeline", "journey", "mindmap", "git",
            "sankey", "req", "c4", "archb", "block", "packet", "kanban", "radar", "treemap")
        for (n in names) {
            val src = sample(n)
            val s = scene(src)
            assertTrue(s.w <= 900.5f && s.w > 0f && s.h > 0f, "$n: ${s.w} x ${s.h}")
            assertTrue(s.marks.size > 3, "$n: ${s.marks.size} marks")
            val (bytes, errors) = mermaidToRc(src, 900f, 16f, Theme.DARK, m)
            assertTrue(errors.isEmpty() && bytes != null && bytes.size > 100, "$n: $errors")
        }
    }

    @Test fun `front matter gives a title and is not the diagram`() {
        val d = read<Flowchart>("---\ntitle: My flow\nconfig:\n  theme: dark\n---\nflowchart TD\n  A --> B\n")
        assertEquals("My flow", d.title)
        assertTrue("My flow" in words(scene("---\ntitle: My flow\n---\nflowchart TD\n  A --> B\n")))
        // (Lines are counted in the whole source.)
        assertEquals(7, firstError("---\ntitle: T\n---\nflowchart TD\n  A --> B\n\n  B => C\n").line)
        assertEquals(1, firstError("---\ntitle: T\nflowchart TD\n").line)
    }

    @Test fun `an edge to a subgraph goes to its border, and the subgraph is not also a node`() {
        val src = "flowchart LR\n  subgraph api [API]\n    a --> b\n  end\n  client --> api\n  api --> db\n"
        val s = scene(src)
        assertFalse("api" in words(s), "no node named after the subgraph")
        val group = s.marks.filterIsInstance<Figure>().single { it.fill.ink == Ink.GROUP }
        val strokes = s.marks.filterIsInstance<Stroke>()
        // client → api: ends on the group's left border; api → db: starts on its right border.
        assertTrue(strokes.any { st -> val x = st.points[st.points.size - 2]; kotlin.math.abs(x - group.x) < 16f })
        assertTrue(strokes.any { st -> kotlin.math.abs(st.points[0] - (group.x + group.w)) < 16f })
    }

    @Test fun `Mermaid 11 shapes and edge ids, linkStyle colours`() {
        val d = read<Flowchart>("flowchart TD\n  A@{ shape: cyl, label: \"Store\" } e1@--> B@{ shape: diam }\n  e1@{ animate: true }\n  linkStyle 0 stroke:#ff0000,stroke-width:3px\n")
        assertEquals(Shape.CYLINDER, d.nodes["A"]!!.shape)
        assertEquals("Store", d.nodes["A"]!!.label)
        assertEquals(Shape.DIAMOND, d.nodes["B"]!!.shape)
        assertEquals(2, d.nodes.size, "e1 is no node")
        assertEquals(0xFFFF0000.toInt(), d.edges.single().style.stroke)
        assertEquals(3f, d.edges.single().style.strokeWidth)
    }

    @Test fun `sequence - two-way arrows, activations, boxes`() {
        val d = read<Sequence>(sample("seq4"))
        val both = d.steps.filterIsInstance<Message>().single { it.text == "live updates" }
        assertEquals(Head.ARROW, both.tail)
        assertEquals(setOf("A", "G", "S"), d.participants.keys - setOf("U"))
        assertEquals(listOf("Client side", "Server side"), d.boxes.map { it.title })
        assertEquals(listOf("G", "S"), d.boxes[1].members)
        assertEquals(4, d.steps.count { it is Activation })
        val s = scene(sample("seq4"))
        // (Two activation bars, the boxes' titles.)
        assertEquals(2, s.marks.filterIsInstance<Figure>().count { it.shape == Shape.ROUND && it.w < 16f && it.h > it.w })
        assertTrue("Server side" in words(s))
    }

    @Test fun `state diagrams - start and end, composite states as boxes, choice, notes`() {
        val d = read<Flowchart>(sample("state"))
        assertEquals(2, d.nodes.values.count { it.shape == Shape.START })
        assertTrue(d.nodes.values.count { it.shape == Shape.STOP } >= 2)
        assertNull(d.nodes["Processing"], "a composite state is its box")
        assertEquals("Processing", d.groups.single().title)
        assertEquals(Shape.DIAMOND, d.nodes["check"]!!.shape)
        assertTrue(d.nodes.values.any { it.shape == Shape.NOTE && it.label == "max 3 retries" })
        assertTrue(d.edges.any { it.label == "retry" && it.from == "Failed" && it.to == "Pending" })
        // Multi-line notes; descriptions.
        val d2 = read<Flowchart>("stateDiagram-v2\n  S1 : first\n  note left of S1\n    line one\n    line two\n  end note\n")
        assertEquals("first", d2.nodes["S1"]!!.label)
        assertTrue(d2.nodes.values.any { it.label == "line one\nline two" })
    }

    @Test fun `class diagrams - members in parts, annotations, relations and multiplicities`() {
        val d = read<Flowchart>(sample("class"))
        val photo = d.nodes["Photo"]!!
        assertEquals(listOf(listOf("+UUID id", "+String url"), listOf("+resize(int w) Photo")), photo.sections)
        assertEquals("«interface»", d.nodes["Storage"]!!.caption)
        val contains = d.edges.single { it.label == "contains" }
        assertEquals(Head.DIAMOND, contains.tail)
        assertEquals("1", contains.startText); assertEquals("many", contains.endText)
        val real = d.edges.single { it.from == "Storage" && it.to == "S3Storage" }
        assertEquals(Head.TRIANGLE, real.tail); assertEquals(Line.DOTTED, real.line)
        assertEquals(Head.DIAMOND_OPEN, d.edges.single { it.from == "User" }.tail)
        // Generics; Name : member.
        val g = read<Flowchart>("classDiagram\n  class List~T~\n  List : +add(T x)\n")
        assertEquals("List<T>", g.nodes["List"]!!.label)
        assertEquals(listOf("+add(T x)"), g.nodes["List"]!!.sections[1])
    }

    @Test fun `entity relationships - attributes in columns, the four ends`() {
        val d = read<Flowchart>(sample("er"))
        assertEquals(listOf("uuid\tid\tPK", "string\temail\tUK", "string\tname"), d.nodes["USER"]!!.sections.single())
        val owns = d.edges.single { it.label == "owns" }
        assertEquals(Head.ONE, owns.tail); assertEquals(Head.ZERO_MANY, owns.head)
        assertEquals(Head.MANY, d.edges.single { it.label == "contains" }.head)
        val at = d.edges.single { it.label == "taken at" }
        assertEquals(Head.ZERO_MANY, at.tail); assertEquals(Head.ZERO_ONE, at.head)
    }

    @Test fun `gantt - dates, durations, after, sections, tags`() {
        val d = read<Gantt>(sample("gantt"))
        val day = 86_400_000L
        val api = d.tasks.single { it.name == "API design" }
        val mig = d.tasks.single { it.name == "Storage migration" }
        assertEquals(api.end, mig.start, "after api")
        assertEquals(15 * day, mig.end - mig.start)
        assertTrue("done" in api.tags && "active" in mig.tags)
        val beta = d.tasks.single { it.name == "Beta" }
        assertTrue("milestone" in beta.tags); assertEquals(beta.start, beta.end)
        val r100 = d.tasks.single { it.name == "Rollout 100%" }
        assertEquals(d.tasks.single { it.name == "Rollout 10%" }.end, r100.start, "no start: after the one before")
        assertEquals(listOf("Backend", "Mobile", "Launch"), d.sections)
        assertTrue("Jan 05" in words(scene(sample("gantt"))), "ticks from the first day")
        // Errors by line.
        assertEquals(4, firstError("gantt\n  dateFormat YYYY-MM-DD\n  section A\n  T :after nothing, 3d\n").line)
        assertEquals(3, firstError("gantt\n  section A\n  T :2026-13-45, 3d\n").line)
    }

    @Test fun `pie, quadrant, xy, radar`() {
        val p = read<Pie>(sample("pie"))
        assertEquals(100.0, p.slices.sumOf { it.second })
        assertTrue(p.showData)
        val ps = scene(sample("pie"))
        assertEquals(4, ps.marks.filterIsInstance<Sector>().size)
        assertEquals(360f, ps.marks.filterIsInstance<Sector>().sumOf { it.sweep.toDouble() }.toFloat(), 0.01f)
        assertTrue("62%" in words(ps))
        val q = read<Quadrant>(sample("quadrant"))
        assertEquals("Do first", q.quadrants[1]); assertEquals(4, q.points.size)
        assertEquals(3, firstError("quadrantChart\n  x-axis a --> b\n  P: [1.5, 0.2]\n").line)
        val xy = read<XyChart>(sample("xy"))
        assertEquals(7, xy.categories.size); assertEquals(listOf(true, false), xy.series.map { it.first })
        assertTrue(scene("xychart-beta horizontal\n  x-axis [a, b]\n  bar [1, 2]\n").w > 0f)
        val r = read<Radar>(sample("radar"))
        assertEquals(5, r.axes.size); assertEquals(2, r.curves.size); assertEquals(5.0, r.max)
        assertTrue(firstError("radar-beta\n  axis a, b\n").message.contains("three axes"))
    }

    @Test fun `sankey, treemap`() {
        val s = read<Sankey>(sample("sankey"))
        assertEquals(6, s.flows.size)
        assertEquals(3, read<Sankey>("sankey-beta\n\"a,b\",c,1\nc,d,2\nd,e,3\n").flows.size)
        assertEquals("a,b", read<Sankey>("sankey-beta\n\"a,b\",c,1\n").flows[0].first)
        assertEquals(2, firstError("sankey-beta\na,b\n").line)
        val sc = scene(sample("sankey"))
        assertEquals(6, sc.marks.filterIsInstance<Poly>().size, "a band each")
        val t = read<Treemap>(sample("treemap"))
        assertEquals(3, t.roots.size)
        assertEquals(90.0, t.roots[0].total)
        assertTrue("Photos" in words(scene(sample("treemap"))))
    }

    @Test fun `timeline, journey, kanban`() {
        val t = read<Timeline>(sample("timeline"))
        assertEquals(listOf("2022", "2023", "2024", "2025"), t.periods.map { it.name })
        assertEquals(listOf("MVP", "1k users"), t.periods[0].events)
        assertEquals(listOf("Sharing", "Android app"), t.periods[2].events)
        assertEquals("Growth", t.periods[3].section)
        val j = read<Journey>(sample("journey"))
        assertEquals(listOf(5, 3, 2, 4, 5), j.tasks.map { it.score })
        assertEquals(listOf("User", "Friend"), j.tasks[2].actors)
        assertEquals(3, firstError("journey\n  section S\n  Task: nine: Me\n").line)
        val k = read<Kanban>(sample("kanban"))
        assertEquals(listOf("To do", "In progress", "Done"), k.columns.map { it.title })
        assertEquals("PH-12", k.columns[0].cards[0].meta["ticket"])
        assertEquals("Very High", k.columns[1].cards[0].meta["priority"])
    }

    @Test fun `git graphs - branches, merges, tags, types`() {
        val g = read<GitGraph>(sample("git"))
        assertEquals(listOf("main", "feature", "hotfix"), g.branches)
        val merge = g.commits.single { it.id == "merge-albums" }
        assertTrue(merge.merge); assertEquals(2, merge.parents.size)
        assertEquals("v1.0", g.commits.single { it.tag == "v1.0" }.tag)
        assertEquals("HIGHLIGHT", g.commits.single { it.branch == "hotfix" }.type)
        assertEquals(3, firstError("gitGraph\n  commit\n  checkout nowhere\n").line)
        assertEquals(3, firstError("gitGraph\n  branch a\n  branch a\n").line)
    }

    @Test fun `mind maps - one root, its children, shapes`() {
        val d = read<Mindmap>(sample("mindmap"))
        val root = d.root!!
        assertEquals("Photo platform", root.text); assertEquals(Shape.CIRCLE, root.shape)
        assertEquals(listOf("Storage", "Search", "Sharing", "Clients"), root.children.map { it.text })
        assertEquals(3, root.children[3].children.size)
        val s = scene(sample("mindmap"))
        for (w in listOf("Storage", "Android", "CDN")) assertTrue(w in words(s), w)
        assertEquals(3, firstError("mindmap\n  a\n  b\n").line)
    }

    @Test fun `requirement, C4 and architecture diagrams are boxes and lines`() {
        val r = read<Flowchart>(sample("req"))
        assertEquals("«performanceRequirement»", r.nodes["thumbs"]!!.caption)
        assertTrue("Risk: medium" in r.nodes["thumbs"]!!.sections.single())
        assertEquals("satisfies", r.edges.single { it.from == "worker" }.label)
        val c = read<Flowchart>(sample("c4"))
        // (Every element a box: its kind said in its caption, and in its colour.)
        assertEquals("Person", c.nodes["user"]!!.caption)
        assertEquals(Hue.TEAL, c.nodes["db"]!!.hue)
        assertEquals("Container · Kotlin", c.nodes["api"]!!.caption)
        assertEquals("External system", c.nodes["cdn"]!!.caption)
        assertEquals(Hue.AMBER, c.nodes["cdn"]!!.hue)
        assertEquals(listOf("api", "db", "worker"), c.groups.single().nodes)
        assertFalse(c.groups.single().dashed, "a boundary is a solid box")
        assertEquals("Uses\nHTTPS", c.edges.first().label)
        assertEquals("Photo platform containers", c.title)
        // C4: nodes outside a boundary are drawn outside its box.
        val cs = scene(sample("c4"))
        val box = cs.marks.filterIsInstance<Figure>().single { it.fill.ink == Ink.GROUP }
        val name = cs.marks.filterIsInstance<Words>().first { it.lines.firstOrNull() == "User" }
        val user = cs.marks.filterIsInstance<Figure>().filter { it.x <= name.x && name.x <= it.x + it.w && it.y <= name.y && name.y <= it.y + it.h }.minBy { it.w * it.h }
        assertTrue(user.x + user.w <= box.x || user.x >= box.x + box.w || user.y + user.h <= box.y || user.y >= box.y + box.h, "the user is outside the boundary")
        val a = read<Flowchart>(sample("archb"))
        assertEquals("cloud", a.nodes["api"]!!.group!!.id)
        assertEquals(Shape.CYLINDER, a.nodes["db"]!!.shape)
        assertEquals(3, a.edges.size)
        assertEquals("BT", a.edges.single { it.to == "store" }.sides)
        // (Laid out as the sides say: the database right of the API, the storage under it.)
        val asc = scene(sample("archb"))
        fun at(label: String) = asc.marks.filterIsInstance<Words>().first { it.lines.firstOrNull() == label }
        assertEquals(at("API").y, at("Database").y, 8f); assertTrue(at("Database").x > at("API").x)
        assertEquals(at("API").x, at("Storage").x, 1f); assertTrue(at("Storage").y > at("API").y)
    }

    @Test fun `block and packet diagrams`() {
        val b = read<BlockDiagram>(sample("block"))
        assertEquals(3, b.root.columns)
        assertEquals(3, b.root.children.first().span)
        val data = b.root.children.single { it.id == "data" }
        assertEquals(2, data.columns); assertEquals(2, data.children.size)
        assertEquals(3, b.edges.size)
        assertEquals(5, firstError("block-beta\n  block:a\n    x\n  end\n  end\n").line)
        val p = read<Packet>(sample("packet"))
        assertEquals(listOf(0, 16, 32, 48, 64), p.fields.map { it.from })
        val q = read<Packet>("packet-beta\n  0-7: \"A\"\n  +8: \"B\"\n")
        assertEquals(8 to 15, q.fields[1].from to q.fields[1].to)
        // A field over two rows: a piece on each.
        val s = scene("packet-beta\n  0-15: \"A\"\n  16-47: \"Long\"\n")
        assertEquals(3, s.marks.filterIsInstance<Figure>().size)
    }

    @Test fun `a flowchart across too wide for its column is laid out down it, larger`() {
        val src = "flowchart LR\n  a[Mobile app] --> b[Gateway] --> c[Auth] --> d[Queue] --> e[Worker] --> f[Store] --> g[CDN]\n"
        val wide = scene(src, 0f)
        val narrow = scene(src, 300f)
        assertTrue(narrow.h > narrow.w, "laid out down: ${narrow.w} x ${narrow.h}")
        assertTrue(narrow.em > wide.em * 300f / wide.w * 1.15f, "larger than the across one made to fit")
        // (Room enough: as written.)
        val roomy = scene(src, 4000f)
        assertTrue(roomy.w > roomy.h)
    }

    @Test fun `unknown kinds say what is drawn`() {
        val e = firstError("zenuml\n  A.b()\n")
        assertEquals(1, e.line)
        assertTrue("gantt" in e.message && "mindmap" in e.message, e.message)
    }

    @Test fun `no source of any kind crashes or hangs - every sample cut at every line, with lines dropped and garbled`() {
        val rnd = java.util.Random(7)
        val names = listOf("arch_flow", "seq4", "state", "class", "er", "gantt", "pie", "quadrant", "xy", "timeline", "journey", "mindmap", "git",
            "sankey", "req", "c4", "archb", "block", "packet", "kanban", "radar", "treemap")
        val t0 = System.nanoTime()
        var tried = 0
        for (n in names) {
            val lines = sample(n).trimEnd().split('\n')
            val variants = ArrayList<String>()
            for (k in 1..lines.size) variants.add(lines.take(k).joinToString("\n"))
            repeat(12) {
                val ls = lines.toMutableList()
                val i = 1 + rnd.nextInt((ls.size - 1).coerceAtLeast(1))
                if (i < ls.size) when (rnd.nextInt(3)) {
                    0 -> ls.removeAt(i)
                    1 -> ls[i] = ls[i].substring(0, rnd.nextInt(ls[i].length + 1))
                    else -> ls[i] = ls[i] + listOf(" ]", " {", " :", "\"", " -->", " end", ")").random(kotlin.random.Random(it))
                }
                variants.add(ls.joinToString("\n"))
            }
            for (v in variants) {
                val r = MermaidLayout.layout(v, 700f, 16f, m)
                assertTrue(r.scene != null || r.errors.isNotEmpty(), "$n: neither a scene nor an error:\n$v")
                r.errors.forEach { assertTrue(it.line >= 1, "$n: line ${it.line}") }
                tried++
            }
        }
        assertTrue((System.nanoTime() - t0) / 1e9 < 30, "took too long")
        assertTrue(tried > 300)
    }

    @Test fun `large inputs of the new kinds are bounded`() {
        fun quick(src: String) {
            val t0 = System.nanoTime()
            val r = MermaidLayout.layout(src, 800f, 16f, m)
            assertTrue(r.scene != null || r.errors.isNotEmpty())
            assertTrue((System.nanoTime() - t0) / 1e9 < 10, "took too long")
        }
        quick("gantt\n  dateFormat YYYY-MM-DD\n" + (0 until 400).joinToString("\n") { "  T$it :t$it, 2026-01-01, ${it % 30 + 1}d" })
        quick("gantt\n  dateFormat YYYY-MM-DD\n  A :a, 2000-01-01, 1d\n  B :2099-01-01, 1d\n")
        quick("mindmap\n" + (0 until 300).joinToString("\n") { " ".repeat(2 + it % 11) + "n$it" })
        quick("sankey-beta\n" + (0 until 600).joinToString("\n") { "n${it % 50},n${(it * 7 + 1) % 50},${it + 1}" })
        quick("stateDiagram-v2\n" + (0 until 260).joinToString("\n") { "  s$it --> s${(it * 13 + 5) % 260}" })
        quick("classDiagram\n" + (0 until 120).joinToString("\n") { "  C$it <|-- C${it + 1}\n  C$it : +f$it int" })
        quick("erDiagram\n" + (0 until 120).joinToString("\n") { "  E$it ||--o{ E${(it + 3) % 120} : r$it" })
        quick("gitGraph\n" + (0 until 260).joinToString("\n") { if (it % 10 == 0) "  branch b$it" else "  commit" })
        quick("block-beta\n  columns 40\n" + (0 until 260).joinToString(" ") { "b$it" })
        quick("packet-beta\n" + (0 until 300).joinToString("\n") { "  +${it % 9 + 1}: \"f$it\"" })
        quick("treemap-beta\n" + (0 until 260).joinToString("\n") { " ".repeat(it % 4 * 2) + "\"n$it\"" + if (it % 4 == 3) ": ${it + 1}" else "" })
    }
}
