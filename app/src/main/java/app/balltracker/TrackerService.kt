package app.balltracker

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.res.Configuration
import android.graphics.Rect
import android.view.Display
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import net.kuafuai.andee.ui.ball.Mood
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Follows what the person does on the phone and says it as a stream of events
 * ([Events]). It cannot act: the service is declared without `canPerformGestures`, so
 * there is no tap, swipe or key this code could send even if it wanted to.
 *
 * What it keeps track of, and why each one is in the stream:
 *
 * - **which screen** (`screen`, `app_open`): the home screen, or an app, or back. Every
 *   later signal is read against this — a pause on the home screen and a pause inside a
 *   form are different things.
 * - **taps** (`tap`, `long_tap`): where, in which app, and on the home screen, on what.
 * - **scrolls** (`scroll`): on the home screen these are page turns.
 * - **what the home screen shows once it stops moving** (`home_items`): the icons and
 *   widgets in front, by label and position, so a reader can tell "the app is not on this
 *   page" from "the app is right there".
 * - **turning pages without opening anything** (`wander`): the clearest "I can't find it"
 *   there is.
 * - **no tap, scroll or screen change for a while** (`idle`).
 *
 * Text tapped inside other apps is recorded by length only ([maskText]); the home
 * screen's labels are public enough to name. Nothing is sent anywhere but the phone's
 * own loopback ([EventSink]).
 */
