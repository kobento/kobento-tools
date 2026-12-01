package dev.kobento.rcinspector

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.ViewTreeObserver
import android.view.Window
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The commands that take time: they run on the connection's thread and step onto the main
 * thread for each piece, so the app keeps drawing meanwhile.
 *
 * - screenshot: the player as the screen shows it; `labels` draws each component's id over it
 *   (the visible leaves and texts, at most `max_labels`) and returns them as a legend.
 * - act: does something (`action`: tap, drag, set, clear, none), waits `wait_ms`, and returns
 *   what changed: components (appeared, removed, moved, resized, re-texted, shown or hidden),
 *   named variables, actions the document sent the host; `screenshot` adds one after.
 * - wait: until every expectation (`until`, as check takes them) holds, or `timeout_ms`.
 * - pick: the next tap on the player selects the component under it (the tap is not delivered).
 * - diagnose: watches `ms` of drawing: frames, operations per frame, and the variables that
 *   changed between frames (with what writes them): why a document keeps redrawing.
 */
internal object Timed {
    val COMMANDS = setOf("screenshot", "act", "wait", "pick", "diagnose")

    fun run(cmd: String, args: JSONObject): Any? = when (cmd) {
        "screenshot" -> screenshot(args)
        "act" -> act(args)
        "wait" -> waitFor(args)
        "pick" -> pick(args)
        "diagnose" -> diagnose(args)
        else -> throw IllegalArgumentException("unknown command '$cmd'")
    }

    private fun player(args: JSONObject): PlayerRef =
        Players.get(if (args.has("player") && !args.isNull("player")) args.getInt("player") else null)

    // ---- Screenshot ----

