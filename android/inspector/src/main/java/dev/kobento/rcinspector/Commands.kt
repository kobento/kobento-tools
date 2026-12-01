package dev.kobento.rcinspector

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import android.view.PixelCopy
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.managers.CoreText
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The commands. Every one takes `player` (an index from `players`; the only or largest player
 * when omitted). Coordinates are the document's: the player's pixels, from its top left.
 *
 * - hello: the agent's version, the app and how many players are on screen.
 * - players: each player: where it is, its document's header, how many named variables.
 * - tree: the component tree (id, type, bounds, visibility, a text's text). `under`: a component
 *   id to start from; `depth`; `max_nodes` (default 400); `visible_only`.
 * - component: one component as it serializes itself (its modifiers and operations), by `id`.
 * - variables: the document's named variables and their values now; `filter` keeps names
 *   containing it.
 * - ids: raw variables by id, `from`..`to` (at most 1000): the float and the data each holds.
 * - set: a named variable's value (`name`, `value`; `type` when the name is ambiguous), as the
 *   host would override it. clear: drops the override (`name`).
 * - highlight: outlines component `id` on the device (no id: clears it).
 * - tap: a tap at (`x`, `y`) in the document.
 * - find: components by `text` (contained), `type`, `id`, with their paths. at: the components
 *   under (`x`, `y`), outermost first.
 * - check: whether expectations hold (`expect`, see Expect).
 * - errors: whether each player shows an error instead of its document, and the message.
 * - trace: where a value comes from: a variable (`variable` name or `id`) or what a `component`
 *   reads, `depth` levels of writers and their sources, and what reads it.
 * - load: another document (`rc`, base64) in place of the player's, the host's overrides kept.
 *   restore: the document it had before.
 * - accessibility: what TalkBack is given (A11y): nodes, reading order, problems.
 * - time: freeze, step or resume the player's clock (Time).
 * - screenshot, act, wait, pick, diagnose: see Timed (they take time).
 * - subscribe / unsubscribe: events on this connection (see Events).
 */
internal object Commands {
    fun run(cmd: String, args: JSONObject): Any? = when (cmd) {
        "hello" -> hello()
        "players" -> players()
        "tree" -> tree(args)
        "component" -> component(args)
        "variables" -> variables(args)
        "ids" -> ids(args)
        "set" -> set(args)
        "clear" -> clear(args)
        "highlight" -> highlight(args)
        "tap" -> tap(args)
        "find" -> find(args)
        "at" -> at(args)
        "check" -> check(args)
        "errors" -> errors()
        "trace" -> trace(args)
        "load" -> load(args)
        "restore" -> restore(args)
        "accessibility" -> A11y.tree(playerOf(args))
        "time" -> Time.run(playerOf(args), args)
        else -> throw IllegalArgumentException("unknown command '$cmd'")
    }

    private fun playerOf(args: JSONObject): PlayerRef =
        Players.get(if (args.has("player") && !args.isNull("player")) args.getInt("player") else null)

    private fun hello(): JSONObject = JSONObject()
        .put("version", RcInspector.VERSION)
        .put("package", RcInspector.app.packageName)
        .put("pid", Process.myPid())
        .put("players", Players.all().size)

    private fun players(): JSONArray {
        val out = JSONArray()
        for (p in Players.all()) {
            val v = p.player
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            val o = JSONObject()
                .put("player", p.index)
                .put("activity", p.activity.javaClass.name)
                .put("shown", v.isShown)
                .put("screen", JSONObject().put("x", loc[0]).put("y", loc[1]).put("width", v.width).put("height", v.height))
                .put("scale", v.scaleX.toDouble())
            if (v.id != android.view.View.NO_ID) {
                try { o.put("viewId", v.resources.getResourceEntryName(v.id)) } catch (_: Exception) {}
            }
            val doc = p.document
            if (doc != null) {
                val d = JSONObject()
                    .put("width", doc.width)
                    .put("height", doc.height)
                    .put("profiles", doc.profileMask)
                doc.contentDescription?.let { d.put("contentDescription", it) }
                o.put("document", d)
                o.put("namedVariables", p.namedVariables().size)
            } else {
                o.put("document", JSONObject.NULL)
            }
            out.put(o)
        }
        return out
    }

    // ---- Components ----

    private fun tree(args: JSONObject): JSONObject {
        val p = playerOf(args)
        val doc = p.document ?: throw IllegalStateException("player ${p.index} has no document")
        val ctx = p.context ?: throw IllegalStateException("player ${p.index} has no context")
        val root: Component = if (args.has("under")) {
            Players.component(doc, args.getInt("under"))
                ?: throw IllegalArgumentException("no component ${args.getInt("under")}")
        } else {
            doc.rootLayoutComponent ?: throw IllegalStateException("the document has no layout")
        }
        val budget = intArrayOf(args.optInt("max_nodes", 400))
        val node = node(root, ctx, args.optInt("depth", 64), args.optBoolean("visible_only", false), budget)
        return JSONObject().put("root", node).put("truncated", budget[0] < 0)
    }

    private fun node(c: Component, ctx: RemoteContext, depth: Int, visibleOnly: Boolean, budget: IntArray): JSONObject {
        budget[0]--
        val o = JSONObject().put("id", c.componentId).put("type", c.javaClass.simpleName)
        val loc = FloatArray(2)
        try { c.getLocationInWindow(ctx, loc) } catch (_: Exception) {}
        o.put("x", round(loc[0])).put("y", round(loc[1]))
            .put("w", round(c.width)).put("h", round(c.height))
        o.put("visibility", visibility(c))
        if (c is CoreText) {
            (Reflect.field(c, "mCachedString") as? String)?.let { o.put("text", it) }
        }
        val kids = children(c).filter { !visibleOnly || (!it.isGone && !it.isInvisible) }
        if (kids.isNotEmpty()) {
            if (depth <= 0 || budget[0] <= 0) {
                o.put("children", kids.size)
                if (budget[0] <= 0) budget[0] = -1
            } else {
                val a = JSONArray()
                for (k in kids) {
                    if (budget[0] <= 0) { budget[0] = -1; break }
                    a.put(node(k, ctx, depth - 1, visibleOnly, budget))
                }
                o.put("children", a)
            }
        }
        return o
    }

    /** A component's child components, the layout's content wrapper skipped. */
    private fun children(c: Component): List<Component> {
        val out = ArrayList<Component>()
        for (op in c.list) {
            if (op is LayoutComponentContent) {
                for (k in op.list) if (k is Component) out.add(k)
            } else if (op is Component) {
                out.add(op)
            }
        }
        return out
    }

    private fun visibility(c: Component): String = when {
        c.isGone -> "gone"
        c.isInvisible -> "invisible"
        else -> "visible"
    }

    private fun component(args: JSONObject): JSONObject {
        val p = playerOf(args)
        val doc = p.document ?: throw IllegalStateException("player ${p.index} has no document")
        val id = args.getInt("id")
        val c = Players.component(doc, id) ?: throw IllegalArgumentException("no component $id")
        val names = p.namedVariables().associate { it.id to it.name }
        val s = JsonSerializer(names)
        c.serialize(s)
        val o = s.json
        p.context?.let { ctx ->
            val loc = FloatArray(2)
            try { c.getLocationInWindow(ctx, loc) } catch (_: Exception) {}
            o.put("inDocument", JSONObject().put("x", round(loc[0])).put("y", round(loc[1])))
        }
        c.parent?.let { o.put("parent", JSONObject().put("id", it.componentId).put("type", it.javaClass.simpleName)) }
        return o
    }

    // ---- Variables ----

    private fun variables(args: JSONObject): JSONArray {
        val p = playerOf(args)
        val ctx = p.context ?: throw IllegalStateException("player ${p.index} has no context")
        val filter = args.optString("filter", "")
        val out = JSONArray()
        for (v in p.namedVariables()) {
            if (filter.isNotEmpty() && !v.name.contains(filter, ignoreCase = true)) continue
            out.put(JSONObject().put("name", v.name).put("type", v.typeName).put("id", v.id).put("value", valueOf(ctx, v)))
        }
        return out
    }

    internal fun valueOf(ctx: RemoteContext, v: NamedVar): Any = try {
        when (v.type) {
            NamedVariable.STRING_TYPE -> ctx.getText(v.id) ?: JSONObject.NULL
            NamedVariable.FLOAT_TYPE -> json(ctx.getFloat(v.id))
            NamedVariable.COLOR_TYPE -> hex(ctx.getColor(v.id))
            NamedVariable.INT_TYPE -> ctx.getInteger(v.id)
            NamedVariable.IMAGE_TYPE -> describe(ctx.getObject(v.id))
            6 -> ctx.mRemoteComposeState.getFloats(v.id)?.let { a -> JSONArray(a.take(64).map { json(it) }) } ?: JSONObject.NULL
            7 -> ctx.mRemoteComposeState.getArray(v.id)?.let { a ->
                // A text list: its entries are text ids.
                JSONArray((0 until minOf(a.length, 64)).map { ctx.getText(a.getId(it)) ?: JSONObject.NULL })
            } ?: JSONObject.NULL
            else -> describe(ctx.getObject(v.id))
        }
    } catch (e: Exception) {
        "<${e.javaClass.simpleName}>"
    }

    private fun ids(args: JSONObject): JSONArray {
        val p = playerOf(args)
        val ctx = p.context ?: throw IllegalStateException("player ${p.index} has no context")
        val from = args.optInt("from", 0)
        val to = minOf(args.optInt("to", from + 200), from + 1000)
        val names = p.namedVariables().associate { it.id to it.name }
        val state = ctx.mRemoteComposeState
        val out = JSONArray()
        for (id in from..to) {
            val data = try { state.getFromId(id) } catch (_: Exception) { null }
            val f = try { state.getFloat(id) } catch (_: Exception) { 0f }
            if (data == null && f == 0f && names[id] == null) continue
            val o = JSONObject().put("id", id)
            names[id]?.let { o.put("name", it) }
            if (f != 0f) o.put("float", json(f))
            if (data != null) o.put("data", describe(data))
            out.put(o)
        }
        return out
    }

    private fun set(args: JSONObject): JSONObject {
        val p = playerOf(args)
        val ctx = p.context ?: throw IllegalStateException("player ${p.index} has no context")
        val name = args.getString("name")
        val v = named(p, name, args.optString("type", ""))
        val before = valueOf(ctx, v)
        // The document's own value, to put back on clear where the player has no clear (colours).
        originals.getOrPut(System.identityHashCode(p.document) to name) { before }
        val value = args.get("value")
        when (v.type) {
            NamedVariable.FLOAT_TYPE -> ctx.setNamedFloatOverride(name, (value as Number).toFloat())
            NamedVariable.INT_TYPE -> ctx.setNamedIntegerOverride(name, (value as Number).toInt())
            NamedVariable.STRING_TYPE -> ctx.setNamedStringOverride(name, value.toString())
            NamedVariable.COLOR_TYPE -> ctx.setNamedColorOverride(name, if (value is Number) value.toInt() else Color.parseColor(value.toString()))
            NamedVariable.LONG_TYPE -> ctx.setNamedLong(name, (value as Number).toLong())
            else -> throw IllegalArgumentException("can't set a ${v.typeName} ('$name')")
        }
        p.player.invalidate()
        return JSONObject().put("name", name).put("type", v.typeName).put("before", before).put("after", valueOf(ctx, v))
    }

    private fun clear(args: JSONObject): JSONObject {
        val p = playerOf(args)
        val ctx = p.context ?: throw IllegalStateException("player ${p.index} has no context")
        val name = args.getString("name")
        val v = named(p, name, args.optString("type", ""))
        when (v.type) {
            NamedVariable.FLOAT_TYPE -> ctx.clearNamedFloatOverride(name)
            NamedVariable.INT_TYPE -> ctx.clearNamedIntegerOverride(name)
            NamedVariable.STRING_TYPE -> ctx.clearNamedStringOverride(name)
            NamedVariable.COLOR_TYPE, NamedVariable.LONG_TYPE -> {
                // No clear for these: the value the document had before the first set goes back.
                val original = originals.remove(System.identityHashCode(p.document) to name)
                    ?: throw IllegalArgumentException("'$name' was not set from here: its own value is unknown")
                if (v.type == NamedVariable.COLOR_TYPE) ctx.setNamedColorOverride(name, Color.parseColor(original.toString()))
                else ctx.setNamedLong(name, (original as Number).toLong())
            }
            else -> throw IllegalArgumentException("can't clear a ${v.typeName} ('$name')")
        }
        p.player.invalidate()
        return JSONObject().put("name", name).put("type", v.typeName).put("value", valueOf(ctx, v))
    }

    /** Values named variables had before the first set from here: (document, name) -> value. */
    private val originals = HashMap<Pair<Int, String>, Any>()

    private fun named(p: PlayerRef, name: String, type: String): NamedVar {
        val all = p.namedVariables().filter { it.name == name }
        if (all.isEmpty()) throw IllegalArgumentException("no named variable '$name'")
        if (type.isNotEmpty()) return all.firstOrNull { it.typeName == type }
            ?: throw IllegalArgumentException("'$name' is not a $type (it is ${all.joinToString { it.typeName }})")
        return all[0]
    }

    // ---- On the device ----

    private fun highlight(args: JSONObject): JSONObject {
        val p = playerOf(args)
        val overlay = p.player.overlay
        overlay.clear()
        if (!args.has("id") || args.isNull("id")) return JSONObject().put("cleared", true)
        val doc = p.document ?: throw IllegalStateException("player ${p.index} has no document")
        val ctx = p.context ?: throw IllegalStateException("player ${p.index} has no context")
        val id = args.getInt("id")
        val c = Players.component(doc, id) ?: throw IllegalArgumentException("no component $id")
        val loc = FloatArray(2)
        c.getLocationInWindow(ctx, loc)
        val inner = p.inner
        val ox = (inner?.left ?: 0).toFloat()
        val oy = (inner?.top ?: 0).toFloat()
        val r = Rect((ox + loc[0]).toInt(), (oy + loc[1]).toInt(), (ox + loc[0] + c.width).toInt(), (oy + loc[1] + c.height).toInt())
        val d = GradientDrawable().apply {
            setColor(0x30FF00FF)
            setStroke(4, 0xFFFF00FF.toInt())
            bounds = r
        }
        overlay.add(d)
        return JSONObject().put("id", id).put("x", r.left).put("y", r.top).put("w", r.width()).put("h", r.height())
    }

    private fun tap(args: JSONObject): JSONObject {
        val p = playerOf(args)
        val x = args.getDouble("x").toFloat()
        val y = args.getDouble("y").toFloat()
        return JSONObject().put("x", x).put("y", y).put("handled", tapAt(p, x, y))
    }

    /** A tap at (x, y) in the document. As the framework does, the up only follows a handled down. */
    fun tapAt(p: PlayerRef, x: Float, y: Float): Boolean {
        val t = SystemClock.uptimeMillis()
        if (!dispatch(p, MotionEvent.ACTION_DOWN, t, t, x, y)) return false
        dispatch(p, MotionEvent.ACTION_UP, t, t + 50, x, y)
        return true
    }

    /** One touch event at (x, y) in the document, to the view that draws it. */
    fun dispatch(p: PlayerRef, action: Int, downTime: Long, time: Long, x: Float, y: Float): Boolean {
        val target = p.inner ?: p.player
        val e = MotionEvent.obtain(downTime, time, action, x, y, 0)
        try { return target.dispatchTouchEvent(e) } finally { e.recycle() }
    }

    // ---- Search ----

    private fun find(args: JSONObject): JSONObject {
        val p = playerOf(args)
        val nodes = Flat.of(p)
        val found = Flat.find(nodes,
            args.optString("text").ifEmpty { null },
            args.optString("type").ifEmpty { null },
            if (args.has("id")) args.getInt("id") else null,
            args.optBoolean("visible_only", false))
        val max = args.optInt("max", 30)
        return JSONObject().put("count", found.size).put("components", Flat.list(found, max))
    }

    private fun at(args: JSONObject): JSONObject {
        val p = playerOf(args)
        val under = Flat.at(Flat.of(p), args.getDouble("x").toFloat(), args.getDouble("y").toFloat())
        return JSONObject().put("top", under.lastOrNull()?.json() ?: JSONObject.NULL)
            .put("under", JSONArray(under.map { it.json(false) }))
    }

    private fun check(args: JSONObject): JSONObject {
        val results = Expect.evaluate(playerOf(args), args.getJSONArray("expect"))
        return JSONObject().put("pass", Expect.allPass(results)).put("results", results)
    }

    // ---- Diagnosis ----

    /** Whether each player shows an error instead of its document, and which. */
    private fun errors(): JSONArray {
        val out = JSONArray()
        for (p in Players.all()) {
            val inner = p.inner
            val failed = inner?.let { Reflect.field(it, "mDisable") as? Boolean } ?: false
            val o = JSONObject().put("player", p.index).put("failed", failed)
            if (failed) o.put("message", inner?.let { Reflect.field(it, "mErrorMessage") as? String } ?: JSONObject.NULL)
            out.put(o)
        }
        return out
    }

    private fun trace(args: JSONObject): JSONObject {
        val p = playerOf(args)
        val depth = args.optInt("depth", 3).coerceIn(0, 8)
        if (args.has("component")) {
            val doc = p.document ?: throw IllegalStateException("no document")
            val c = Players.component(doc, args.getInt("component")) ?: throw IllegalArgumentException("no component ${args.getInt("component")}")
            return Trace.component(p, c, depth)
        }
        val id = if (args.has("variable")) {
            val name = args.getString("variable")
            p.namedVariables().firstOrNull { it.name == name }?.id ?: throw IllegalArgumentException("no named variable '$name'")
        } else args.getInt("id")
        return Trace.variable(p, id, depth)
    }

    // ---- Hot reload ----

    /** The documents players showed before the first load from here: what restore puts back. */
    private val originalDocuments = java.util.WeakHashMap<androidx.compose.remote.player.view.RemoteComposePlayer, androidx.compose.remote.player.core.RemoteDocument>()

    /**
     * Loads a document (`rc`, base64) into the player in place of the one it shows. The host's
     * overrides of named variables (what it set) are applied again by name: loading clears them.
     */
    private fun load(args: JSONObject): JSONObject {
        val p = playerOf(args)
        val bytes = Base64.decode(args.getString("rc"), Base64.DEFAULT)
        val overrides = overrides(p)
        p.player.document?.let { originalDocuments.getOrPut(p.player) { it } }
        p.player.setDocument(bytes)
        return afterLoad(p, overrides).put("bytes", bytes.size)
    }

    private fun restore(args: JSONObject): JSONObject {
        val p = playerOf(args)
        val original = originalDocuments.remove(p.player) ?: throw IllegalStateException("nothing was loaded into player ${p.index} from here")
        val overrides = overrides(p)
        p.player.setDocument(original)
        return afterLoad(p, overrides).put("restored", true)
    }

    private fun afterLoad(p: PlayerRef, overrides: List<Pair<NamedVar, Any>>): JSONObject {
        val ctx = p.context ?: throw IllegalStateException("no context after loading")
        val now = p.namedVariables()
        val applied = JSONArray()
        val dropped = JSONArray()
        for ((v, value) in overrides) {
            if (now.none { it.name == v.name && it.type == v.type }) { dropped.put(v.name); continue }
            try {
                when (v.type) {
                    NamedVariable.FLOAT_TYPE -> ctx.setNamedFloatOverride(v.name, (value as Number).toFloat())
                    NamedVariable.INT_TYPE -> ctx.setNamedIntegerOverride(v.name, (value as Number).toInt())
                    NamedVariable.STRING_TYPE -> ctx.setNamedStringOverride(v.name, value.toString())
                    NamedVariable.COLOR_TYPE -> ctx.setNamedColorOverride(v.name, Color.parseColor(value.toString()))
                    else -> { dropped.put(v.name); continue }
                }
                applied.put(v.name)
            } catch (_: Exception) { dropped.put(v.name) }
        }
        p.player.invalidate()
        val doc = p.document
        val o = JSONObject().put("loaded", doc != null)
        if (doc != null) o.put("document", JSONObject().put("width", doc.width).put("height", doc.height))
        o.put("hostOverridesApplied", applied)
        if (dropped.length() > 0) o.put("hostOverridesDropped", dropped)
        val failed = p.inner?.let { Reflect.field(it, "mDisable") as? Boolean } ?: false
        if (failed) o.put("error", p.inner?.let { Reflect.field(it, "mErrorMessage") as? String } ?: "the player failed")
        return o
    }

    /** The named variables the host has overridden, with their values (the state's override flags). */
    private fun overrides(p: PlayerRef): List<Pair<NamedVar, Any>> {
        val ctx = p.context ?: return emptyList()
        val state = ctx.mRemoteComposeState
        fun flag(name: String, id: Int): Boolean = (Reflect.field(state, name) as? BooleanArray)?.let { id in it.indices && it[id] } ?: false
        val colors = Reflect.field(state, "mColorOverride")
        val colorGet = colors?.javaClass?.methods?.firstOrNull { it.name == "get" && it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType)) }
        val out = ArrayList<Pair<NamedVar, Any>>()
        for (v in p.namedVariables()) {
            val overridden = when (v.type) {
                NamedVariable.FLOAT_TYPE -> flag("mFloatOverride", v.id)
                NamedVariable.INT_TYPE -> flag("mIntegerOverride", v.id)
                NamedVariable.STRING_TYPE -> flag("mDataOverride", v.id)
                NamedVariable.COLOR_TYPE -> (colorGet?.invoke(colors, v.id) as? Int) == 1
                else -> false
            }
            if (overridden) out.add(v to valueOf(ctx, v))
        }
        return out
    }

    // ---- Values ----

    private fun round(f: Float): Any = if (f.isNaN() || f.isInfinite()) f.toString() else Math.round(f * 100) / 100.0

    private fun json(f: Float): Any = if (f.isNaN() || f.isInfinite()) f.toString() else f.toDouble()

    private fun hex(c: Int) = String.format("#%08X", c)

    private fun describe(o: Any?): Any = when (o) {
        null -> JSONObject.NULL
        is String -> o
        is Number, is Boolean -> o
        is Bitmap -> JSONObject().put("bitmap", "${o.width}x${o.height}")
            .put("config", if (Build.VERSION.SDK_INT >= 26 && o.config == Bitmap.Config.HARDWARE) "hardware" else o.config?.name ?: "?")
        is FloatArray -> JSONArray(o.take(64).map { json(it) })
        is IntArray -> JSONArray(o.take(64))
        else -> JSONObject().put("class", o.javaClass.simpleName).put("value", o.toString().take(200))
    }
}
