package dev.kobento.mermaid

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

// Plans and histories: Gantt charts, timelines, user journeys, kanban boards and git graphs.

private fun box(x: Float, y: Float, w: Float, h: Float, fill: Paint, stroke: Paint = fill, width: Float = 0f, shape: Shape = Shape.RECT) = Figure(shape, x, y, w, h, fill, stroke, width)
private fun line(vararg p: Float, paint: Paint, width: Float, dashed: Boolean = false) = Stroke(p, false, paint, width, dashed, Head.NONE, Head.NONE)

// ── Gantt ──

class Gantt : Diagram() {
    class Task(val name: String, val section: String, val start: Long, val end: Long, val tags: Set<String>, val id: String?)
    val tasks = ArrayList<Task>()
    val sections = ArrayList<String>()
    var axisFormat = "%Y-%m-%d"
    var timed = false
}

internal class GanttReader(lines: List<String>, first: Int) : Reader(lines, first) {
    private var format = "YYYY-MM-DD"
    private var parser: DateTimeFormatter = pattern(format)
    private val ends = HashMap<String, Long>()
    private val starts = HashMap<String, Long>()
    private var excludeWeekends = false

    /** A dayjs date format (YYYY-MM-DD HH:mm…) as a formatter (what it does not know, as it is). */
    private fun pattern(f: String): DateTimeFormatter {
        val b = DateTimeFormatterBuilder().parseCaseInsensitive()
        var i = 0
        val tokens = listOf("YYYY" to "uuuu", "YY" to "uu", "MMMM" to "MMMM", "MMM" to "MMM", "MM" to "MM", "M" to "M", "DD" to "dd", "D" to "d",
            "HH" to "HH", "H" to "H", "hh" to "hh", "h" to "h", "mm" to "mm", "m" to "m", "ss" to "ss", "s" to "s", "A" to "a", "a" to "a")
        while (i < f.length) {
            val t = tokens.firstOrNull { f.startsWith(it.first, i) }
            if (t != null) { b.appendPattern(t.second); i += t.first.length; continue }
            b.appendLiteral(f[i]); i++
        }
        return b.parseDefaulting(ChronoField.HOUR_OF_DAY, 0).toFormatter(Locale.ENGLISH)
    }

    private fun date(s: String): Long? {
        val t = s.trim()
        if (format == "X") return t.toLongOrNull()?.times(1000)
        if (format == "x") return t.toLongOrNull()
        return try { LocalDateTime.parse(t, parser).toInstant(ZoneOffset.UTC).toEpochMilli() }
        catch (_: Exception) { try { LocalDate.parse(t).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() } catch (_: Exception) { null } }
    }

    /** 3d, 2w, 4h, 30m, 1.5d: in milliseconds. */
    private fun duration(s: String): Long? {
        val m = Regex("""^([0-9.]+)\s*(ms|s|m|h|d|w|M|y)$""").matchEntire(s.trim()) ?: return null
        val n = m.groupValues[1].toDoubleOrNull() ?: return null
        val unit = when (m.groupValues[2]) { "ms" -> 1L; "s" -> 1000L; "m" -> 60_000L; "h" -> 3_600_000L; "d" -> DAY; "w" -> DAY * 7; "M" -> DAY * 30; else -> DAY * 365 }
        return (n * unit).toLong()
    }

    /** [from] moved on by [len] days that are not weekends (when they are excluded). */
    private fun add(from: Long, len: Long): Long {
        if (!excludeWeekends || len % DAY != 0L) return from + len
        var at = from
        var days = len / DAY
        while (days > 0) {
            at += DAY
            val dow = Instant.ofEpochMilli(at - DAY).atZone(ZoneOffset.UTC).dayOfWeek
            if (dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY) days--
        }
        return at
    }

