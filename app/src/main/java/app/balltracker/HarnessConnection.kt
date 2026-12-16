package app.balltracker

import okhttp3.*
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Transport only. Qwen credentials and model protocol belong to the TS daemon. */
internal class HarnessConnection(
    private val onEvent:(JSONObject)->Unit,
    private val onClosed:()->Unit,
) {
    private val client=OkHttpClient.Builder().pingInterval(15,TimeUnit.SECONDS).build()
    @Volatile private var socket:WebSocket?=null
    @Volatile private var ready=false
    @Volatile private var closed=false
    @Volatile var sessionId:String=""
        private set
    @Volatile var generation:Int=0
        private set
    private var clockOffset=0L
    fun connect(token:String) {
        require(token.length>=32 && !closed && socket==null)
        // Reach the host with adb reverse tcp:19301 tcp:19301.
        val request=Request.Builder().url("ws://127.0.0.1:19301")
            .header("Authorization","Bearer $token").build()
        socket=client.newWebSocket(request,object:WebSocketListener() {
            override fun onMessage(webSocket:WebSocket,text:String) {
                if(closed) return
                val event=runCatching { JSONObject(text) }.getOrNull() ?: return close()
                when(event.optString("type")) {
                    "session.identity" -> {
                        sessionId=event.getString("sessionId")
                        generation=event.getInt("generation")
                        clockOffset=event.getLong("serverTime")-System.currentTimeMillis()
                    }
                    "host.ready" -> ready=sessionId.isNotEmpty()
                    "host.generation" -> generation=event.getInt("generation")
                    "session.state" -> if(event.optString("sessionId")!=sessionId) return
                    "model.audio","model.text","host.action" -> if(event.optString("sessionId")!=sessionId || event.optInt("generation",-1)!=generation) return
                }
                onEvent(event)
            }
            override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) { close() }
            override fun onClosed(webSocket:WebSocket,code:Int,reason:String) { close() }
        })
    }
    fun audio(pcm:ByteArray):Boolean = ready && !closed && pcm.size in 2..32000 && pcm.size%2==0 && socket?.send(pcm.toByteString())==true
    fun frame(sequence:Long,capturedAt:Long,pkg:String,jpeg:String,controls:org.json.JSONArray=org.json.JSONArray()):Boolean {
        if(!ready || closed) return false
        val observation=JSONObject().put("sessionId",sessionId).put("generation",generation)
            .put("sequence",sequence).put("capturedAt",capturedAt+clockOffset).put("packageName",pkg).put("controls",controls)
        return socket?.send(JSONObject().put("type","host.frame").put("observation",observation).put("jpeg",jpeg).toString())==true
    }
    fun interrupt() { if(!closed) socket?.send(JSONObject().put("type","host.interrupt").toString()) }
    fun goal(text:String) { if(ready && !closed) socket?.send(JSONObject().put("type","host.goal").put("text",text.take(240)).toString()) }
    fun receipt(event:JSONObject) { if(ready && !closed) socket?.send(event.toString()) }
    @Synchronized fun close() {
        if(closed) return
        closed=true; ready=false
        socket?.cancel(); socket=null
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
        onClosed()
    }
}
