package dev.kobento.rcinspector

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operation
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.Container
import androidx.compose.remote.core.operations.layout.LayoutComponent
import androidx.compose.remote.core.operations.layout.modifiers.ComponentModifiers
import androidx.compose.remote.core.serialize.Serializable
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where a value comes from. Every operation of the document is indexed by what it serializes
 * about itself: an operation writes the variable its output field names (`id`, `textId`), and
 * reads the variables it refers to ("@<id>" floats, and `...Id` fields). Readers are also what
 * the state lists as the variable's listeners.
 */
internal object Trace {
    /** Where an operation names the variable it writes (a click's value change: targetValueId). */
    private val OUTPUT_KEYS = listOf("id", "textId", "targetValueId")

    /** RemoteContext's system variables (ID_CONTINUOUS_SEC...), by id. */
    val systemNames: Map<Int, String> by lazy {
        val m = HashMap<Int, String>()
        for (f in RemoteContext::class.java.fields) {
            if (f.name.startsWith("ID_") && f.type == Int::class.javaPrimitiveType && java.lang.reflect.Modifier.isStatic(f.modifiers)) {
                try { m[f.getInt(null)] = f.name.removePrefix("ID_").lowercase() } catch (_: Exception) {}
            }
        }
        m
    }

    class Entry(val op: Operation, val json: JSONObject, val owner: Component?)

    /** Every non-component operation of the document, with what it serializes to. */
    fun index(p: PlayerRef): List<Entry> {
        val doc = p.document ?: return emptyList()
        val names = p.namedVariables().associate { it.id to it.name }
        val out = ArrayList<Entry>()
        val ops = Reflect.field(doc, "mOperations") as? List<*> ?: doc.operations
        walk(ops.filterIsInstance<Operation>(), null, names, out)
        return out
    }

    private fun walk(list: List<Operation>, owner: Component?, names: Map<Int, String>, out: MutableList<Entry>) {
        for (op in list) {
            when (op) {
                is Component -> {
                    if (op is LayoutComponent) op.canvasOperations?.let { walk(it.list, op, names, out) }
                    walk(op.list, op, names, out)
                }
                is ComponentModifiers -> for (m in op.modifiersList) {
                    if (m is Operation) {
                        add(m, owner, names, out)
                        if (m is Container) walk(m.list, owner, names, out)
                    }
                }
                else -> {
                    add(op, owner, names, out)
                    if (op is Container) walk(op.list, owner, names, out)
                }
            }
        }
    }

    private fun add(op: Operation, owner: Component?, names: Map<Int, String>, out: MutableList<Entry>) {
        if (op !is Serializable) return
        val s = JsonSerializer(names)
        try { op.serialize(s) } catch (_: Exception) { return }
        out.add(Entry(op, s.json, owner))
    }

    fun writes(e: Entry, id: Int): Boolean {
        val type = e.json.optString("type", e.op.javaClass.simpleName)
        if (type.startsWith("Draw") || type.startsWith("draw")) return false
        return OUTPUT_KEYS.any { e.json.optInt(it, Int.MIN_VALUE) == id }
    }

    /** The variables an operation refers to (not its own output). */
    fun refs(e: Entry): Set<Int> {
        val out = LinkedHashSet<Int>()
        val own = OUTPUT_KEYS.mapNotNull { if (e.json.has(it)) e.json.optInt(it) else null }.toSet()
        collect(e.json, out, top = true)
        out.removeAll(own)
        return out
    }

    private val REF = Regex("^@(\\d+)")

    private fun collect(v: Any?, out: MutableSet<Int>, top: Boolean = false, key: String = "") {
        when (v) {
            is JSONObject -> for (k in v.keys()) collect(v.get(k), out, false, k)
            is JSONArray -> for (i in 0 until v.length()) collect(v.get(i), out, false, key)
            is String -> REF.find(v)?.let { out.add(it.groupValues[1].toInt()) }
            is Int -> if (!top && key.endsWith("Id") && key != "componentId" && v > 0) out.add(v)
        }
    }