    override fun read(): Parsed {
        val d = Gantt()
        var section = ""
        var last: Long? = null
        for ((_, t) in body()) {
            val w = t.substringBefore(' ')
            val rest = t.substringAfter(' ', "").trim()
            when (w) {
                "title" -> { d.title = Mermaid.label(rest); continue }
                "dateFormat" -> { format = rest; parser = pattern(rest); d.timed = Regex("[Hhms]").containsMatchIn(rest); continue }
                "axisFormat" -> { d.axisFormat = rest; continue }
                "excludes" -> { if ("weekends" in rest) excludeWeekends = true; continue }
                "section" -> { section = Mermaid.label(rest); if (section !in d.sections) d.sections.add(section); continue }
                "todayMarker", "tickInterval", "includes", "weekday", "weekend", "displayMode", "inclusiveEndDates", "topAxis", "click", "accTitle:", "accDescr:", "accTitle", "accDescr" -> continue
            }
            val colon = t.indexOf(':')
            if (colon < 0) { err("a task is “Name : [tags,] [id,] start, end”"); continue }
            val name = Mermaid.label(t.substring(0, colon).trim())
            val parts = t.substring(colon + 1).split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            val tags = LinkedHashSet<String>()
            while (parts.isNotEmpty() && parts[0] in TAGS) tags.add(parts.removeAt(0))
            // (What is left: [id,] start, end; or [id,] end; or start, end.)
            var id: String? = null
            if (parts.size >= 3 || (parts.size == 2 && !isStart(parts[0]) && !isEnd(parts[0]))) id = parts.removeAt(0)
            val start: Long? = when {
                parts.size >= 2 -> start(parts[0], last)
                else -> last ?: run { err("the first task needs a start date"); null }
            }
            if (start == null) { if (errors.isEmpty()) err("not a start: “${parts.firstOrNull()}”"); continue }
            val endText = parts.lastOrNull() ?: "1d"
            val end = when {
                tags.contains("milestone") && duration(endText) != null -> start
                duration(endText) != null -> add(start, duration(endText)!!)
                endText.startsWith("until ") -> endText.removePrefix("until ").trim().split(Regex("""\s+""")).mapNotNull { starts[it] }.minOrNull()
                else -> date(endText)
            } ?: run { err("not an end: “$endText”"); continue }
            if (d.tasks.size >= Limits.NODES) { err("too many tasks (more than ${Limits.NODES})"); break }
            if (section.isNotEmpty() && section !in d.sections) d.sections.add(section)
            d.tasks.add(Gantt.Task(name, section, start, max(end, start), tags, id))
            if (id != null) { ends[id] = max(end, start); starts[id] = start }
            last = max(end, start)
        }
        if (errors.isEmpty() && d.tasks.isEmpty()) err("no tasks")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }

    private fun isStart(s: String) = s.startsWith("after ") || date(s) != null
    private fun isEnd(s: String) = duration(s) != null || s.startsWith("until ")

    private fun start(s: String, last: Long?): Long? {
        if (s.startsWith("after ")) {
            val ids = s.removePrefix("after ").trim().split(Regex("""\s+"""))
            return ids.mapNotNull { ends[it] }.maxOrNull() ?: run { err("“after” a task not (yet) known: “${ids.joinToString(" ")}”"); null }
        }
        return date(s) ?: last
    }

    companion object {
        const val DAY = 86_400_000L
        val TAGS = setOf("done", "active", "crit", "milestone", "vert")
    }
}

/** A time as strftime writes it (%Y-%m-%d, %b %e, %H:%M…). */
private fun strftime(f: String, ms: Long): String {
    val t = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC)
    val sb = StringBuilder()
    var i = 0
    while (i < f.length) {
        if (f[i] != '%' || i + 1 >= f.length) { sb.append(f[i]); i++; continue }
        val c = f[i + 1]
        sb.append(when (c) {
            'Y' -> "%04d".format(t.year); 'y' -> "%02d".format(t.year % 100); 'm' -> "%02d".format(t.monthValue); 'd' -> "%02d".format(t.dayOfMonth)
            'e' -> "${t.dayOfMonth}"; 'H' -> "%02d".format(t.hour); 'I' -> "%02d".format((t.hour + 11) % 12 + 1); 'M' -> "%02d".format(t.minute)
            'S' -> "%02d".format(t.second); 'p' -> if (t.hour < 12) "AM" else "PM"
            'b' -> t.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH); 'B' -> t.month.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
            'a' -> t.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH); 'A' -> t.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
            'j' -> "%03d".format(t.dayOfYear); 'U', 'W', 'V' -> "%02d".format(t.get(java.time.temporal.IsoFields.WEEK_OF_WEEK_BASED_YEAR)); '%' -> "%"
            else -> "%$c"
        })
        i += 2
    }
    return sb.toString()
}

