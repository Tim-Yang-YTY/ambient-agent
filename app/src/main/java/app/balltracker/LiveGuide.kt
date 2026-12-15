package app.balltracker

import android.accessibilityservice.AccessibilityService
import android.graphics.*
import android.os.*
import android.util.Base64
import android.view.*
import android.widget.*
import okhttp3.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One explicit, foreground-app-scoped live session. All transitions run on the main looper. */
internal class LiveGuide(
    private val svc:TrackerService, private val overlay:GuideOverlay,
    private val ball:()->BallOverlay?, private val goal:String, private val visual:Boolean
) {
    companion object {
        private val client by lazy { OkHttpClient.Builder().followRedirects(false)
            .followSslRedirects(false).pingInterval(15,TimeUnit.SECONDS).build() }
        private val worker=Executors.newSingleThreadExecutor()
    }
    private val main=Handler(Looper.getMainLooper())
    private val wm=svc.getSystemService(WindowManager::class.java)
    private var badge:TextView?=null
    private var socket:WebSocket?=null
    private var owner=""
    private var revision=0L
    private var ready=false
    private var waiting=false
    private var committed=false
    private var count=0
    private var lastAt=0L
    private var sent=""
    private var input=""
    private val output=StringBuilder()
    private val timeout=Runnable { stop("实时连接超时，已停止") }
    private val scan=Runnable { update() }
    var active=true
        private set
    private fun toast(s:String) = Toast.makeText(svc,s,Toast.LENGTH_SHORT).show()
    fun stop(reason:String="") {
        if(!active) return
        active=false
        input=""
        sent=""
        output.setLength(0)
        main.removeCallbacksAndMessages(null)
        socket?.cancel()
        socket=null
        badge?.let { runCatching { wm.removeView(it) } }
        badge=null
        overlay.clear()
        ball()?.dock()
        if(reason.isNotEmpty()) toast(reason)
    }
    private fun status(s:String) {
        badge?.text=(if(visual) "窗口" else "文字")+" · "+s+"  ×"
    }
    fun start(pkg:String) {
        val auth=LiveSetup.access ?: return stop("请先在跟随球中配置实时指引")
        if(pkg.isBlank() || pkg==svc.packageName || LiveWire.sensitive(goal)) return stop("请在非敏感应用中发起")
        owner=pkg
        val v=TextView(svc).apply {
            textSize=13f
            setTextColor(Color.WHITE)
            background=AndeeSkin.tinted(svc,AndeeSkin.dp(svc,18))
            val u=AndeeSkin.dp(svc,10)
            setPadding(u,u,u,u)
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setOnClickListener { stop("已停止实时指引") }
        }
        badge=v
        status("连接中")
        val lp=WindowManager.LayoutParams(-2,-2,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply { gravity=Gravity.TOP or Gravity.END; x=12; y=12 }
        if(runCatching { wm.addView(v,lp) }.isFailure) return stop("无法显示停止按钮")
        main.postDelayed({ stop("实时指引已到 3 分钟上限") },180000)
        main.postDelayed(timeout,15000)
        val req=Request.Builder().url(auth.url).header("Authorization","Bearer "+auth.key).build()
        socket=client.newWebSocket(req,object:WebSocketListener(){
            override fun onMessage(webSocket:WebSocket,text:String) {
                main.post { if(active) runCatching { receive(JSONObject(text)) }.onFailure { stop("实时回复格式异常") } }
            }
            override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?) {
                main.post { stop("连接失败，请检查网络、北京工作空间和密钥") }
            }
            override fun onClosing(webSocket:WebSocket,code:Int,reason:String) { main.post { stop("实时连接已关闭") } }
        })
    }
    private fun send(o:JSONObject) {
        if(active && socket?.send(o.toString())!=true) stop("实时连接已断开")
    }
    private fun receive(o:JSONObject) {
        when(o.optString("type")) {
            "session.created" -> send(LiveWire.session())
            "session.updated" -> if(!ready) {
                ready=true
                main.removeCallbacks(timeout)
                update()
            }
            "input_audio_buffer.committed" -> if(committed) {
                committed=false
                send(LiveWire.imageRequest(input))
            }
            "response.text.delta","response.output_text.delta" -> {
                output.append(o.optString("delta"))
                if(output.length>2048) stop("已忽略过长回复")
            }
            "response.text.done","response.output_text.done" -> if(output.isEmpty()) output.append(o.optString("text"))
            "response.done" -> if(waiting) {
                val result=o.optJSONObject("response")
                val responseStatus=result?.optString("status").orEmpty()
                if(responseStatus.isNotEmpty() && responseStatus!="completed") return stop("本轮未完成，已停止")
                if(output.isEmpty()) {
                    val text=result?.optJSONArray("output")?.optJSONObject(0)?.optJSONArray("content")?.optJSONObject(0)?.optString("text")
                    output.append(text.orEmpty())
                }
                main.removeCallbacks(timeout)
                waiting=false
                val now=frame() ?: return
                if(sent!=now.signature) { changed(); return }
                val reply=LiveWire.parse(output.toString(),now.items.size) ?: return stop("未识别到可靠提示，已停止")
                if(reply.id<0) return stop("本次指引结束")
                val target=now.items.getOrNull(reply.id-1)?.bounds
                val b=ball()
                var (x,y)=b?.position() ?: (0 to 0)
                val side=b?.sidePx() ?: 120
                val dm=svc.resources.displayMetrics
                if (target!=null && Rect.intersects(Rect(x,y,x+side,y+side),target)) {
                    y=if(target.centerY()>dm.heightPixels/2) dm.heightPixels/5 else dm.heightPixels*3/4
                    b?.moveTo(x,y)
                }
                val covered=now.obstacles.toMutableList()
                badge?.let { v ->
                    val p=IntArray(2)
                    v.getLocationOnScreen(p)
                    covered.add(Rect(p[0],p[1],p[0]+v.width,p[1]+v.height))
                    if(target!=null && Rect.intersects(covered.last(),target)) {
                        val lp=v.layoutParams as WindowManager.LayoutParams
                        lp.gravity=Gravity.TOP or (if (lp.gravity and Gravity.END == Gravity.END) Gravity.START else Gravity.END)
                        runCatching { wm.updateViewLayout(v,lp) }
                    }
                }
                overlay.ring(target)
                overlay.say(reply.hint,x,y,side,x>dm.widthPixels/2,target,covered)
                status("停止")
            }
            "error" -> stop("实时服务返回错误，请检查模型权限和额度")
        }
    }
    fun owns(pkg:String) = pkg==owner
    fun gesture() {
        if (!active) return
        // Custom views sometimes change pixels but retain the same accessible nodes.
        if (visual) revision++
        overlay.clear()
        if (!visual) sent=""
        changed()
    }
    fun changed() {
        if(active && ready && !main.hasCallbacks(scan)) main.postDelayed(scan,220)
    }
    private class Frame(val window:Int,val items:List<UiTree.Cand>,val obstacles:List<Rect>,revision:Long) {
        val signature="$window:$revision:"+items.joinToString { it.label+it.bounds.toShortString() }
    }
    private fun frame():Frame? {
        val root=svc.windowRoot()
        if(!svc.canObserve() || root==null || root.packageName?.toString()!=owner) {
            stop("已离开共享应用"); return null
        }
        if(svc.imeTop()>0) {
            overlay.clear()
            status("输入暂停")
            sent=""
            if (!main.hasCallbacks(scan)) main.postDelayed(scan,600)
            return null
        }
        if(UiTree.hasPassword(root) || UiTree.labels(root,80).any { LiveWire.sensitive(it.first) }) {
            stop("敏感页面，已停止"); return null
        }
        val items=UiTree.candidates(root,48).filter { !it.editable && LiveWire.safeLabel(it.label) }.take(28)
        return Frame(root.windowId,items,UiTree.obstacles(root),revision)
    }
    private fun update() {
        if(!active || !ready) return
        val f=frame() ?: return
        if(f.signature==sent) return
        overlay.clear()
        if(waiting) return
        if(!visual && f.items.isEmpty()) { status("等待控件"); return }
        val delay=lastAt+(if(visual) 1500 else 750)-SystemClock.elapsedRealtime()
        if(delay>0) { main.postDelayed(scan,delay); return }
        if(++count>24) return stop("已达 24 轮上限")
        sent=f.signature
        input=LiveWire.question(goal,f.items.map { it.label })
        output.setLength(0)
        waiting=true
        lastAt=SystemClock.elapsedRealtime()
        status("分析中")
        main.postDelayed(timeout,16000)
        if(visual && Build.VERSION.SDK_INT>=34) capture(f)
        else {
            send(LiveWire.text(input))
            send(LiveWire.event("response.create"))
        }
    }
    @android.annotation.TargetApi(34)
    private fun capture(f:Frame) {
        val callback=object:AccessibilityService.TakeScreenshotCallback {
            override fun onFailure(errorCode:Int) { main.post { stop("窗口不可共享，已停止") } }
            override fun onSuccess(result:AccessibilityService.ScreenshotResult) {
                val bytes=runCatching {
                    result.hardwareBuffer.use { buf ->
                        val bmp=Bitmap.wrapHardwareBuffer(buf,result.colorSpace) ?: error("buffer")
                        val scale=minOf(1.0,1024.0/maxOf(bmp.width,bmp.height))
                        val small=Bitmap.createScaledBitmap(bmp,(bmp.width*scale).toInt(),(bmp.height*scale).toInt(),true)
                        val out=ByteArrayOutputStream()
                        try { check(small.compress(Bitmap.CompressFormat.JPEG,65,out)); out.toByteArray() }
                        finally { if(small!==bmp) small.recycle(); bmp.recycle() }
                    }
                }.getOrNull()
                main.post {
                    if(!active) return@post
                    if(bytes==null || bytes.size>185000) { stop("画面不可用，已停止"); return@post }
                    val fresh=frame()
                    if(fresh?.signature!=f.signature) {
                        main.removeCallbacks(timeout)
                        waiting=false
                        sent=""
                        changed()
                        return@post
                    }
                    val image=Base64.encodeToString(bytes,Base64.NO_WRAP)
                    val silence=Base64.encodeToString(ByteArray(32000),Base64.NO_WRAP)
                    repeat(2) {
                        send(LiveWire.event("input_audio_buffer.append").put("audio",silence))
                        send(LiveWire.event("input_image_buffer.append").put("image",image))
                    }
                    committed=true
                    send(LiveWire.event("input_audio_buffer.commit"))
                }
            }
        }
        runCatching { svc.takeScreenshotOfWindow(f.window,worker,callback) }.onFailure { stop("窗口共享未授权") }
    }
}
