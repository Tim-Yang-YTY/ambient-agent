package app.balltracker

import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// Local fixture only. No device data or credentials.
fun main() {
    val client=OkHttpClient()
    val done=CountDownLatch(1)
    val data=StringBuilder()
    var result:LiveWire.Reply?=null
    val ws=client.newWebSocket(Request.Builder().url("ws://127.0.0.1:19281").build(),object:WebSocketListener(){
        override fun onMessage(webSocket:WebSocket,text:String) {
            val e=JSONObject(text)
            when(e.getString("type")){
                "session.created" -> webSocket.send(LiveWire.session().toString())
                "session.updated" -> {
                    webSocket.send(LiveWire.text(LiveWire.question("调大字体",listOf("声音","显示和亮度"))).toString())
                    webSocket.send(LiveWire.event("response.create").toString())
                }
                "response.text.delta" -> data.append(e.getString("delta"))
                "response.done" -> { result=LiveWire.parse(data.toString(),2); done.countDown() }
            }
        }
        override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) { done.countDown() }
    })
    try {
        check(done.await(6,TimeUnit.SECONDS))
        check(result==LiveWire.Reply(2,"点显示和亮度"))
        println("PASS local WebSocket fixture: session, text, deltas, candidate 2")
    } finally {
        ws.cancel()
        client.dispatcher.executorService.shutdownNow()
        client.connectionPool.evictAll()
    }
}