internal fun layoutGantt(d: Gantt, em: Float, m: Metrics, maxW: Float): Scene {
    val day = GanttReader.DAY
    val t0 = d.tasks.minOf { it.start }
    val t1 = d.tasks.maxOf { it.end }.let { if (it <= t0) t0 + day else it }
    val small = em * 0.8f
    val nameW = min(d.tasks.maxOf { m.width(it.name, small, false) } + em, em * 14f)
    val secW = if (d.sections.isEmpty()) 0f else min(d.sections.maxOf { m.width(it, small, true) } + em, em * 9f)
    val chartW = ((if (maxW > 0f) maxW else em * 40f) - nameW - secW - em * 2f).coerceIn(em * 14f, em * 40f)
    val rowH = em * 1.6f
    val axisH = em * 1.6f
    fun x(t: Long) = secW + nameW + ((t - t0).toDouble() / (t1 - t0) * chartW).toFloat()
    val marks = ArrayList<Mark>()
    // Rows: by section, in the order written.
    val ordered = if (d.sections.isEmpty()) d.tasks else d.sections.flatMap { s -> d.tasks.filter { it.section == s } } + d.tasks.filter { it.section.isEmpty() }
    val top = axisH
    val h = ordered.size * rowH
    // Section bands, each its colour, its name at its left.
    for ((si, s) in d.sections.withIndex()) {
        val rows = ordered.withIndex().filter { it.value.section == s }.map { it.index }
        if (rows.isEmpty()) continue
        val y0 = top + rows.first() * rowH; val y1 = top + (rows.last() + 1) * rowH
        marks.add(box(0f, y0, secW + nameW + chartW, y1 - y0, Paint(Ink.series(si), alpha = 0.12f)))
        val ls = wrap(s, small, secW - em * 0.5f, m, true)
        marks.add(Words(ls, em * 0.3f, (y0 + y1) / 2 - ls.size * small * LINE / 2, small, Paint(Ink.TEXT), bold = true, left = true))
    }
    // Ticks: a round step of time, about one per 5 em.
    val span = t1 - t0
    val want = span / max(1f, chartW / (em * 5f))
    val steps = listOf(60_000L, 300_000L, 900_000L, 3_600_000L, 6 * 3_600_000L, day, 2 * day, 7 * day, 14 * day, 30 * day, 91 * day, 182 * day, 365 * day)
    val step = steps.firstOrNull { it >= want } ?: 365 * day
    var t = (t0 / step) * step
    if (t < t0) t += step
    val fmt = if (d.axisFormat == "%Y-%m-%d" && step < day) "%H:%M" else d.axisFormat
    while (t <= t1 && marks.size < 4000) {
        val tx = x(t)
        marks.add(line(tx, top, tx, top + h, paint = Paint(Ink.GRID), width = em * 0.05f))
        marks.add(Words(listOf(strftime(fmt, t)), tx, top - axisH + em * 0.2f, em * 0.72f, Paint(Ink.SOFT)))
        t += step
    }
    for ((i, task) in ordered.withIndex()) {
        val y = top + i * rowH
        val si = d.sections.indexOf(task.section).coerceAtLeast(0)
        marks.add(Words(listOf(task.name), secW + em * 0.3f, y + (rowH - small * LINE) / 2, small, Paint(Ink.TEXT), left = true))
        val crit = "crit" in task.tags
        if ("milestone" in task.tags) {
            val s = rowH * 0.7f
            marks.add(Figure(Shape.DIAMOND, x(task.start) - s / 2, y + (rowH - s) / 2, s, s, Paint(if (crit) Ink.C3 else Ink.EDGE), Paint(Ink.EDGE), em * 0.05f))
            continue
        }
        val fill = when {
            crit -> Paint(Ink.C3)
            "done" in task.tags -> Paint(Ink.GRID)
            "active" in task.tags -> Paint(Ink.series(si))
            else -> Paint(Ink.series(si), alpha = 0.7f)
        }
        val bx = x(task.start); val bw = max(x(task.end) - bx, em * 0.3f)
        marks.add(Figure(Shape.ROUND, bx, y + rowH * 0.18f, bw, rowH * 0.64f, fill, if ("active" in task.tags) Paint(Ink.NODE_LINE) else fill, if ("active" in task.tags) em * 0.1f else 0f))
    }
    marks.add(line(secW + nameW, top, secW + nameW + chartW, top, paint = Paint(Ink.EDGE), width = em * 0.06f))
    return normalized(marks, em, m)
}

// ── Timeline ──

class Timeline : Diagram() {
    class Period(val name: String, val section: String, val events: MutableList<String>)
    val periods = ArrayList<Period>()
    val sections = ArrayList<String>()
}