    fun describe(ctx: RemoteContext, id: Int, names: Map<Int, String>): JSONObject {
        val o = JSONObject().put("id", id)
        names[id]?.let { o.put("name", it) }
        systemNames[id]?.let { o.put("system", it) }
        val state = ctx.mRemoteComposeState
        val data = try { state.getFromId(id) } catch (_: Exception) { null }
        if (data != null) o.put("data", if (data is String) data else data.javaClass.simpleName)
        val f = try { state.getFloat(id) } catch (_: Exception) { 0f }
        if (data == null || f != 0f) o.put("float", if (f.isNaN()) "NaN" else f.toDouble())
        return o
    }

    /** A variable: its value, what writes it (and, `depth` levels up, what those read), what reads it. */
    fun variable(p: PlayerRef, id: Int, depth: Int): JSONObject {
        val ctx = p.context ?: throw IllegalStateException("no context")
        val index = index(p)
        val names = p.namedVariables().associate { it.id to it.name }
        val seen = HashSet<Int>()
        fun node(v: Int, d: Int): JSONObject {
            val o = describe(ctx, v, names)
            if (!seen.add(v)) return o.put("seen", true)
            val writers = index.filter { writes(it, v) }
            if (writers.isNotEmpty()) {
                val a = JSONArray()
                for (w in writers.take(8)) {
                    val wo = JSONObject().put("op", w.json.optString("type", w.op.javaClass.simpleName))
                    w.owner?.let { wo.put("in", "${it.javaClass.simpleName}#${it.componentId}") }
                    wo.put("fields", trim(w.json))
                    val sources = refs(w)
                    if (sources.isNotEmpty()) {
                        if (d > 0) wo.put("sources", JSONArray(sources.take(12).map { node(it, d - 1) }))
                        else wo.put("sources", JSONArray(sources.take(12).map { describe(ctx, it, names) }))
                    }
                    a.put(wo)
                }
                o.put("writtenBy", a)
            } else if (systemNames[v] == null) {
                o.put("writtenBy", "nothing in the document (the host, a constant, or the player)")
            }
            return o
        }
        val root = node(id, depth)
        val readers = JSONArray()
        val listeners = try { ctx.mRemoteComposeState.getListeners(id) } catch (_: Exception) { null }
        if (listeners != null) for (l in listeners.take(20)) {
            val entry = index.firstOrNull { it.op === l }
            val ro = JSONObject().put("op", l.javaClass.simpleName)
            entry?.owner?.let { ro.put("in", "${it.javaClass.simpleName}#${it.componentId}") }
            readers.put(ro)
        }
        root.put("readBy", readers)
        return root
    }

    /** A component: the variables it refers to, each traced. */
    fun component(p: PlayerRef, c: Component, depth: Int): JSONObject {
        val names = p.namedVariables().associate { it.id to it.name }
        val s = JsonSerializer(names)
        c.serialize(s)
        val refs = LinkedHashSet<Int>()
        // Its own fields (textId, colorId, "@" values) and its modifiers'; not its children.
        val own = JSONObject()
        for (k in s.json.keys()) if (k != "list") own.put(k, s.json.get(k))
        collect(own, refs)
        val list = s.json.optJSONArray("list")
        if (list != null) for (i in 0 until list.length()) {
            val item = list.opt(i)
            if (item is JSONObject && !item.has("component")) collect(item, refs)
        }
        val o = JSONObject().put("component", c.componentId).put("type", c.javaClass.simpleName)
        o.put("reads", JSONArray(refs.take(16).map { variable(p, it, depth) }))
        return o
    }

    private fun trim(j: JSONObject): JSONObject {
        val o = JSONObject()
        for (k in j.keys()) if (k != "tags" && k != "type") o.put(k, j.get(k))
        return o
    }
}
