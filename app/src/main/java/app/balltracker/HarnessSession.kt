package app.balltracker

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.*
import android.media.*
import android.util.Base64
import android.view.WindowManager
import android.view.Gravity
import android.graphics.PixelFormat
import android.widget.TextView
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.ArrayBlockingQueue

/** Native media stays independent from model inference; all UI work runs on main. */
internal class HarnessSession(private val svc:TrackerService,private val overlay:GuideOverlay,
    private val ball:()->BallOverlay?,private var goal:String,private val visual:Boolean) {
    private val main=Handler(Looper.getMainLooper())
    private val captureWorker=Executors.newSingleThreadExecutor()
    private val audioQueue=ArrayBlockingQueue<Pair<Int,ByteArray>>(64)
    private var owner=""
    private var sequence=0L
    private var stateRevision=0L
    private val playbackLock=Any()
    private fun controls(root:android.view.accessibility.AccessibilityNodeInfo):org.json.JSONArray {
        val out=org.json.JSONArray()
        UiTree.candidates(root,48).filter { LiveWire.safeLabel(it.label) }.forEach {
            out.put(JSONObject().put("label",it.label).put("bounds",it.bounds.flattenToString()))
        }
        return out
    }
    private var badge:TextView?=null
    private val wm=svc.getSystemService(WindowManager::class.java)
    private fun status(text:String) { badge?.text="麦克风与画面已共享 · $text · 停止 ×" }
    private var recorder:AudioRecord?=null
    private var speaker:AudioTrack?=null
    @Volatile private var playbackEpoch=0
    @Volatile var active=true
        private set
    private val actions=HarnessActions(svc)
    private val connection=HarnessConnection({ event -> main.post { if(active) event(event) } },{ main.post { stop() } })
    private val scan:Runnable=object:Runnable {
        override fun run() {
            if(!active) return
            val root=svc.windowRoot()
            if(!svc.canObserve() || root==null || root.packageName?.toString()!=owner || UiTree.hasPassword(root)) { stop(); return }
            if(Build.VERSION.SDK_INT<34) { stop(); return }
            val capturedAt=System.currentTimeMillis()
            val before=controls(root)
            val window=root.windowId
            svc.takeLiveScreenshot(root.windowId,captureWorker,object:AccessibilityService.TakeScreenshotCallback {
                override fun onFailure(errorCode:Int) { main.post { stop() } }
                override fun onSuccess(result:AccessibilityService.ScreenshotResult) {
                    val bytes=runCatching { result.hardwareBuffer.use { buffer ->
                        val bmp=Bitmap.wrapHardwareBuffer(buffer,result.colorSpace) ?: error("buffer")
                        val scale=minOf(1.0,1024.0/maxOf(bmp.width,bmp.height))
                        val small=Bitmap.createScaledBitmap(bmp,(bmp.width*scale).toInt(),(bmp.height*scale).toInt(),true)
                        try { ByteArrayOutputStream().use { out-> small.compress(Bitmap.CompressFormat.JPEG,65,out); out.toByteArray() } }
                        finally { if(small!==bmp) small.recycle(); bmp.recycle() }
                    } }.getOrNull()
                    main.post {
                        if(!active) return@post
                        if(svc.currentAppPackage()!=owner) { stop(); return@post }
                        val current=svc.windowRoot()
                        if(current==null || current.windowId!=window || controls(current).toString()!=before.toString()) {
                            main.postDelayed(this@HarnessSession.scan,100); return@post
                        }
                        if(current!=null && bytes!=null && bytes.size<=185000) {
                            connection.frame(++sequence,capturedAt,owner,Base64.encodeToString(bytes,Base64.NO_WRAP),before)
                        }
                        main.postDelayed(this@HarnessSession.scan,1000)
                    }
                }
            })
        }
    }
    fun start(pkg:String) {
        val token=LiveSetup.access?.key ?: return stop()
        owner=pkg
        badge=TextView(svc).apply {
            text="连接中 · 停止 ×"; textSize=13f
            setTextColor(android.graphics.Color.WHITE)
            background=AndeeSkin.tinted(svc,AndeeSkin.dp(svc,18))
            setPadding(16,12,16,12)
            importantForAccessibility=android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setOnClickListener { stop() }
        }
        val params=WindowManager.LayoutParams(-2,-2,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT).apply { gravity=Gravity.TOP or Gravity.END; y=24 }
        if(runCatching { wm.addView(badge,params) }.isFailure) { stop(); return }
        connection.connect(token)
    }
    private fun event(event:JSONObject) {
        when(event.optString("type")) {
            "host.ready" -> { startAudio(); connection.goal(goal); main.post(scan) }
            "session.state" -> {
                val revision=event.optLong("revision",0)
                if(revision>stateRevision) {
                    stateRevision=revision
                    status(when(event.optString("phase")) {
                        "listening"->"聆听中"; "executing"->"执行中"; "verifying"->"核对结果"
                        "needs_user"->"等待你确认"; "takeover"->"你来操作"; else->"连接中"
                    })
                }
            }
            "playback.clear","host.generation" -> synchronized(playbackLock) { playbackEpoch++; audioQueue.clear(); speaker?.pause(); speaker?.flush(); speaker?.play() }
            "model.audio" -> {
                val bytes=runCatching { Base64.decode(event.optString("pcm"),Base64.DEFAULT) }.getOrNull()
                if(bytes!=null && !audioQueue.offer(playbackEpoch to bytes)) stop()
            }
            "model.text" -> {
                val p=ball()?.position() ?: (0 to 0)
                overlay.say(event.optString("text"),p.first,p.second,ball()?.sidePx() ?: 120,false,null,emptyList())
            }
            "host.action" -> {
                connection.receipt(actions.execute(event,connection.sessionId,connection.generation,sequence))
            }
            "model.error" -> stop()
        }
    }
    private fun startAudio() {
        val min=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
        val input=runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,maxOf(min,4096)) }.getOrNull()
        if(input==null || input.state!=AudioRecord.STATE_INITIALIZED) { input?.release(); stop(); return }
        recorder=input
        speaker=AudioTrack(AudioManager.STREAM_MUSIC,24000,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT,
            maxOf(8192,AudioTrack.getMinBufferSize(24000,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT)),AudioTrack.MODE_STREAM).also { it.play() }
        input.startRecording()
        Thread {
            val bytes=ByteArray(640)
            while(active) { val n=runCatching { input.read(bytes,0,bytes.size) }.getOrDefault(-1); if(n<=0) break; connection.audio(bytes.copyOf(n)) }
        }.apply { isDaemon=true; name="harness-microphone"; start() }
        Thread {
            while(active) {
                val chunk=audioQueue.poll(100,java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                var offset=0
                while(active && chunk.first==playbackEpoch && offset<chunk.second.size) {
                    val written=synchronized(playbackLock) {
                        if(chunk.first!=playbackEpoch) -1 else runCatching { speaker?.write(chunk.second,offset,chunk.second.size-offset,AudioTrack.WRITE_NON_BLOCKING) ?: -1 }.getOrDefault(-1)
                    }
                    if(written<0) break
                    if(written==0) Thread.sleep(5) else offset+=written
                }
            }
        }.apply { isDaemon=true; name="harness-playback"; start() }
    }
    fun setGoal(next:String) { goal=next; connection.interrupt(); connection.goal(next) }
    fun owns(pkg:String)=pkg==owner
    fun changed() {}
    fun stop() {
        if(!active) return
        active=false; main.removeCallbacksAndMessages(null); playbackEpoch++; audioQueue.clear()
        badge?.let { runCatching { wm.removeView(it) } }; badge=null
        recorder?.let { runCatching { it.stop() }; runCatching { it.release() } }; recorder=null
        speaker?.let { runCatching { it.pause() }; runCatching { it.flush() }; runCatching { it.release() } }; speaker=null
        connection.close(); captureWorker.shutdown(); overlay.clear(); ball()?.dock()
    }
}