internal class TimelineReader(lines: List<String>, first: Int) : Reader(lines, first) {
    override fun read(): Parsed {
        val d = Timeline()
        var section = ""
        for ((_, t) in body()) {
            when {
                t.startsWith("title ") -> d.title = Mermaid.label(t.removePrefix("title").trim())
                t.startsWith("section ") -> { section = Mermaid.label(t.removePrefix("section").trim()); d.sections.add(section) }
                t.startsWith(":") -> d.periods.lastOrNull()?.events?.addAll(t.split(':').drop(1).map { Mermaid.label(it.trim()) }.filter { it.isNotEmpty() }) ?: err("an event with no period before it")
                t.startsWith("acc") -> {}
                else -> {
                    val p = t.split(Regex("""\s+:\s*|\s*:\s+"""))
                    if (d.periods.size >= Limits.NODES) { err("too many periods"); break }
                    d.periods.add(Timeline.Period(Mermaid.label(p[0]), section, p.drop(1).map { Mermaid.label(it.trim()) }.filter { it.isNotEmpty() }.toMutableList()))
                }
            }
        }
        if (errors.isEmpty() && d.periods.isEmpty()) err("no periods")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }
}

internal fun layoutTimeline(d: Timeline, em: Float, m: Metrics): Scene {
    val colW = em * 9f
    val small = em * 0.82f
    val marks = ArrayList<Mark>()
    val secH = if (d.sections.isEmpty()) 0f else em * 2f
    val periodH = d.periods.maxOf { wrap(it.name, em, colW - em, m, true).size } * em * LINE + em
    val lineY = secH + periodH + em * 1.2f
    // Sections over their periods.
    for ((si, s) in d.sections.withIndex()) {
        val cols = d.periods.withIndex().filter { it.value.section == s }.map { it.index }
        if (cols.isEmpty()) continue
        val x0 = cols.first() * colW + em * 0.2f; val x1 = (cols.last() + 1) * colW - em * 0.2f
        marks.add(box(x0, 0f, x1 - x0, secH - em * 0.3f, Paint(Ink.series(si)), shape = Shape.ROUND))
        marks.add(Words(listOf(s), (x0 + x1) / 2, (secH - em * 0.3f) / 2 - small * 0.65f, small, Paint(Ink.ON_C), bold = true))
    }
    marks.add(Stroke(floatArrayOf(0f, lineY, d.periods.size * colW, lineY), false, Paint(Ink.EDGE), em * 0.1f, false, Head.ARROW, Head.NONE))
    for ((i, p) in d.periods.withIndex()) {
        val cx = i * colW + colW / 2
        val si = if (p.section.isEmpty()) i else d.sections.indexOf(p.section)
        val ls = wrap(p.name, em, colW - em, m, true)
        val ph = ls.size * em * LINE + em * 0.6f
        marks.add(box(cx - colW / 2 + em * 0.3f, secH + periodH - ph, colW - em * 0.6f, ph, Paint(Ink.series(si), alpha = 0.85f), shape = Shape.ROUND))
        marks.add(Words(ls, cx, secH + periodH - ph + em * 0.3f, em, Paint(Ink.ON_C), bold = true))
        marks.add(line(cx, secH + periodH, cx, lineY, paint = Paint(Ink.EDGE), width = em * 0.06f))
        marks.add(Figure(Shape.CIRCLE, cx - em * 0.3f, lineY - em * 0.3f, em * 0.6f, em * 0.6f, Paint(Ink.series(si)), Paint(Ink.EDGE), em * 0.06f))
        var y = lineY + em * 1.0f
        for (e in p.events) {
            val es = wrap(e, small, colW - em * 1.2f, m)
            val eh = es.size * small * LINE + em * 0.5f
            marks.add(line(cx, y - em * 0.6f, cx, y, paint = Paint(Ink.GRID), width = em * 0.05f))
            marks.add(box(cx - colW / 2 + em * 0.5f, y, colW - em, eh, Paint(Ink.series(si), alpha = 0.25f), Paint(Ink.series(si)), em * 0.06f, Shape.ROUND))
            marks.add(Words(es, cx, y + em * 0.25f, small, Paint(Ink.TEXT)))
            y += eh + em * 0.6f
        }
    }
    return normalized(marks, em, m)
}

// ── User journeys ──

class Journey : Diagram() {
    class Task(val name: String, val score: Int, val actors: List<String>, val section: String)
    val tasks = ArrayList<Task>()
    val sections = ArrayList<String>()
}

