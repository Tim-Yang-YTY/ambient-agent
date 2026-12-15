package app.balltracker

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Where one event line goes. Three places, on purpose, because three readers want it
 * three ways:
 *
 * - **logcat** (`adb logcat -s BallTracker`): what a person at a computer reads first.
 * - **a file**, `tracker/events-<date>-<n>.jsonl` in the app's own external folder: what
 *   is still there tomorrow, and what `adb pull` takes off the phone.
 * - **a line socket on 127.0.0.1:9300**: what an agent on the phone, or on a computer
 *   behind `adb forward tcp:9300 tcp:9300`, reads live. Loopback only: nothing on the
 *   network can reach it.
 *
 * And a fourth, in-process: [observe], for the app's own screen.
 *
 * The file and the socket are written from one background thread, in order, so a line is
 * never half-written and never overtakes the line before it. Logcat is written on the
 * caller's thread because it is the one that must not fall behind the screen.
 */
internal class EventSink(context: Context) {
    companion object {
        const val TAG = "BallTracker"
        const val PORT = 9300
        private const val ROTATE_BYTES = 4L * 1024 * 1024
        private const val RECENT_LIMIT = 40
    }

    private val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "tracker")
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "ball-tracker-sink").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private val server = LineServer()
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()
    private val recentLines = ArrayDeque<String>()
    private val sequence = AtomicInteger()

    @Volatile
    private var writer: BufferedWriter? = null
    private var written = 0L
    private var part = 0
    private lateinit var file: File

    /** Opens the file and the socket. Returns once the folder exists, so [currentFile] is real. */
    fun start() {
        dir.mkdirs()
        open()
        server.start()
        Log.i(TAG, "events go to ${dir.absolutePath} and to 127.0.0.1:$PORT")
    }

    val currentFile: File get() = if (::file.isInitialized) file else File(dir, "events.jsonl")

    /** One line, already a JSON object. Safe from any thread. */
    fun emit(line: String) {
        val n = sequence.incrementAndGet()
        val numbered = if (line.startsWith("{")) "{\"seq\":$n,${line.substring(1)}" else line
        synchronized(recentLines) {
            if (recentLines.size >= RECENT_LIMIT) recentLines.removeFirst()
            recentLines.addLast(numbered)
        }
        Log.i(TAG, numbered)
        io.execute {
            append(numbered)
            server.send(numbered)
        }
        for (l in listeners.toList()) main.post { runCatching { l(numbered) } }
    }

    /** Last few lines already emitted, oldest first, so the status screen is never blank on open. */
    fun recent(): List<String> = synchronized(recentLines) { recentLines.toList() }

    /** `listener` on the main thread, for every line from now on. Returns what to pass to [stopObserving]. */
    fun observe(listener: (String) -> Unit): (String) -> Unit {
        listeners += listener
        return listener
    }

    fun stopObserving(listener: (String) -> Unit) {
        listeners -= listener
    }

    fun close() {
        server.close()
        io.execute {
            runCatching { writer?.flush() }
            runCatching { writer?.close() }
            writer = null
        }
        io.shutdown()
    }

    private fun open() {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        file = File(dir, "events-$stamp-$part.jsonl")
        writer = BufferedWriter(OutputStreamWriter(file.outputStream(), StandardCharsets.UTF_8))
        written = 0L
    }

    /** I/O thread only. */
    private fun append(line: String) {
        val w = writer ?: return
        try {
            w.write(line)
            w.write("\n")
            w.flush()
            written += line.length + 1
            if (written >= ROTATE_BYTES) {
                w.close()
                part += 1
                open()
            }
        } catch (e: IOException) {
            Log.w(TAG, "could not write an event to ${file.name}: $e")
        }
    }

    /**
     * A line-delimited TCP server on loopback. Whoever connects gets everything from
     * that moment on; a client that goes away is dropped on the next write. No
     * protocol, no acknowledgement: a slow reader simply falls behind and is
     * disconnected when its buffer fills, because a stale picture of the screen is
     * worse than none.
     */
    private class LineServer {
        private var server: ServerSocket? = null
        private val clients = CopyOnWriteArrayList<Socket>()
        private val writeLock = Any()

        fun start() {
            val s = try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getLoopbackAddress(), PORT), 2)
                }
            } catch (e: IOException) {
                Log.w(TAG, "the line socket on port $PORT could not be opened: $e")
                return
            }
            server = s
            Thread({
                while (!s.isClosed) {
                    val c = try {
                        s.accept()
                    } catch (e: IOException) {
                        break
                    }
                    clients += c
                    Log.i(TAG, "a reader connected to port $PORT")
                }
            }, "ball-tracker-lines").apply { isDaemon = true }.start()
        }

        fun send(line: String) {
            if (clients.isEmpty()) return
            val bytes = (line + "\n").toByteArray(StandardCharsets.UTF_8)
            for (c in clients.toList()) {
                try {
                    val out = c.getOutputStream()
                    synchronized(writeLock) {
                        out.write(bytes)
                        out.flush()
                    }
                } catch (e: IOException) {
                    clients -= c
                    runCatching { c.close() }
                }
            }
        }

        fun close() {
            runCatching { server?.close() }
            for (c in clients) runCatching { c.close() }
            clients.clear()
        }
    }
}