class TrackerService : AccessibilityService() {
    companion object {
        /** A new screen often announces itself two or three times in a row; one line. */
        private const val SCREEN_SETTLE_MS = 200L

        /** The home screen keeps redrawing for a moment after a page turn; wait for it. */
        private const val HOME_SETTLE_MS = 700L
        private const val SCROLL_THROTTLE_MS = 250L
        private const val IDLE_AFTER_MS = 8_000L
        private const val IDLE_LONG_AFTER_MS = 30_000L
        private const val FLIP_WINDOW_MS = 20_000L
        private const val FLIPS_THAT_WANDER = 5
        private const val WANDER_MUTE_MS = 30_000L
        private const val MAX_HOME_NODES = 600
        private const val MAX_HOME_ITEMS = 120

        /** The running service, for the app's own screen. Null while it is switched off. */
        @Volatile
        var instance: TrackerService? = null
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private val reader = Executors.newSingleThreadExecutor { r -> Thread(r, "ball-tracker-read").apply { isDaemon = true } }
    private val stuck = StuckWatch()

    private lateinit var sink: EventSink
    private lateinit var apps: Apps
    private var ball: BallOverlay? = null
    private var overlay: GuideOverlay? = null
    private var live: HarnessSession? = null
    fun endLive() { live?.stop(); live = null }
    private var guide: GuideController? = null
    private var coach: Coach? = null
    private var nudgeStore: NudgeStore? = null
    private var nudgeUi: NudgeUi? = null
    private var control: ControlServer? = null
    private var ask: AskPanel? = null

    // ---- what is in front ----
    private var screenPkg: String? = null
    private var screenCls: String? = null
    private var shownPkg: String? = null
    private var shownCls: String? = null
    private var onHome = false
    private var lastApp: String? = null

    // ---- timing ----
    private var lastUserEventAt = 0L
    private var idleStage = 0
    private var lastScrollAt = 0L
    private var lastTapAt = 0L
    private var wanderMutedUntil = 0L
    private val flips = ArrayDeque<Long>()

    @Volatile
    private var homeSignature = ""

    @Volatile
    private var paused = false
    internal fun canObserve(): Boolean = !paused && instance === this &&
        (getSystemService(POWER_SERVICE) as PowerManager).isInteractive &&
        !(getSystemService(KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked

    internal fun allowOffer() = canObserve() && ask?.isShowing() != true &&
        !guideShowing() && imeTop() == 0

    private val screenSettled = Runnable { emitScreen() }
    private val homeSettled = Runnable { reader.execute { readHome() } }
    private val idleTick = object : Runnable {
        override fun run() {
            checkIdle()
            main.postDelayed(this, 1_000L)
        }
    }

    override fun onServiceConnected() {
        instance = this
        paused = getSharedPreferences("ambient", MODE_PRIVATE).getBoolean("paused", false)
        apps = Apps(packageManager, packageName, contentResolver)
        sink = EventSink(applicationContext).also { it.start() }
        val maps = MapCatalog.loadAll(this)
        reader.execute { MapCatalog.warmIndexes() }
        emit(Events.base("maps.loaded").put("count", maps))
        ensureBall()
        // The pointing layer and the command socket belong to this service, so both go
        // away with it. The socket needs the token written next to the event log.
        val ov = GuideOverlay(this)
        overlay = ov
        // Coco's loop, on a phone: the coach reads the screen and judges the moment,
        // the store decides whether *this* kind of offer has worked here, and the card
        // is the weakest way to say it. Nothing is tapped by us.
        val ns = NudgeStore(applicationContext)
        nudgeStore = ns
        val co = Coach(this, ns) { emit(it) }
        coach = co
        if (!paused) co.start()
        val gc = GuideController(this, { ball }, ov, { coach }) { emit(it) }
        guide = gc
        gc.warmUp()
        ask = AskPanel(
            this,
            onAsk = { q ->
                live?.let { session -> if(session.active) { session.setGoal(q); return@AskPanel } }
                val pkg = currentAppPackage().orEmpty()
                if (LiveSetup.access != null && pkg.isNotBlank() && pkg != packageName) {
                    endLive()
                    gc.dismiss()
                    live = HarnessSession(this, ov, { ball }, q, true).also { it.start(pkg) }
                } else gc.ask(q)
            },
            onLive = { q ->
                val pkg=currentAppPackage().orEmpty()
                if(LiveSetup.access==null) Toast.makeText(this,"先配置实时连接",Toast.LENGTH_SHORT).show()
                else if(pkg.isNotBlank() && pkg!=packageName) {
                    endLive(); gc.dismiss()
                    live=HarnessSession(this,ov,{ ball },q,true).also { it.start(pkg) }
                }
            },
            onClosed = { restore -> if (restore) ball?.morphBack() },
            ballBottom = { ball?.visualBottom() ?: 0 },
            imeTop = { imeTop() },
        )
        val nu = NudgeUi(
            this,
            ns,
            gate = { nudgeGate() },
            ballAt = {
                ball?.let { b ->
                    val (x, y) = b.position()
                    Triple(x, y, b.sidePx())
                }
            },
            run = { n ->
                if (n.goal.isBlank()) ask?.show(false) else gc.acceptOffer(n.goal)
            },
            openChat = { n ->
                ask?.show(
                    voice = false,
                    prefill = n.goal,
                    context = coach?.contextLine(),
                )
            },
        )
        nudgeUi = nu
        co.nudges = { n -> nu.post(n) }
        control = ControlServer(controlToken()) { cmd ->
            if (!canObserve() && cmd.optString("cmd") !in listOf("ping", "status", "clear", "panel_hide"))
                return@ControlServer JSONObject().put("ok", false).put("error", "paused_or_locked")
            when (cmd.optString("cmd")) {
                // Test hook: open the ask panel without a tap, for the keyboard check.
                "panel" -> {
                    main.post {
                        ask?.show(
                            cmd.optBoolean("voice", false),
                            cmd.optString("prefill").takeIf { it.isNotBlank() },
                        )
                    }
                    JSONObject().put("ok", true)
                }
                "panel_hide" -> {
                    main.post { ask?.hide() }
                    JSONObject().put("ok", true)
                }
                // Debug hook: what this phone calls its apps.
                "apps" -> gc.listApps()
                // Debug hook: which windows the service can see, IME included.
                "windows" -> gc.windowsDebug()
                else -> gc.handle(cmd)
            }
        }.also { it.start() }
        main.removeCallbacks(idleTick)
        main.postDelayed(idleTick, 1_000L)
        // A service that comes up knows nothing about what is in front until the screen
        // changes; asking now means the first line of the stream is already true.
        sink.emit(
            Events.base("session.start")
                .put("sdk", Build.VERSION.SDK_INT)
                .put("device", Build.MODEL)
                .put("paused", paused)
                .put("ball", ball != null)
                .put("control_port", ControlServer.PORT)
                .toString(),
        )
        if (!canObserve()) return
        val currentPkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        screenPkg = currentPkg
        if (currentPkg != null && !apps.isSelf(currentPkg) && !apps.isFurniture(currentPkg)) {
            shownPkg = currentPkg
            onHome = apps.isHome(currentPkg)
            emit(
                Events.base("screen")
                    .put("pkg", currentPkg)
                    .put("app", apps.label(currentPkg))
                    .put("home", onHome),
            )
            if (onHome) reader.execute { readHome() }
        }
    }

    override fun onDestroy() {
        endLive()
        main.removeCallbacks(idleTick)
        main.removeCallbacks(screenSettled)
        main.removeCallbacks(homeSettled)
        main.removeCallbacks(reanchorTick)
        control?.close()
        control = null
        ask?.destroy()
        ask = null
        nudgeUi?.remove()
        nudgeUi = null
        nudgeStore = null
        coach?.stop()
        coach = null
        guide?.destroy()
        overlay?.remove()
        overlay = null
        guide = null
        reader.shutdown()
        ball?.remove()
        ball = null
        if (::sink.isInitialized) sink.close()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {
        endLive()
        nudgeUi?.remove()
        ask?.hide()
        guide?.dismiss()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ball?.keepOnScreen(newConfig)
        // A font- or display-size step is applied by recreating the screen.
        guide?.onConfigurationChanged()
    }

    /** The ball can only appear once the overlay grant exists, which may be after this started. */
    fun ensureBall() {
        if (ball != null) return
        val b = BallOverlay(
            context = this,
            onTap = tap@{
                if (!canObserve()) return@tap
                emit(Events.base("ball.tap").put("home", onHome))
                ball?.ack()
                guide?.dismiss()
                nudgeUi?.dismissAll()
                // Typed request: the field belongs at the bottom, under the thumb.
                ball?.morphBack()
                ask?.show(voice = false)
            },
            onDoubleTap = { setPaused(!paused) },
            onLongPress = hold@{
                if (!canObserve()) return@hold
                guide?.dismiss()
                nudgeUi?.dismissAll()
                // Voice: the ball leaves the edge, stands at the top and grows;
                // the field opens under it, the way Andee's card grows out of its ball.
                ball?.morphToVoice()
                main.postDelayed({ if (canObserve()) ask?.show(voice = true) }, 120L)
            },
        )
        if (b.show()) {
            b.setPaused(paused)
            ball = b
        }
    }

    fun setPaused(p: Boolean) {
        if (paused == p) return
        paused = p
        getSharedPreferences("ambient", MODE_PRIVATE).edit().putBoolean("paused", p).apply()
        ball?.setPaused(p)
        idleStage = 0
        if (p) {
            endLive()
            main.removeCallbacks(reanchorTick)
            main.removeCallbacks(screenSettled)
            main.removeCallbacks(homeSettled)
            ask?.hide()
            nudgeUi?.remove()
            guide?.dismiss()
            coach?.stop()
            stuck.reset()
            flips.clear()
            lastUserEventAt = 0L
        } else coach?.start()
        emit(Events.base(if (p) "tracking.paused" else "tracking.resumed").put("home", onHome))
    }

    /** The app was opened: the ball comes up from the icon and settles at the edge. */
    fun playLaunch() {
        if (paused) return
        emit(Events.base("ball.launch"))
        ball?.popFromApp()
    }

    fun isPaused(): Boolean = paused

    // ---- the events themselves ----

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !::sink.isInitialized || !canObserve()) return
        val pkg = event.packageName?.toString() ?: screenPkg ?: return
        live?.let { session ->
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !session.owns(pkg)) {
                endLive()
            } else if (session.owns(pkg) && event.eventType in listOf(
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_VIEW_CLICKED,
                AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            )) session.changed()
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED && guide?.needsRefresh() == true) {
            scheduleReanchor()
        }
        if (apps.isSelf(pkg)) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> onWindowState(pkg, event.className?.toString())
            AccessibilityEvent.TYPE_VIEW_CLICKED -> onTap(event, pkg, long = false)
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> onTap(event, pkg, long = true)
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> onScroll(event, pkg)
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_END -> {
                android.util.Log.i(EventSink.TAG, "touch.end")
                guide?.onUserGesture()
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> if (onHome || apps.isHome(pkg)) scheduleHomeRead()
        }
        // While a guide is on screen, the target may have moved or gone. Re-read once
        // things settle, rather than on every content change.
        if (guide?.needsRefresh() == true &&
            (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        ) {
            scheduleReanchor()
        }
    }

    private val reanchorTick = Runnable { guide?.reanchor() }

    private fun scheduleReanchor() {
        if (!main.hasCallbacks(reanchorTick)) main.postDelayed(reanchorTick, 90L)
    }

    private fun onWindowState(pkg: String, cls: String?) {
        if (apps.isFurniture(pkg)) return
        if (!apps.isActivity(pkg, cls)) return
        screenPkg = pkg
        screenCls = cls
        noteUserEvent()
        main.removeCallbacks(screenSettled)
        main.postDelayed(screenSettled, SCREEN_SETTLE_MS)
    }

    /** Main thread, after the screen had a moment to settle. */
    private fun emitScreen() {
        if (!canObserve()) return
        val pkg = screenPkg ?: return
        val cls = screenCls
        if (pkg == shownPkg && cls == shownCls) return
        nudgeUi?.remove()
        val wasHome = onHome
        val home = apps.isHome(pkg)
        val o = Events.base("screen")
            .put("pkg", pkg)
            .put("app", apps.label(pkg))
            .put("home", home)
        if (!cls.isNullOrEmpty()) o.put("cls", cls)
        emit(o)
        shownPkg = pkg
        shownCls = cls
        when (stuck.onScreen("$pkg/${cls ?: ""}", System.currentTimeMillis())) {
            StuckWatch.Signal.PING_PONG -> {
                emit(Events.base("stuck.ping_pong"))
                coach?.onStuck("ping_pong")
            }
            else -> Unit
        }
        if (!home) coach?.onScreenSettled()
        if (!home) guide?.onPackageChanged(pkg)
        if (home) {
            guide?.onHome()
            if (!wasHome) {
                emit(Events.base("home").put("from", lastApp?.let { apps.label(it) } ?: ""))
                ball?.mood(Mood.CALM, 0L)
            }
            onHome = true
            scheduleHomeRead()
            return
        }
        onHome = false
        main.removeCallbacks(homeSettled)
        flips.clear()
        homeSignature = ""
        if (wasHome || lastApp != pkg) {
            emit(Events.base("app_open").put("pkg", pkg).put("app", apps.label(pkg)).put("from", if (wasHome) "home" else "app"))
            ball?.mood(Mood.HAPPY, 1_500L)
        }
        lastApp = pkg
    }

    private fun onTap(event: AccessibilityEvent, pkg: String, long: Boolean) {
        val now = noteUserEvent()
        val home = apps.isHome(pkg) || (onHome && apps.isHome(screenPkg))
        val r = Rect()
        runCatching { event.source?.getBoundsInScreen(r) }
        if (!long && !r.isEmpty) guide?.onTap(r)
        // Rage taps are counted before the duplicate-announcement filter below: the
        // filter exists for the launcher (one press, two events), and hiding the second
        // event would also hide a real burst on one control. Home is excluded because
        // that is exactly where the duplicates come from.
        if (!long && !home && !r.isEmpty) {
            when (stuck.onTap(r.centerX(), r.centerY(), now)) {
                StuckWatch.Signal.RAGE_TAP -> {
                    emit(Events.base("stuck.rage_tap"))
                    coach?.onStuck("rage_tap")
                }
                else -> Unit
            }
        }
        // Two clicks for one press happen (a launcher announcing both its icon and the
        // folder behind it): the second within 150 ms is the same tap.
        if (!long && now - lastTapAt < 150L) return
        lastTapAt = now
        val o = Events.base(if (long) "long_tap" else "tap")
            .put("pkg", pkg)
            .put("app", apps.label(pkg))
            .put("home", home)
        event.className?.let { o.put("view", it.toString()) }
        if (!r.isEmpty) o.put("bounds", Events.bounds(r))
        val text = event.text?.firstOrNull { it.isNotBlank() }?.toString().orEmpty()
        if (text.isNotEmpty()) o.put("text", if (home) Events.clip(text) else maskText(text))
        val desc = event.contentDescription?.toString().orEmpty()
        if (desc.isNotEmpty()) o.put("desc", if (home) Events.clip(desc) else maskText(desc))
        emit(o)
        // A tap on something that is not clickable is one of Coco's "stuck" signals.
        val clickable = runCatching { event.source?.isClickable }.getOrNull() ?: false
        coach?.onTap(clickable)
        if (!long) ball?.ack()
    }

    private fun onScroll(event: AccessibilityEvent, pkg: String) {
        val now = noteUserEvent()
        // The only signal a custom-drawn slider leaves for us.
        guide?.onScroll()
        if (guide?.hasTarget() == true) scheduleReanchor()
        val home = apps.isHome(pkg)
        if (home) {
            flips.addLast(now)
            while (flips.isNotEmpty() && now - flips.first() > FLIP_WINDOW_MS) flips.removeFirst()
            if (flips.size >= FLIPS_THAT_WANDER && now > wanderMutedUntil) {
                wanderMutedUntil = now + WANDER_MUTE_MS
                emit(Events.base("wander").put("flips", flips.size).put("window_ms", FLIP_WINDOW_MS))
                ball?.mood(Mood.CONCERNED, 4_000L)
            }
        }
        if (now - lastScrollAt < SCROLL_THROTTLE_MS) return
        lastScrollAt = now
        val o = Events.base("scroll")
            .put("pkg", pkg)
            .put("app", apps.label(pkg))
            .put("home", home)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            o.put("dx", event.scrollDeltaX).put("dy", event.scrollDeltaY)
        }
        o.put("x", event.scrollX).put("y", event.scrollY).put("items", event.itemCount)
        emit(o)
        if (home) scheduleHomeRead()
    }

    private fun scheduleHomeRead() {
        main.removeCallbacks(homeSettled)
        main.postDelayed(homeSettled, HOME_SETTLE_MS)
    }

    /**
     * Reader thread. What the home screen shows, by label and position, once it has
     * stopped moving. Only when it changed: the same page read again is not news.
     */
    private fun readHome() {
        if (!canObserve()) return
        val root = try {
            rootInActiveWindow
        } catch (e: Exception) {
            null
        } ?: return
        val rootPkg = root.packageName?.toString()
        if (apps.isSelf(rootPkg) || !apps.isHome(rootPkg)) return
        val items = JSONArray()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_HOME_NODES && items.length() < MAX_HOME_ITEMS) {
            val n = queue.removeFirst()
            seen++
            val label = n.text?.toString()?.takeIf { it.isNotBlank() }
                ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            if (label != null && !n.isPassword && !label.contains("当前位置") && n.isClickable) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (!r.isEmpty && r.width() > 0 && r.height() > 0) {
                    items.put(
                        JSONObject()
                            .put("label", Events.clip(label, 30))
                            .put("bounds", Events.bounds(r))
                            .put("clickable", n.isClickable),
                    )
                }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let(queue::addLast)
            }
        }
        val labels = ArrayList<String>(items.length())
        for (i in 0 until items.length()) labels.add(items.getJSONObject(i).optString("label"))
        if (!canObserve()) return
        val signature = labels.joinToString("|")
        if (signature == homeSignature) return
        homeSignature = signature
        emit(Events.base("home_items").put("count", items.length()).put("items", items))
    }

    private fun checkIdle() {
        if (!canObserve()) {
            if (!paused && (guideShowing() || ask?.isShowing() == true)) onInterrupt()
            nudgeUi?.remove()
            return
        }
        if (paused || lastUserEventAt == 0L) return
        val idle = System.currentTimeMillis() - lastUserEventAt
        if (idleStage == 0 && idle >= IDLE_AFTER_MS) {
            idleStage = 1
            emit(Events.base("idle").put("after_ms", idle).put("home", onHome).put("app", screenPkg?.let { apps.label(it) } ?: ""))
        } else if (idleStage == 1 && idle >= IDLE_LONG_AFTER_MS) {
            idleStage = 2
            emit(Events.base("idle_long").put("after_ms", idle).put("home", onHome))
        }
    }

    /** A tap, a scroll or a change of screen: the person is doing something. */
    private fun noteUserEvent(): Long {
        val now = System.currentTimeMillis()
        lastUserEventAt = now
        idleStage = 0
        return now
    }

    /** Inside other apps a label is personal (a name, a message); its length is not. */
    private fun maskText(s: String): String = "[${s.length} chars]"

    /** A token for the command socket, kept next to the event log where the host can read it. */
    private fun controlToken(): String {
        val dir = File(getExternalFilesDir(null) ?: filesDir, "tracker").apply { mkdirs() }
        val f = File(dir, "control-token")
        val existing = runCatching { if (f.exists()) f.readText().trim() else "" }.getOrDefault("")
        if (existing.isNotEmpty()) return existing
        val fresh = UUID.randomUUID().toString().replace("-", "").take(16)
        runCatching { f.writeText(fresh) }
        return fresh
    }

    /** The stream, for the app's own screen to follow. Null before the service is up. */
    internal fun events(): EventSink? = if (::sink.isInitialized) sink else null

    /**
     * Top edge of the soft keyboard, or 0 when it is not up. The accessibility window
     * list is the only place an overlay window can see the IME: a floating window gets
     * no IME insets and its visible frame is the whole display.
     */
    internal fun imeTop(): Int {
        val ws = runCatching { windows }.getOrNull() ?: return 0
        var top = 0
        for (w in ws) {
            if (w == null || w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
            val r = Rect()
            w.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0 && (top == 0 || r.top < top)) top = r.top
        }
        return top
    }

    /** The active window, for the coach's reading. Our own overlay is filtered out. */
    internal fun windowRoot(): AccessibilityNodeInfo? =
        runCatching { rootInActiveWindow }.getOrNull()

    @android.annotation.TargetApi(30)
    internal fun takeLiveScreenshot(windowId: Int, executor: java.util.concurrent.Executor,
        callback: AccessibilityService.TakeScreenshotCallback) {
        if (Build.VERSION.SDK_INT >= 34) takeScreenshotOfWindow(windowId, executor, callback)
        else takeScreenshot(Display.DEFAULT_DISPLAY, executor, callback)
    }

    internal fun currentAppPackage(): String? =
        runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()

    internal fun appLabel(pkg: String): String =
        if (::apps.isInitialized) apps.label(pkg) else pkg

    internal fun isHomePkg(pkg: String): Boolean =
        ::apps.isInitialized && apps.isHome(pkg)

    /** True while a ring is up: the judge must not stack a second suggestion on top. */
    internal fun guideShowing(): Boolean =
        guide?.busy() == true || overlay?.isRinging() == true

    /**
     * When the card may go up (andee's gate, reduced to what a phone can see).
     * While any of these holds, the card waits; it is retried until its TTL runs out.
     */
    private fun nudgeGate(): NudgeUi.Gate {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        return when {
            paused -> NudgeUi.Gate.WAIT
            !pm.isInteractive || km.isKeyguardLocked -> NudgeUi.Gate.WAIT
            ask?.isShowing() == true || imeTop() != 0 -> NudgeUi.Gate.WAIT
            guideShowing() -> NudgeUi.Gate.WAIT
            currentAppPackage() == packageName -> NudgeUi.Gate.WAIT
            else -> NudgeUi.Gate.SHOW
        }
    }

    private fun emit(o: JSONObject) {
        if (!::sink.isInitialized) return
        sink.emit(o.toString())
    }
}