internal class JourneyReader(lines: List<String>, first: Int) : Reader(lines, first) {
    override fun read(): Parsed {
        val d = Journey()
        var section = ""
        for ((_, t) in body()) {
            when {
                t.startsWith("title ") -> d.title = Mermaid.label(t.removePrefix("title").trim())
                t.startsWith("section ") -> { section = Mermaid.label(t.removePrefix("section").trim()); d.sections.add(section) }
                t.startsWith("acc") -> {}
                else -> {
                    val p = t.split(':')
                    if (p.size < 2) { err("a task is “Name: score: actors”"); continue }
                    val score = p[1].trim().toIntOrNull()?.coerceIn(1, 5) ?: run { err("a score is from 1 to 5"); continue }
                    if (d.tasks.size >= Limits.NODES) { err("too many tasks"); break }
                    d.tasks.add(Journey.Task(Mermaid.label(p[0].trim()), score, p.getOrElse(2) { "" }.split(',').map { it.trim() }.filter { it.isNotEmpty() }, section))
                }
            }
        }
        if (errors.isEmpty() && d.tasks.isEmpty()) err("no tasks")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }
}

internal fun layoutJourney(d: Journey, em: Float, m: Metrics): Scene {
    val colW = em * 8f
    val small = em * 0.8f
    val marks = ArrayList<Mark>()
    val actors = d.tasks.flatMap { it.actors }.distinct()
    val secH = if (d.sections.isEmpty()) 0f else em * 2f
    val cardH = d.tasks.maxOf { wrap(it.name, small, colW - em * 1.2f, m).size } * small * LINE + em * 0.9f
    // Where a score sits: 5 at the top, 1 at the bottom.
    val faceTop = secH + cardH + em * 1.5f
    val faceStep = em * 1.3f
    // Actors: a dot of their colour, their name, to the left.
    for ((ai, a) in actors.withIndex()) {
        marks.add(Figure(Shape.CIRCLE, -em * 7.5f, ai * em * 1.4f + em * 0.2f, em * 0.8f, em * 0.8f, Paint(Ink.series(ai + 3)), Paint(Ink.series(ai + 3)), 0f))
        marks.add(Words(listOf(a), -em * 6.3f, ai * em * 1.4f, small, Paint(Ink.TEXT), left = true))
    }
    for ((si, s) in d.sections.withIndex()) {
        val cols = d.tasks.withIndex().filter { it.value.section == s }.map { it.index }
        if (cols.isEmpty()) continue
        val x0 = cols.first() * colW + em * 0.2f; val x1 = (cols.last() + 1) * colW - em * 0.2f
        marks.add(box(x0, 0f, x1 - x0, secH - em * 0.3f, Paint(Ink.series(si)), shape = Shape.ROUND))
        marks.add(Words(listOf(s), (x0 + x1) / 2, (secH - em * 0.3f) / 2 - small * 0.65f, small, Paint(Ink.ON_C), bold = true))
    }
    val bottom = faceTop + faceStep * 4 + em * 1.2f
    val trail = ArrayList<Float>()
    for ((i, t) in d.tasks.withIndex()) {
        val cx = i * colW + colW / 2
        val si = d.sections.indexOf(t.section).coerceAtLeast(0)
        val ls = wrap(t.name, small, colW - em * 1.2f, m)
        marks.add(box(cx - colW / 2 + em * 0.3f, secH, colW - em * 0.6f, cardH, Paint(Ink.series(si), alpha = 0.3f), Paint(Ink.series(si)), em * 0.06f, Shape.ROUND))
        marks.add(Words(ls, cx, secH + em * 0.45f, small, Paint(Ink.TEXT)))
        marks.add(line(cx, secH + cardH, cx, bottom, paint = Paint(Ink.GRID), width = em * 0.05f, dashed = true))
        // Its score: a face, high for a good one, red to green.
        val fy = faceTop + (5 - t.score) * faceStep
        val face = when (t.score) { 1, 2 -> Ink.C3; 3 -> Ink.C1; else -> Ink.C2 }
        val r = em * 0.55f
        marks.add(Figure(Shape.CIRCLE, cx - r, fy - r, r * 2, r * 2, Paint(face), Paint(Ink.EDGE), em * 0.06f))
        marks.add(Figure(Shape.CIRCLE, cx - r * 0.45f - em * 0.06f, fy - r * 0.35f, em * 0.12f, em * 0.12f, Paint(Ink.EDGE), Paint(Ink.EDGE), 0f))
        marks.add(Figure(Shape.CIRCLE, cx + r * 0.45f - em * 0.06f, fy - r * 0.35f, em * 0.12f, em * 0.12f, Paint(Ink.EDGE), Paint(Ink.EDGE), 0f))
        val bend = (t.score - 3) * r * 0.12f
        marks.add(Stroke(floatArrayOf(cx - r * 0.45f, fy + r * 0.3f, cx - r * 0.15f, fy + r * 0.3f + bend * 2, cx + r * 0.15f, fy + r * 0.3f + bend * 2, cx + r * 0.45f, fy + r * 0.3f), true, Paint(Ink.EDGE), em * 0.06f, false, Head.NONE, Head.NONE))
        trail.add(cx); trail.add(fy)
        // Its actors: their dots under it.
        for ((k, a) in t.actors.withIndex()) {
            val ai = actors.indexOf(a)
            marks.add(Figure(Shape.CIRCLE, cx - t.actors.size * em * 0.45f + k * em * 0.9f, bottom - em * 0.5f, em * 0.7f, em * 0.7f, Paint(Ink.series(ai + 3)), Paint(Ink.BACK), em * 0.05f))
        }
    }
    marks.add(0, Stroke(trail.toFloatArray(), false, Paint(Ink.GRID), em * 0.08f, false, Head.NONE, Head.NONE))
    return normalized(marks, em, m)
}

