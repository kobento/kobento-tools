package dev.kobento.mermaid

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MermaidTest {
    private val m = Metrics.FIXED

    private fun flow(src: String): Flowchart {
        val p = Mermaid.parse(src)
        assertTrue(p.ok, p.errors.toString())
        return assertIs<Flowchart>(p.diagram)
    }

    private fun seq(src: String): Sequence {
        val p = Mermaid.parse(src)
        assertTrue(p.ok, p.errors.toString())
        return assertIs<Sequence>(p.diagram)
    }

    private fun figures(s: Scene) = s.marks.filterIsInstance<Figure>()

    /** No two of [boxes] overlap. */
    private fun apart(boxes: List<Figure>) {
        for (i in boxes.indices) for (j in i + 1 until boxes.size) {
            val a = boxes[i]; val b = boxes[j]
            val overlap = a.x < b.x + b.w - 0.5f && b.x < a.x + a.w - 0.5f && a.y < b.y + b.h - 0.5f && b.y < a.y + a.h - 0.5f
            assertFalse(overlap, "overlap: (${a.x},${a.y} ${a.w}x${a.h}) and (${b.x},${b.y} ${b.w}x${b.h})")
        }
    }

    /** The nodes: filled with a colour of the series or its tint (not a group's box, nor a label's ground). */
    private fun nodeBoxes(s: Scene) = figures(s).filter { f -> (0 until 6).any { f.fill.ink == Ink.tint(it) || f.fill.ink == Ink.series(it) } }

    // ── Flowcharts ──

    @Test fun `shapes, quoted labels with brackets and colons, every kind of edge and label`() {
        val f = flow("""
            flowchart LR
              A[Start] --> B(Rounded)
              B --> C([Stadium]) -.-> D{Is it ok?}
              D -->|yes| E((Done))
              D -- no --> F["Retry (x2): [a] {b} /c/"]
              F ==> A
              F --- G[[Sub]]
              G --x H[(Store)]
              H --o I{{Hex}}
              I <--> J[/Lean/]
        """.trimIndent())
        assertEquals(Direction.LR, f.direction)
        assertEquals(listOf(Shape.RECT, Shape.ROUND, Shape.STADIUM, Shape.DIAMOND, Shape.CIRCLE, Shape.RECT, Shape.SUBROUTINE, Shape.CYLINDER, Shape.HEXAGON, Shape.PARALLELOGRAM),
            f.nodes.values.map { it.shape })
        assertEquals("Retry (x2): [a] {b} /c/", f.nodes["F"]!!.label)
        assertEquals("Is it ok?", f.nodes["D"]!!.label)
        val e = f.edges.associateBy { it.from + it.to }
        assertEquals(Line.DOTTED, e["CD"]!!.line)
        assertEquals("yes", e["DE"]!!.label)
        assertEquals("no", e["DF"]!!.label)
        assertEquals(Line.THICK, e["FA"]!!.line)
        assertEquals(Head.NONE, e["FG"]!!.head)
        assertEquals(Head.CROSS, e["GH"]!!.head)
        assertEquals(Head.CIRCLE, e["HI"]!!.head)
        assertEquals(Head.ARROW, e["IJ"]!!.head)
        assertEquals(Head.ARROW, e["IJ"]!!.tail)
    }

    @Test fun `graph TD, chains and ampersands, semicolons, comments, br in labels`() {
        val f = flow("graph TD;\n  %% a comment\n  A & B --> C --> D & E;  X[\"one<br>two\"]\n")
        assertEquals(Direction.TB, f.direction)
        assertEquals(setOf("AC", "BC", "CD", "CE"), f.edges.map { it.from + it.to }.toSet())
        assertEquals("one\ntwo", f.nodes["X"]!!.label)
    }

    @Test fun `subgraphs, nested, with titles, and their nodes`() {
        val f = flow("""
            flowchart TB
              subgraph cloud [Cloud services]
                api[API] --> db[(DB)]
                subgraph workers
                  w1 --> w2
                end
              end
              client --> api
              w2 --> db
        """.trimIndent())
        val cloud = f.groups.single()
        assertEquals("Cloud services", cloud.title)
        assertEquals(listOf("api", "db"), cloud.nodes)
        assertEquals("workers", cloud.groups.single().title)
        assertEquals(listOf("w1", "w2"), cloud.groups.single().nodes)
        assertNull(f.nodes["client"]!!.group)
        val s = FlowLayout(f, 16f, m).layout()
        apart(nodeBoxes(s))
        // The subgraph's box holds its nodes.
        val boxes = figures(s).filter { it.fill.ink == Ink.GROUP }
        assertEquals(2, boxes.size)
        val outer = boxes.maxBy { it.w * it.h }
        for (n in nodeBoxes(s).filter { b -> s.marks.filterIsInstance<Words>().any { it.lines == listOf("API") && it.y >= b.y && it.y <= b.y + b.h && it.x >= b.x && it.x <= b.x + b.w } })
            assertTrue(n.x >= outer.x && n.x + n.w <= outer.x + outer.w && n.y >= outer.y && n.y + n.h <= outer.y + outer.h)
    }

    @Test fun `classDef, class, style and triple colons colour nodes, what is not understood is left`() {
        val f = flow("""
            flowchart LR
              A:::hot --> B
              classDef hot fill:#f96,stroke:#333,stroke-width:4px
              style B fill:#bbf,color:#fff
              linkStyle 0 stroke:#ff3
              click A callback
        """.trimIndent())
        assertEquals(0xFFFF9966.toInt(), f.nodes["A"]!!.style.fill)
        assertEquals(0xFF333333.toInt(), f.nodes["A"]!!.style.stroke)
        assertEquals(4f, f.nodes["A"]!!.style.strokeWidth)
        assertEquals(0xFFBBBBFF.toInt(), f.nodes["B"]!!.style.fill)
        assertEquals(0xFFFFFFFF.toInt(), f.nodes["B"]!!.style.color)
    }

    @Test fun `a cycle is laid out, layers by the order written, no node over another, every edge drawn`() {
        val f = flow("flowchart TD\n A --> B --> C --> A\n C --> D\n D --> B\n B --> B")
        val s = FlowLayout(f, 16f, m).layout()
        val nodes = nodeBoxes(s)
        assertEquals(4, nodes.size)
        apart(nodes)
        assertEquals(6, s.marks.filterIsInstance<Stroke>().size)
        // Top to bottom: A above B above C above D.
        fun top(label: String) = s.marks.filterIsInstance<Words>().first { it.lines == listOf(label) }.y
        assertTrue(top("A") < top("B") && top("B") < top("C") && top("C") < top("D"))
        assertTrue(s.w.isFinite() && s.h.isFinite() && s.w > 0 && s.h > 0)
        // The same each time.
        val again = FlowLayout(flow("flowchart TD\n A --> B --> C --> A\n C --> D\n D --> B\n B --> B"), 16f, m).layout()
        assertEquals(s.w, again.w); assertEquals(s.h, again.h)
    }

    @Test fun `left to right lays layers across, edge labels do not cover nodes or one another`() {
        val f = flow("flowchart LR\n A -->|first label| B\n A -->|second label| C\n A -->|third label| D\n B & C & D --> E")
        val s = FlowLayout(f, 16f, m).layout()
        fun box(label: String) = s.marks.filterIsInstance<Words>().first { it.lines == listOf(label) }
        assertTrue(box("A").x < box("B").x && box("B").x < box("E").x)
        // Label backgrounds: apart from each other and from nodes.
        val labels = figures(s).filter { it.fill.ink == Ink.LABEL_BACK }
        assertEquals(3, labels.size)
        apart(labels + nodeBoxes(s))
    }

    @Test fun `every direction gives a picture of its own shape`() {
        for ((d, wide) in listOf("TB" to false, "BT" to false, "LR" to true, "RL" to true)) {
            val s = FlowLayout(flow("flowchart $d\n A --> B --> C --> D"), 16f, m).layout()
            assertEquals(wide, s.w > s.h, "$d: ${s.w} x ${s.h}")
        }
    }

    @Test fun `a picture too wide is made smaller to fit, never larger`() {
        val wide = MermaidLayout.layout("flowchart LR\n" + (1..12).joinToString("\n") { " N$it --> N${it + 1}" }, 400f, 16f, m).scene!!
        assertTrue(wide.w <= 400.01f, "${wide.w}")
        val small = MermaidLayout.layout("flowchart LR\n A --> B", 4000f, 16f, m).scene!!
        assertEquals(FlowLayout(flow("flowchart LR\n A --> B"), 16f, m).layout().w, small.w)
        assertTrue(wide.fit(0f, 50f).h <= 50.01f)
    }

    // ── Sequence diagrams ──

    @Test fun `participants and actors with aliases, every arrow, notes, frames`() {
        val d = seq("""
            sequenceDiagram
              autonumber
              participant A as Alice
              actor B as Bob
              A->>B: Hello Bob
              B-->>A: Hi
              A->B: plain
              A-->B: dotted
              A-xB: lost
              A-)B: async
              loop Every minute
                B->>B: think
              end
              alt is sick
                B->>A: Not so good
              else is well
                B->>A: Fine
              end
              opt extra
                Note right of B: a note
              end
              Note over A,B: shared
              Note left of A: left
              C->>A: implicit
        """.trimIndent())
        assertEquals(listOf("A", "B", "C"), d.participants.keys.toList())
        assertEquals("Alice", d.participants["A"]!!.label)
        assertTrue(d.participants["B"]!!.actor)
        val msgs = d.steps.filterIsInstance<Message>()
        assertEquals(listOf(Head.ARROW, Head.ARROW, Head.NONE, Head.NONE, Head.CROSS, Head.OPEN), msgs.take(6).map { it.head })
        assertEquals(listOf(Arrow.SOLID, Arrow.DOTTED, Arrow.SOLID, Arrow.DOTTED), msgs.take(4).map { it.arrow })
        assertEquals("Hello Bob", msgs[0].text)
        assertEquals(listOf("loop", "alt", "opt"), d.steps.filterIsInstance<FrameStart>().map { it.kind })
        assertEquals(listOf("else"), d.steps.filterIsInstance<FramePart>().map { it.kind })
        assertEquals(3, d.steps.filterIsInstance<FrameEnd>().size)
        assertEquals(listOf(Side.RIGHT, Side.OVER, Side.LEFT), d.steps.filterIsInstance<Note>().map { it.side })
        assertEquals(listOf("A", "B"), d.steps.filterIsInstance<Note>()[1].over)
        assertTrue(d.autonumber)
        // Laid out: heads at top and foot, a line per message, the frames.
        val s = SequenceLayout(d, 16f, m, 900f).layout()
        assertTrue(s.w <= 900.01f || s.w > 0)
        // (Each message a line of its own: not a lifeline, nor a frame's divider.)
        assertEquals(msgs.size, s.marks.filterIsInstance<Stroke>().count { it.paint.ink != Ink.ACTOR && it.paint.ink != Ink.FRAME })
        assertTrue(s.marks.filterIsInstance<Words>().any { it.lines.first().startsWith("1. Hello") })
    }

    @Test fun `columns spread evenly to the width there is, and words wrap when it is narrow`() {
        val src = "sequenceDiagram\n A->>B: a long message that says a great deal about very little\n B->>C: ok"
        val wide = SequenceLayout(seq(src), 16f, m, 2000f).layout()
        val narrow = SequenceLayout(seq(src), 16f, m, 360f).layout()
        fun xs(s: Scene) = s.marks.filterIsInstance<Stroke>().filter { it.dashed && it.paint.ink == Ink.ACTOR }.map { it.points[0] }
        val w = xs(wide)
        assertEquals(3, w.size)
        assertEquals(w[1] - w[0], w[2] - w[1], 0.01f)
        assertTrue(narrow.w < wide.w)
        assertTrue(narrow.marks.filterIsInstance<Words>().any { it.lines.size > 1 }, "wrapped")
    }

    // ── Errors and limits ──

    @Test fun `errors say their line`() {
        val p = Mermaid.parse("flowchart TD\n  A --> B\n  this is not mermaid ???\n  B --> C")
        assertFalse(p.ok)
        assertEquals(3, p.errors.single().line)
        assertTrue(Mermaid.parse("pie title Pets\n \"Dogs\" : 3").ok)
        assertEquals(1, Mermaid.parse("zenuml\n A.b()").errors.single().line)
        assertTrue("not a kind of diagram" in Mermaid.parse("zenuml\n").errors.single().message)
        val open = Mermaid.parse("flowchart TD\n A\n subgraph one\n  B\n")
        assertEquals(3, open.errors.single().line)
        assertEquals(3, Mermaid.parse("sequenceDiagram\n A->>B: hi\n loop forever\n A->>B: again\n").errors.single().line)
        assertEquals(2, Mermaid.parse("sequenceDiagram\n end\n").errors.single().line)
        assertEquals(2, Mermaid.parse("sequenceDiagram\n A->>B hello\n Note over: x").errors.first().line)
        assertEquals(1, Mermaid.parse("flowchart sideways\n A --> B").errors.single().line)
        assertEquals(1, Mermaid.parse("   \n").errors.single().line)
        assertNull(MermaidLayout.layout("flowchart TD\n A -->", 500f, 16f, m).scene)
    }

    @Test fun `what is too big is refused, quickly, and the largest allowed is laid out in time`() {
        val t0 = System.nanoTime()
        assertTrue("too long" in Mermaid.parse("flowchart TD\n" + "A --> B\n".repeat(Limits.SOURCE)).errors.single().message)
        assertTrue("too long" in Mermaid.parse("flowchart TD\n" + "\n".repeat(Limits.LINES + 5)).errors.single().message)
        val many = "flowchart TD\n" + (0..Limits.NODES + 5).joinToString("\n") { "n$it" }
        assertTrue(Mermaid.parse(many).errors.any { "too many nodes" in it.message })
        val edges = "flowchart TD\n" + (0 until Limits.EDGES + 5).joinToString("\n") { "a${it % 20} --> b${it % 23}" }
        assertTrue(Mermaid.parse(edges).errors.any { "too many edges" in it.message })
        val deep = "flowchart TD\n" + (0..Limits.DEPTH + 2).joinToString("\n") { "subgraph s$it" } + "\nA\n" + "end\n".repeat(Limits.DEPTH + 3)
        assertTrue(Mermaid.parse(deep).errors.any { "too deep" in it.message })
        assertTrue(Mermaid.parse("sequenceDiagram\n" + (0..Limits.PARTICIPANTS + 2).joinToString("\n") { "participant p$it" }).errors.any { "too many participants" in it.message })
        assertTrue(Mermaid.parse("sequenceDiagram\n" + "A->>B: x\n".repeat(Limits.MESSAGES + 3)).errors.any { "too many messages" in it.message })
        // The most allowed: a long chain, a dense web, all within seconds.
        MermaidLayout.layout("flowchart TD\n" + (0 until Limits.NODES - 1).joinToString("\n") { "n$it --> n${it + 1}" }, 800f, 16f, m).scene!!
        val dense = "flowchart LR\n" + (0 until Limits.EDGES).joinToString("\n") { "k${it % 40} --> k${(it * 7 + 3) % 40}" }
        val s = MermaidLayout.layout(dense, 800f, 16f, m).scene
        assertNotNull(s)
        MermaidLayout.layout("sequenceDiagram\n" + (0 until Limits.MESSAGES).joinToString("\n") { "p${it % 30}->>p${(it + 1) % 30}: message $it" }, 800f, 16f, m).scene!!
        val secs = (System.nanoTime() - t0) / 1e9
        assertTrue(secs < 20, "took $secs s")
        // Labels too long are cut.
        assertTrue(flow("flowchart TD\n A[\"${"x".repeat(5000)}\"]").nodes["A"]!!.label.length <= Limits.LABEL)
    }

    @Test fun `the cache gives the same scene back for the same source, width and size`() {
        val c = SceneCache()
        val a = c.get("flowchart TD\n A --> B", 500f, 16f, m)
        assertTrue(a === c.get("flowchart TD\n A --> B", 500f, 16f, m))
        assertFalse(a === c.get("flowchart TD\n A --> B", 400f, 16f, m))
    }

    @Test fun `a document is written, with its drawing`() {
        val (bytes, errors) = mermaidToRc("flowchart LR\n A[Hello] -->|to| B((World))\n subgraph g [Group]\n B\n end", 600f, 16f, Theme.LIGHT, m)
        assertTrue(errors.isEmpty())
        assertTrue(bytes!!.size > 200)
        val (none, why) = mermaidToRc("flowchart LR\n A --> ", 600f)
        assertNull(none)
        assertEquals(2, why.single().line)
    }
}
