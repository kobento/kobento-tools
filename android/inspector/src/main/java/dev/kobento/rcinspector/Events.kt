package dev.kobento.rcinspector

import androidx.compose.remote.core.CoreDocument
import org.json.JSONObject
import java.util.Collections
import java.util.WeakHashMap

/**
 * Events pushed to subscribed connections (no request id):
 *
 * - `{"event": "action", "player", "name", "value"}`: a named action the document ran (what the
 *   host's ActionCallback receives).
 * - `{"event": "idAction", "player", "id", "metadata"}`: an id action (a click's).
 * - `{"event": "variable", "player", "name", "type", "before", "value"}`: a named variable whose
 *   value changed (checked every 250 ms, so a value that changes and changes back in between is
 *   missed).
 * - `{"event": "document", "player"}`: a player shows another document.
 */
internal object Events {
    private val clients: MutableSet<Client> = Collections.synchronizedSet(LinkedHashSet())
    private val hooked: MutableMap<CoreDocument, Boolean> = WeakHashMap()
    private val lastValues = HashMap<Int, Map<String, String>>()
    private val lastDocuments = HashMap<Int, CoreDocument?>()
    private var polling = false
    private const val PERIOD_MS = 250L

    fun subscribe(client: Client, args: JSONObject): JSONObject {
        clients.add(client)
        RcInspector.onMain { startPolling() }
        return JSONObject().put("subscribed", true).put("periodMs", PERIOD_MS)
    }

    fun unsubscribe(client: Client): JSONObject {
        clients.remove(client)
        return JSONObject().put("subscribed", false)
    }

    /** Events collected for a command while it runs (act), without a subscription. */
    class Recorder { val events: MutableList<JSONObject> = java.util.Collections.synchronizedList(ArrayList()) }
    private val recorders: MutableSet<Recorder> = Collections.synchronizedSet(LinkedHashSet())

    fun record(): Recorder {
        val r = Recorder()
        recorders.add(r)
        RcInspector.onMain { for (p in Players.all()) p.document?.let { hook(it) } }
        return r
    }

    fun stopRecording(r: Recorder) { recorders.remove(r) }

    private fun emit(event: JSONObject) {
        for (r in synchronized(recorders) { recorders.toList() }) r.events.add(event)
        val targets = synchronized(clients) { clients.toList() }
        for (c in targets) {
            if (c.open) c.send(event) else clients.remove(c)
        }
    }

    private fun startPolling() {
        if (polling) return
        polling = true
        lastValues.clear()
        lastDocuments.clear()
        RcInspector.main.post(object : Runnable {
            override fun run() {
                if (clients.isEmpty()) {
                    polling = false
                    return
                }
                try { poll() } catch (_: Exception) {}
                RcInspector.main.postDelayed(this, PERIOD_MS)
            }
        })
    }

    /** On the main thread: hooks new documents, and reports variables that changed. */
    private fun poll() {
        for (p in Players.all()) {
            val doc = p.document
            if (lastDocuments.containsKey(p.index) && lastDocuments[p.index] !== doc) {
                emit(JSONObject().put("event", "document").put("player", p.index))
                lastValues.remove(p.index)
            }
            lastDocuments[p.index] = doc
            if (doc != null) hook(doc)
            val ctx = p.context ?: continue
            val now = LinkedHashMap<String, String>()
            val types = HashMap<String, String>()
            for (v in p.namedVariables()) {
                val key = v.name + ":" + v.typeName
                now[key] = Commands.valueOf(ctx, v).toString()
                types[key] = v.typeName
            }
            val before = lastValues[p.index]
            if (before != null) {
                for ((key, value) in now) {
                    val old = before[key]
                    if (old != value) {
                        emit(JSONObject().put("event", "variable").put("player", p.index)
                            .put("name", key.substringBeforeLast(':')).put("type", types[key])
                            .put("before", old ?: JSONObject.NULL).put("value", value))
                    }
                }
            }
            lastValues[p.index] = now
        }
    }

    private fun indexOf(doc: CoreDocument): Int = Players.all().firstOrNull { it.document === doc }?.index ?: -1

    private fun hook(doc: CoreDocument) {
        if (hooked.containsKey(doc)) return
        hooked[doc] = true
        doc.addActionCallback(object : CoreDocument.ActionCallback {
            override fun onAction(name: String, value: Any?) {
                if (clients.isEmpty() && recorders.isEmpty()) return
                emit(JSONObject().put("event", "action").put("player", indexOf(doc)).put("name", name)
                    .put("value", value?.toString() ?: JSONObject.NULL))
            }
        })
        doc.addIdActionListener(object : CoreDocument.IdActionCallback {
            override fun onAction(id: Int, metadata: String?) {
                if (clients.isEmpty() && recorders.isEmpty()) return
                emit(JSONObject().put("event", "idAction").put("player", indexOf(doc)).put("id", id)
                    .put("metadata", metadata ?: JSONObject.NULL))
            }
        })
    }
}