// ── Kanban ──

class Kanban : Diagram() {
    class Card(val text: String, val meta: Map<String, String>)
    class Column(val title: String, val cards: MutableList<Card>)
    val columns = ArrayList<Column>()
}

internal class KanbanReader(lines: List<String>, first: Int) : Reader(lines, first) {
    /** id[Text]@{ key: value, … }: its text and what it says of itself. */
    private fun item(s: String): Pair<String, Map<String, String>> {
        val meta = HashMap<String, String>()
        var t = s
        Regex("""@\{(.*)}$""").find(t)?.let { m ->
            for (p in Regex("""(\w+)\s*:\s*('[^']*'|"[^"]*"|[^,]*)""").findAll(m.groupValues[1])) meta[p.groupValues[1]] = unq(p.groupValues[2])
            t = t.removeSuffix(m.value).trim()
        }
        val text = Regex("""^[\w-]*\s*\[(.*)]$""").matchEntire(t)?.groupValues?.get(1) ?: t
        return Mermaid.label(text) to meta
    }

    override fun read(): Parsed {
        val d = Kanban()
        for (col in indentTree(this, Limits.NODES)) {
            no = col.line
            val (title, _) = item(col.text)
            val c = Kanban.Column(title, ArrayList())
            fun cards(n: Indented) { val (text, meta) = item(n.text); c.cards.add(Kanban.Card(text, meta)); n.children.forEach { cards(it) } }
            col.children.forEach { cards(it) }
            d.columns.add(c)
        }
        if (errors.isEmpty() && d.columns.isEmpty()) err("no columns")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }
}

internal fun layoutKanban(d: Kanban, em: Float, m: Metrics): Scene {
    val colW = em * 11f
    val small = em * 0.85f
    val marks = ArrayList<Mark>()
    var bottom = 0f
    val cardsAt = ArrayList<Pair<Int, Float>>()
    for ((i, c) in d.columns.withIndex()) {
        val x = i * (colW + em * 0.8f)
        var y = em * 2.2f
        for (card in c.cards) {
            val ls = wrap(card.text, small, colW - em * 2f, m)
            val meta = listOfNotNull(card.meta["ticket"], card.meta["assigned"]?.let { "@$it" }).joinToString("  ")
            val h = ls.size * small * LINE + em * 0.9f + (if (meta.isNotEmpty()) em * 0.8f * LINE else 0f)
            marks.add(box(x + em * 0.5f, y, colW - em, h, Paint(Ink.NODE), Paint(Ink.NODE_LINE), em * 0.06f, Shape.ROUND))
            val prio = card.meta["priority"]?.lowercase()
            val pc = when (prio) { "very high" -> Ink.C3; "high" -> Ink.C1; "low" -> Ink.C2; "very low" -> Ink.C5; else -> null }
            if (pc != null) marks.add(box(x + em * 0.5f, y + em * 0.2f, em * 0.25f, h - em * 0.4f, Paint(pc)))
            marks.add(Words(ls, x + em * 1.0f, y + em * 0.45f, small, Paint(Ink.TEXT), left = true))
            if (meta.isNotEmpty()) marks.add(Words(listOf(meta), x + em * 1.0f, y + em * 0.45f + ls.size * small * LINE, em * 0.72f, Paint(Ink.SOFT), left = true))
            y += h + em * 0.5f
        }
        bottom = max(bottom, y)
        cardsAt.add(i to x)
    }
    // Columns behind their cards, each headed by its title.
    val back = ArrayList<Mark>()
    for ((i, x) in cardsAt) {
        back.add(box(x, 0f, colW, bottom + em * 0.3f, Paint(Ink.GROUP), Paint(Ink.GROUP_LINE), em * 0.05f, Shape.ROUND))
        back.add(Words(listOf("${d.columns[i].title}  ${d.columns[i].cards.size}"), x + em * 0.6f, em * 0.55f, em * 0.9f, Paint(Ink.TEXT), bold = true, left = true))
    }
    return normalized(back + marks, em, m)
}

