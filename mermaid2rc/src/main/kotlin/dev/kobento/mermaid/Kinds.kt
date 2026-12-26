package dev.kobento.mermaid

/** Every kind of diagram beyond flowcharts and sequence diagrams: which reader reads it, which layout draws it. */
internal object Kinds {
    /** The kinds this draws, as their first word says (for errors). */
    val NAMES = listOf(
        "flowchart", "sequenceDiagram", "stateDiagram", "classDiagram", "erDiagram", "gantt", "pie", "quadrantChart", "xychart-beta",
        "timeline", "journey", "mindmap", "gitGraph", "sankey-beta", "requirementDiagram", "C4Context", "architecture-beta",
        "block-beta", "packet-beta", "kanban", "radar-beta", "treemap-beta",
    )

    fun read(word: String, lines: List<String>, first: Int): Parsed? {
        val r: Reader = when (word) {
            "stateDiagram", "stateDiagram-v2" -> StateReader(lines, first)
            "classDiagram", "classDiagram-v2" -> ClassReader(lines, first)
            "erDiagram" -> ErReader(lines, first)
            "requirementDiagram" -> RequirementReader(lines, first)
            "C4Context", "C4Container", "C4Component", "C4Dynamic", "C4Deployment" -> C4Reader(lines, first)
            "architecture-beta", "architecture" -> ArchitectureReader(lines, first)
            "pie" -> PieReader(lines, first)
            "quadrantChart" -> QuadrantReader(lines, first)
            "xychart-beta", "xychart" -> XyReader(lines, first)
            "radar-beta", "radar" -> RadarReader(lines, first)
            "sankey-beta", "sankey" -> SankeyReader(lines, first)
            "treemap-beta", "treemap" -> TreemapReader(lines, first)
            "gantt" -> GanttReader(lines, first)
            "timeline" -> TimelineReader(lines, first)
            "journey" -> JourneyReader(lines, first)
            "kanban" -> KanbanReader(lines, first)
            "gitGraph" -> GitReader(lines, first)
            "mindmap" -> MindmapReader(lines, first)
            "block-beta", "block" -> BlockReader(lines, first)
            "packet-beta", "packet" -> PacketReader(lines, first)
            else -> return null
        }
        // (Whatever a reader trips on is an error on its line, never a crash.)
        return try { r.read() } catch (e: RuntimeException) { Parsed(null, listOf(MermaidError(r.no.coerceAtLeast(first + 1), "not understood (${e.message ?: e.javaClass.simpleName})"))) }
    }

    fun layout(d: Diagram, em: Float, m: Metrics, maxW: Float): Scene = when (d) {
        is Pie -> layoutPie(d, em, m)
        is Quadrant -> layoutQuadrant(d, em, m, maxW)
        is XyChart -> layoutXy(d, em, m, maxW)
        is Radar -> layoutRadar(d, em, m)
        is Sankey -> layoutSankey(d, em, m, maxW)
        is Treemap -> layoutTreemap(d, em, m, maxW)
        is Gantt -> layoutGantt(d, em, m, maxW)
        is Timeline -> layoutTimeline(d, em, m)
        is Journey -> layoutJourney(d, em, m)
        is Kanban -> layoutKanban(d, em, m)
        is GitGraph -> layoutGit(d, em, m)
        is Mindmap -> layoutMindmap(d, em, m)
        is BlockDiagram -> layoutBlocks(d, em, m)
        is Packet -> layoutPacket(d, em, m)
        is Flowchart, is Sequence -> error("drawn elsewhere")
    }
}
