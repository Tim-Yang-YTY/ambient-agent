package app.balltracker

import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * The other direction: a line-delimited command socket on 127.0.0.1:9301, for the agent
 * on the phone (or a computer behind `adb forward tcp:9301 tcp:9301`). Every line must
 * carry the token from `tracker/control-token`; without it, nothing happens.
 *
 * This is the only way in. 9300 stays read-only.
 */
internal class ControlServer(
    private val token: String,
    private val onCommand: (JSONObject) -> JSONObject,
) {
    companion object {
        const val PORT = 9301
    }

    private var server: ServerSocket? = null

    fun start() {
        val s = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getLoopbackAddress(), PORT), 2)
            }
        } catch (e: IOException) {
            Log.w(EventSink.TAG, "the control socket on port $PORT could not be opened: $e")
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
                Thread({ serve(c) }, "ball-tracker-control-client").apply { isDaemon = true }.start()
            }
        }, "ball-tracker-control").apply { isDaemon = true }.start()
        Log.i(EventSink.TAG, "commands go to 127.0.0.1:$PORT (token required)")
    }

    private fun serve(c: Socket) {
        try {
            val reader = c.getInputStream().bufferedReader(StandardCharsets.UTF_8)
            val writer = c.getOutputStream()
            reader.forEachLine { line ->
                val reply = try {
                    val cmd = JSONObject(line)
                    if (cmd.optString("token") != token) {
                        JSONObject().put("ok", false).put("error", "bad_token")
                    } else {
                        onCommand(cmd)
                    }
                } catch (e: Exception) {
                    JSONObject().put("ok", false).put("error", e.message ?: "bad_json")
                }
                writer.write((reply.toString() + "\n").toByteArray(StandardCharsets.UTF_8))
                writer.flush()
            }
        } catch (e: IOException) {
            Log.i(EventSink.TAG, "a control client went away")
        } finally {
            runCatching { c.close() }
        }
    }

    fun close() {
        runCatching { server?.close() }
        server = null
    }
}