// ── Git graphs ──

class GitGraph : Diagram() {
    class Commit(val id: String, val shown: Boolean, val branch: String, val parents: List<String>, val tag: String, val type: String, val merge: Boolean)
    val commits = ArrayList<Commit>()
    val branches = ArrayList<String>()
    var vertical = false
}

internal class GitReader(lines: List<String>, first: Int) : Reader(lines, first) {
    override fun read(): Parsed {
        val d = GitGraph()
        val head = lines[first].trim()
        d.vertical = head.contains("TB") || head.contains("BT")
        val tips = LinkedHashMap<String, String?>()
        val order = HashMap<String, Int>()
        tips["main"] = null
        var current = "main"
        var auto = 0
        fun attr(t: String, k: String) = Regex("""\b$k:\s*("[^"]*"|\S+)""").find(t)?.groupValues?.get(1)?.let { unq(it) }
        fun commit(id: String?, parents: List<String>, t: String, merge: Boolean) {
            if (d.commits.size >= Limits.NODES) { err("too many commits"); return }
            val cid = id ?: "c${auto++}"
            d.commits.add(GitGraph.Commit(cid, id != null, current, parents, attr(t, "tag")?.let { Mermaid.label(it) } ?: "", attr(t, "type") ?: "NORMAL", merge))
            tips[current] = cid
        }
        for ((_, t) in body()) {
            val w = t.substringBefore(' ')
            when (w) {
                "commit" -> commit(attr(t, "id"), listOfNotNull(tips[current]), t, false)
                "branch" -> {
                    val name = unq(t.removePrefix("branch").trim().substringBefore(" order:").trim())
                    if (name in tips) { err("branch “$name” already exists"); continue }
                    tips[name] = tips[current]
                    attr(t, "order")?.toIntOrNull()?.let { order[name] = it }
                    current = name
                }
                "checkout", "switch" -> {
                    val name = unq(t.substringAfter(' ').trim())
                    if (name !in tips) { err("no branch “$name”"); continue }
                    current = name
                }
                "merge" -> {
                    val name = unq(t.removePrefix("merge").trim().split(Regex("""\s+""")).first())
                    val from = tips[name] ?: run { err("no commit on “$name” to merge"); null } ?: continue
                    commit(attr(t, "id"), listOfNotNull(tips[current], from), t, true)
                }
                "cherry-pick" -> {
                    val src = attr(t, "id") ?: run { err("cherry-pick needs an id"); null } ?: continue
                    if (d.commits.none { it.id == src }) { err("no commit “$src”"); continue }
                    d.commits.add(GitGraph.Commit("c${auto++}", false, current, listOfNotNull(tips[current], src), "cherry-pick: $src", "CHERRY", false))
                    tips[current] = d.commits.last().id
                }
                else -> if (!w.startsWith("acc") && w != "title") err("not understood: “${t.take(60)}”") else if (w == "title") d.title = Mermaid.label(t.removePrefix("title").trim())
            }
        }
        d.branches.addAll(tips.keys.sortedBy { order[it] ?: (if (it == "main") -1 else 1000 + tips.keys.indexOf(it)) })
        if (errors.isEmpty() && d.commits.isEmpty()) err("no commits")
        return Parsed(if (errors.isEmpty()) d else null, errors)
    }
}

