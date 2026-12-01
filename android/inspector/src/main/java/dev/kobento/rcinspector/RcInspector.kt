package dev.kobento.rcinspector

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.WeakHashMap
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The live inspector's in-app agent: serves the RemoteCompose players on screen over a local
 * socket, `localabstract:rc-inspector_<package>`, which `adb forward` reaches from the desktop.
 *
 * The protocol is JSON lines. A request is `{"id": 1, "cmd": "tree", "args": {...}}`; its answer
 * `{"id": 1, "ok": true, "result": ...}` or `{"id": 1, "ok": false, "error": "..."}`. After
 * `{"cmd": "subscribe"}` the connection also receives events, `{"event": "action", ...}`, with no
 * id. Every command runs on the main thread, where the players live. See Commands for the list.
 *
 * Debug builds only: it exposes everything the documents and the host hold to whoever can reach
 * the device with adb.
 */
object RcInspector {
    const val VERSION = 1
    const val SOCKET_PREFIX = "rc-inspector_"
    private const val TAG = "RcInspector"

    /** Activities started and not stopped, in start order: where players are looked for. */
    internal val activities: MutableMap<Activity, Boolean> = WeakHashMap()

    internal lateinit var app: Application
    private var installed = false
    internal val main = Handler(Looper.getMainLooper())

    /** Starts the agent (the content provider calls this; calling it again does nothing). */
    @JvmStatic
    fun install(application: Application) {
        synchronized(this) {
            if (installed) return
            installed = true
        }
        app = application
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { synchronized(activities) { activities[activity] = true } }
            override fun onActivityStopped(activity: Activity) { synchronized(activities) { activities.remove(activity) } }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) { synchronized(activities) { activities.remove(activity) } }
        })
        val name = SOCKET_PREFIX + application.packageName
        thread(name = "rc-inspector", isDaemon = true) {
            try {
                val server = LocalServerSocket(name)
                Log.i(TAG, "listening on localabstract:$name (adb forward tcp:0 localabstract:$name)")
                while (true) {
                    val socket = server.accept()
                    thread(name = "rc-inspector-client", isDaemon = true) { Client(socket).run() }
                }
            } catch (e: Exception) {
                Log.w(TAG, "inspector stopped: $e")
            }
        }
    }

    /** Runs [block] on the main thread and waits for it (at most [timeoutMs]). */
    internal fun <T> onMain(timeoutMs: Long = 5000, block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val task = FutureTask(block)
        main.post(task)
        try {
            return task.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        }
    }
}

/** One connection: reads requests, answers each, and pushes events once subscribed. */
internal class Client(private val socket: LocalSocket) {
    private val out = OutputStreamWriter(socket.outputStream, Charsets.UTF_8)
    @Volatile var open = true

    fun send(message: JSONObject) {
        synchronized(out) {
            if (!open) return
            try {
                out.write(message.toString())
                out.write("\n")
                out.flush()
            } catch (e: Exception) {
                open = false
            }
        }
    }

    fun run() {
        try {
            val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
            while (open) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                var id: Any? = null
                val reply = JSONObject()
                try {
                    val request = JSONObject(line)
                    id = request.opt("id")
                    val cmd = request.getString("cmd")
                    val args = request.optJSONObject("args") ?: JSONObject()
                    val result = if (cmd in Timed.COMMANDS) Timed.run(cmd, args)
                        else if (cmd == "subscribe") Events.subscribe(this, args)
                        else if (cmd == "unsubscribe") Events.unsubscribe(this)
                        else RcInspector.onMain { Commands.run(cmd, args) }
                    reply.put("ok", true)
                    reply.put("result", result ?: JSONObject.NULL)
                } catch (e: Throwable) {
                    reply.put("ok", false)
                    reply.put("error", (e::class.java.simpleName + ": " + (e.message ?: "")).trim())
                }
                if (id != null) reply.put("id", id)
                send(reply)
            }
        } catch (_: Exception) {
        } finally {
            open = false
            Events.unsubscribe(this)
            try { socket.close() } catch (_: Exception) {}
        }
    }
}

/** Starts the inspector when the app starts (declared in the library's manifest). */
class RcInspectorInstaller : ContentProvider() {
    override fun onCreate(): Boolean {
        (context?.applicationContext as? Application)?.let { RcInspector.install(it) }
        return true
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