    fun screenshot(args: JSONObject): JSONObject {
        data class Setup(val window: Window, val rect: Rect, val docW: Int, val nodes: List<Node>)
        val s = RcInspector.onMain {
            val p = player(args)
            val v = p.inner ?: p.player
            // As the window shows it: a host may scale the player, and the visible rectangle
            // includes its transform, where width x height does not.
            val r = Rect()
            if (!v.getGlobalVisibleRect(r)) throw IllegalStateException("the player is not visible")
            Setup(p.activity.window, r, v.width, if (args.optBoolean("labels")) Flat.of(p) else emptyList())
        }
        val bitmap = Bitmap.createBitmap(s.rect.width(), s.rect.height(), Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1)
        var result = PixelCopy.ERROR_UNKNOWN
        PixelCopy.request(s.window, s.rect, bitmap, { r -> result = r; done.countDown() }, RcInspector.main)
        if (!done.await(5, TimeUnit.SECONDS)) throw IllegalStateException("screenshot timed out")
        if (result != PixelCopy.SUCCESS) throw IllegalStateException("PixelCopy failed ($result)")
        val out = JSONObject().put("width", s.rect.width()).put("height", s.rect.height())
        if (args.optBoolean("labels") && s.docW > 0) {
            out.put("labels", label(bitmap, s.nodes, bitmap.width.toFloat() / s.docW, args.optInt("max_labels", 60)))
        }
        val png = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, png)
        bitmap.recycle()
        return out.put("png", Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP))
    }

    /**
     * Outlines and names the components worth naming: visible, at least 6 px, and either a text
     * or a leaf (nothing visible inside). Largest first when there are too many.
     */
    private fun label(bitmap: Bitmap, nodes: List<Node>, scale: Float, max: Int): JSONArray {
        val hasVisibleChild = HashSet<Node>()
        for (n in nodes) if (n.shown) n.parent?.let { hasVisibleChild.add(it) }
        val chosen = nodes.filter { it.shown && it.w >= 6 && it.h >= 6 && (it.text != null || it !in hasVisibleChild) }
            .sortedByDescending { it.w * it.h }.take(max).sortedBy { it.y * 10000 + it.x }
        val c = Canvas(bitmap)
        val box = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f * maxOf(1f, scale / 2f); color = Color.MAGENTA }
        val text = Paint().apply { color = Color.WHITE; textSize = 11f * scale; isAntiAlias = true; isFakeBoldText = true }
        val bg = Paint().apply { color = Color.argb(220, 160, 0, 160) }
        val legend = JSONArray()
        for (n in chosen) {
            val l = n.x * scale; val t = n.y * scale
            c.drawRect(l, t, (n.x + n.w) * scale, (n.y + n.h) * scale, box)
            val tag = "${n.id}"
            val tw = text.measureText(tag) + 4 * scale
            val th = text.textSize + 2 * scale
            // Above the box when there is room, so the tag does not hide what it labels.
            val top = if (t - th >= 0) t - th else t
            c.drawRect(l, top, l + tw, top + th, bg)
            c.drawText(tag, l + 2 * scale, top + text.textSize, text)
            val o = JSONObject().put("id", n.id).put("type", n.type)
                .put("x", r(n.x)).put("y", r(n.y)).put("w", r(n.w)).put("h", r(n.h))
            n.text?.let { o.put("text", it) }
            legend.put(o)
        }
        return legend
    }

    // ---- Act ----

    private fun act(args: JSONObject): JSONObject {
        val action = args.optString("action", "none")
        val before = RcInspector.onMain { Snapshot.of(player(args)) }
        val recorder = Events.record()
        val done = JSONObject().put("action", action)
        try {
            when (action) {
                "tap" -> done.put("handled", RcInspector.onMain { Commands.tapAt(player(args), args.getDouble("x").toFloat(), args.getDouble("y").toFloat()) })
                "drag" -> done.put("handled", drag(args))
                "set" -> done.put("result", RcInspector.onMain { Commands.run("set", args) })
                "clear" -> done.put("result", RcInspector.onMain { Commands.run("clear", args) })
                "none" -> {}
                else -> throw IllegalArgumentException("action is tap, drag, set, clear or none")
            }
            Thread.sleep(args.optLong("wait_ms", 400).coerceIn(0, 10000))
        } finally {
            Events.stopRecording(recorder)
        }
        val after = RcInspector.onMain { Snapshot.of(player(args)) }
        val out = JSONObject().put("did", done).put("changed", after.diff(before))
        out.put("actions", JSONArray(recorder.events.filter { it.optString("event") != "variable" }))
        if (args.optBoolean("screenshot")) {
            out.put("screenshot", screenshot(JSONObject().put("player", args.opt("player")).put("labels", args.optBoolean("labels"))))
        }
        return out
    }

    /** A drag from (x, y) to (x2, y2) over `duration_ms`, as a finger would: down, moves, up. */
    private fun drag(args: JSONObject): Boolean {
        val x1 = args.getDouble("x").toFloat(); val y1 = args.getDouble("y").toFloat()
        val x2 = args.getDouble("x2").toFloat(); val y2 = args.getDouble("y2").toFloat()
        val duration = args.optLong("duration_ms", 300).coerceIn(16, 5000)
        val steps = maxOf(2, (duration / 16).toInt())
        val t0 = SystemClock.uptimeMillis()
        val down = RcInspector.onMain { Commands.dispatch(player(args), MotionEvent.ACTION_DOWN, t0, t0, x1, y1) }
        if (!down) return false
        for (i in 1..steps) {
            Thread.sleep(duration / steps)
            val f = i.toFloat() / steps
            val t = SystemClock.uptimeMillis()
            RcInspector.onMain { Commands.dispatch(player(args), MotionEvent.ACTION_MOVE, t0, t, x1 + (x2 - x1) * f, y1 + (y2 - y1) * f) }
        }
        val t = SystemClock.uptimeMillis()
        RcInspector.onMain { Commands.dispatch(player(args), MotionEvent.ACTION_UP, t0, t, x2, y2) }
        return true
    }

    // ---- Wait ----

    private fun waitFor(args: JSONObject): JSONObject {
        val until = args.getJSONArray("until")
        val timeout = args.optLong("timeout_ms", 5000).coerceIn(0, 30000)
        val start = SystemClock.uptimeMillis()
        while (true) {
            val results = RcInspector.onMain { Expect.evaluate(player(args), until) }
            val elapsed = SystemClock.uptimeMillis() - start
            if (Expect.allPass(results)) return JSONObject().put("met", true).put("ms", elapsed).put("results", results)
            if (elapsed >= timeout) return JSONObject().put("met", false).put("ms", elapsed).put("results", results)
            Thread.sleep(100)
        }
    }

    // ---- Pick ----

    private fun pick(args: JSONObject): JSONObject {
        val timeout = args.optLong("timeout_ms", 30000).coerceIn(1000, 120000)
        val done = CountDownLatch(1)
        var picked: JSONObject? = null
        val restore = RcInspector.onMain {
            val p = player(args)
            val window = p.activity.window
            val original = window.callback
            var consuming = false
            val proxy = Proxy.newProxyInstance(Window.Callback::class.java.classLoader, arrayOf(Window.Callback::class.java)) { _, method, margs ->
                if (method.name == "dispatchTouchEvent" && margs != null) {
                    val e = margs[0] as MotionEvent
                    val inner = p.inner ?: p.player
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                        val rect = Rect()
                        if (inner.getGlobalVisibleRect(rect) && rect.contains(e.x.toInt(), e.y.toInt())) {
                            consuming = true
                            val sx = rect.width().toFloat() / maxOf(1, inner.width)
                            val x = (e.x - rect.left) / sx
                            val y = (e.y - rect.top) / sx
                            val under = Flat.at(Flat.of(p), x, y)
                            picked = JSONObject().put("x", r(x)).put("y", r(y))
                                .put("component", under.lastOrNull()?.json() ?: JSONObject.NULL)
                                .put("under", JSONArray(under.map { "${it.type}#${it.id}" }))
                            return@newProxyInstance true
                        }
                    }
                    if (consuming) {
                        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                            consuming = false
                            done.countDown()
                        }
                        return@newProxyInstance true
                    }
                }
                if (margs == null) method.invoke(original) else method.invoke(original, *margs)
            } as Window.Callback
            window.callback = proxy
            Runnable { if (window.callback === proxy) window.callback = original }
        }
        try {
            if (!done.await(timeout, TimeUnit.MILLISECONDS)) return JSONObject().put("picked", false).put("reason", "no tap on the player in ${timeout / 1000} s")
        } finally {
            RcInspector.onMain { restore.run() }
        }
        return JSONObject().put("picked", true).put("at", picked)
    }

    // ---- Diagnose ----

    private fun diagnose(args: JSONObject): JSONObject {
        val ms = args.optLong("ms", 2000).coerceIn(200, 10000)
        class Watch {
            var frames = 0
            var opsTotal = 0L
            var opsMax = 0
            var last: FloatArray? = null
            var lastData: Array<Any?>? = null
            val changes = HashMap<Int, Int>()
        }
        val w = Watch()
        val (listener, inner) = RcInspector.onMain {
            val p = player(args)
            val doc = p.document ?: throw IllegalStateException("no document")
            val ctx = p.context ?: throw IllegalStateException("no context")
            val maxId = minOf(doc.mCurrentId + 1, 1 shl 16)
            val l = ViewTreeObserver.OnDrawListener {
                w.frames++
                val ops = try { p.player.opsPerFrame } catch (_: Exception) { 0 }
                w.opsTotal += ops; w.opsMax = maxOf(w.opsMax, ops)
                val state = ctx.mRemoteComposeState
                val now = FloatArray(maxId) { try { state.getFloat(it) } catch (_: Exception) { 0f } }
                val data = arrayOfNulls<Any>(maxId)
                for (i in 0 until maxId) data[i] = try { state.getFromId(i) } catch (_: Exception) { null }
                val prev = w.last; val prevData = w.lastData
                if (prev != null && prevData != null) {
                    for (i in 0 until maxId) {
                        // Data by value: an equal text written again (a new String) is no change.
                        val changed = (now[i] != prev[i] && !(now[i].isNaN() && prev[i].isNaN())) || data[i] != prevData[i]
                        if (changed) w.changes[i] = (w.changes[i] ?: 0) + 1
                    }
                }
                w.last = now; w.lastData = data
            }
            val v = p.inner ?: p.player
            v.viewTreeObserver.addOnDrawListener(l)
            v.invalidate()
            l to v
        }
        Thread.sleep(ms)
        return RcInspector.onMain {
            try { inner.viewTreeObserver.removeOnDrawListener(listener) } catch (_: Exception) {}
            val p = player(args)
            val ctx = p.context
            val names = p.namedVariables().associate { it.id to it.name }
            val index = Trace.index(p)
            val out = JSONObject().put("ms", ms).put("frames", w.frames)
                .put("fps", Math.round(w.frames * 10000.0 / ms) / 10.0)
                .put("opsPerFrame", JSONObject().put("mean", if (w.frames > 0) w.opsTotal / w.frames else 0).put("max", w.opsMax))
            p.document?.let { out.put("documentAsksForFrames", it.needsRepaint()) }
            val changing = JSONArray()
            for ((id, n) in w.changes.entries.sortedByDescending { it.value }.take(args.optInt("max", 20))) {
                val o = if (ctx != null) Trace.describe(ctx, id, names) else JSONObject().put("id", id)
                o.put("changedInFrames", n)
                val writers = index.filter { e -> Trace.writes(e, id) }
                if (writers.isNotEmpty()) o.put("writtenBy", JSONArray(writers.take(3).map { e ->
                    e.json.optString("type", e.op.javaClass.simpleName) + (e.owner?.let { " in ${it.javaClass.simpleName}#${it.componentId}" } ?: "")
                }))
                changing.put(o)
            }
            out.put("changingVariables", changing)
            if (w.frames <= 1) out.put("note", "the window did not redraw while watched: the document is idle")
            out
        }
    }
}