internal fun layoutGit(d: GitGraph, em: Float, m: Metrics): Scene {
    val step = em * 3.2f
    val lane = em * 3f
    val marks = ArrayList<Mark>()
    val at = HashMap<String, Pair<Float, Float>>()
    val nameW = d.branches.maxOf { m.width(it, em * 0.85f, true) } + em * 1.6f
    // (Along: one step a commit, in the order made; across: the branch's lane.)
    fun xy(i: Int, b: Int): Pair<Float, Float> = if (d.vertical) (nameW + b * lane) to (em * 2f + i * step) else (nameW + em + i * step) to (b * lane + em)
    for ((i, c) in d.commits.withIndex()) at[c.id] = xy(i, d.branches.indexOf(c.branch))
    // Lanes: from a branch's first commit (or where it began) to its last.
    for ((b, name) in d.branches.withIndex()) {
        val mine = d.commits.withIndex().filter { it.value.branch == name }
        val (lx, ly) = xy(0, b)
        val label = if (d.vertical) Words(listOf(name), lx, em * 0.2f, em * 0.85f, Paint(Ink.series(b)), bold = true)
            else Words(listOf(name), 0f, ly - em * 0.6f, em * 0.85f, Paint(Ink.series(b)), bold = true, left = true)
        marks.add(label)
        if (mine.isEmpty()) continue
        val (x0, y0) = xy(mine.first().index, b); val (x1, y1) = xy(mine.last().index, b)
        marks.add(line(x0, y0, x1, y1, paint = Paint(Ink.series(b)), width = em * 0.18f))
    }
    // Where commits come from: a curve from a parent on another lane.
    for (c in d.commits) for (p in c.parents) {
        val (px, py) = at[p] ?: continue
        val (cx, cy) = at[c.id]!!
        val pb = d.commits.first { it.id == p }.branch
        if (pb == c.branch) continue
        val color = Paint(Ink.series(d.branches.indexOf(if (c.merge || c.type == "CHERRY") pb else c.branch)))
        val pts = if (d.vertical) floatArrayOf(px, py, px, (py + cy) / 2, cx, (py + cy) / 2, cx, cy) else floatArrayOf(px, py, (px + cx) / 2, py, (px + cx) / 2, cy, cx, cy)
        marks.add(Stroke(pts, true, color, em * 0.14f, c.type == "CHERRY", Head.NONE, Head.NONE))
    }
    for (c in d.commits) {
        val (x, y) = at[c.id]!!
        val color = Paint(Ink.series(d.branches.indexOf(c.branch)))
        val r = em * 0.55f
        when (c.type.uppercase()) {
            "HIGHLIGHT" -> marks.add(box(x - r, y - r, r * 2, r * 2, color, Paint(Ink.EDGE), em * 0.08f))
            "REVERSE" -> { marks.add(Figure(Shape.CIRCLE, x - r, y - r, r * 2, r * 2, color, Paint(Ink.EDGE), em * 0.08f)); marks.add(line(x - r * 0.6f, y - r * 0.6f, x + r * 0.6f, y + r * 0.6f, paint = Paint(Ink.BACK), width = em * 0.1f)); marks.add(line(x - r * 0.6f, y + r * 0.6f, x + r * 0.6f, y - r * 0.6f, paint = Paint(Ink.BACK), width = em * 0.1f)) }
            else -> {
                marks.add(Figure(Shape.CIRCLE, x - r, y - r, r * 2, r * 2, if (c.merge) Paint(Ink.BACK) else color, color, em * 0.16f))
                if (c.merge) marks.add(Figure(Shape.CIRCLE, x - r * 0.45f, y - r * 0.45f, r * 0.9f, r * 0.9f, color, color, 0f))
            }
        }
        if (c.shown) marks.add(if (d.vertical) Words(listOf(c.id), x + r + em * 0.4f, y - em * 0.4f, em * 0.72f, Paint(Ink.SOFT), left = true) else Words(listOf(c.id), x, y + r + em * 0.2f, em * 0.72f, Paint(Ink.SOFT)))
        if (c.tag.isNotEmpty()) {
            val tw = m.width(c.tag, em * 0.72f, false) + em * 0.6f
            val (tx, ty) = if (d.vertical) (x - r - em * 0.4f - tw) to (y - em * 0.55f) else (x - tw / 2) to (y - r - em * 1.5f)
            marks.add(box(tx, ty, tw, em * 1.1f, Paint(Ink.NOTE), Paint(Ink.NOTE_LINE), em * 0.05f, Shape.ROUND))
            marks.add(Words(listOf(c.tag), tx + tw / 2, ty + em * 0.12f, em * 0.72f, Paint(Ink.TEXT)))
        }
    }
    return normalized(marks, em, m)
}
