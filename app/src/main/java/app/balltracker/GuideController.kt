package app.balltracker

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * One guide at a time: find the control, stand the ball beside it, ring it, tether the
 * ball to it, and type one line. Every command comes from [ControlServer] and is run on
 * the main thread, because `rootInActiveWindow` and the overlay both belong there.
 */
internal class GuideController(
    private val svc: TrackerService,
    private val ball: () -> BallOverlay?,
    private val overlay: GuideOverlay,
    private val coach: () -> Coach?,
    private val emitEvent: (JSONObject) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val density = svc.resources.displayMetrics.density

    private var hit: UiTree.Hit? = null

    // "我打算这样" — shown only for a multi-step offer, before the ring starts moving.
    private var plannedQuery: String? = null
    private var plannedStart: (() -> Unit)? = null
    private val planCard = PlanCard(
        svc,
        onStart = { startPlanned() },
        onCancel = { cancelPlan() },
    )

    /**
     * The ring says where; the words say what. There is no tether: a line from the ball
     * to the control reads as a second pointer and competes with the ring.
     */
    private var sayText: String? = null
    private var ballOnRight = false

    /** Labels and controls on this screen: the bubble must not sit on any of them. */
    private var obstacles: List<Rect> = emptyList()

    /** Where the last line was placed; diagnostic only. */
    private var lastBubble: Rect? = null

    // What the person asked for, and the map that answers it.
    private var appMap: AppMap? = null
    private var goalScreen: String? = null
    private var goalElement: String? = null
    private var liveTarget: String? = null // no map: the best label on this screen
    private var lastTarget: String? = null
    private var repeats = 0
    private var steps = 0
    private var askRetry = 0
    private var hideTick: Runnable? = null
    private var noteTick: Runnable? = null
    private var settleTick: Runnable? = null
    private var settleRetries = 0
    private var stepRetries = 0
    private var pendingFp: String? = null
    private var pendingBounds: Rect? = null
    private var stableRetries = 0

    // Postcondition tracking: a slider, switch or field keeps its label after the
    // person acts, so "done" is a change in its state, not its disappearance.
    private var watch: UiTree.Hit? = null
    private var watchTick: Runnable? = null
    private var stateChangedAt = 0L
    private var stateLabel = ""
    // Controls whose state is not exposed (Settings' slider draws its own): a touch
    // gesture that stops is the completion signal.
    private var gestureTarget = false
    private var gestureTick: Runnable? = null

    // The fast decision model: one small choice per dead end, never on the map's path.
    private val decider = Decider()
    private var deciding = false
    private var epoch = 0L
    private var decisionId = 0L
    private var pointedApp: String? = null
    private var lastScroll = 0L
    private var observedTap = false
    private var lastIme = -1
    private var recipeApp: String? = null
    private var watchingRecipe = false
    private var nextScan = 0L
    fun needsRefresh() = hit != null || watchingRecipe

    // A free-choice step, such as choosing a shop, has no fixed target.
    // Resume only once the next concrete control is enabled in the original app.
    private fun checkRecipeProgress() {
        val now = android.os.SystemClock.uptimeMillis()
        if (!watchingRecipe || now < nextScan || !svc.canObserve()) return
        nextScan = now + 320L
        val root = svc.windowRoot() ?: return
        if (root.packageName?.toString() != recipeApp) { clear(true); return }
        val next = recipe?.steps?.getOrNull(recipeIndex + 1) ?: return
        if (next.targets.isEmpty()) return
        val candidate = UiTree.findNode(root, next.targets) ?: return
        if (candidate.label !in next.targets || !actionable(candidate)) return
        watchingRecipe = false
        decisionId++
        deciding = false
        advanceRecipe()
    }

    fun busy() = deciding || planCard.isShowing() || hit != null || searchTarget != null || pendingGoal != null

    private fun later(delay: Long, action: () -> Unit) {
        val ticket = epoch
        main.postDelayed({ if (ticket == epoch && svc.canObserve()) action() }, delay)
    }

    fun onScroll() {
        lastScroll = android.os.SystemClock.uptimeMillis()
        onUserGesture()
    }

    fun onTap(rect: Rect) {
        val target = hit ?: return
        if (Rect.intersects(rect, target.bounds)) observedTap = true
    }

    private fun begin(query: String): JSONObject {
        if (!svc.canObserve()) return fail("paused_or_locked")
        clear(dock = false)
        return askInternal(query)
    }
    private var goalText: String? = null
    private var lastModelLabel: String? = null
    private var lastModelAt = 0L

    // Cross-screen and cross-app navigation: open the app that owns the answer, and
    // when the control is below the fold, say which way to slide and re-read after.
    private val appFinder = AppFinder(svc)
    private var waitingApp: String? = null
    private var pendingGoal: String? = null
    private var searchTarget: String? = null
    private var scrollMisses = 0

    // An errand recipe (订外卖, 打车…): steps that span screens and apps.
    private var recipe: Recipes.Recipe? = null
    private var recipeIndex = 0

    // A one-app intent: a settings page, "闹钟" in Clock, "搜索" in Taobao. Local labels
    // only, so the common request never waits for a network answer.
    private var route: Intents.Route? = null
    private var hopIndex = 0
    private var hopArmed = false
    private var routeQuery: String? = null
    private var liveTargets: List<String> = emptyList()
    /** The pointer is on a dialog's way out, not on the step itself. */
    private var detour = false

    // A short script that spans apps. Guidance only: the person still does every tap,
    // and opening the next app is theirs too.
    private data class TaskStep(
        val pkg: String,
        val goal: String,
        val read: Boolean,
        /** The screen that, once reached, means this step is done. */
        val until: String? = null,
    )

    private var task: List<TaskStep>? = null
    private var taskIndex = 0
    private var waitingFor: String? = null

    /** Ways out of an informational dialog. Never anything that gives consent. */
    private val DISMISS_LABELS = listOf(
        "Got it", "Skip", "Later", "No thanks", "Not now", "Use without an account",
        "知道了", "跳过", "以后再说", "暂不", "不再提示", "关闭",
        // A tab or a login page can stand between the person and the home screen.
        "回到首页", "返回首页", "首页",
    )

    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()

    fun hasTarget(): Boolean = hit != null

    /** Read the app list and open the connection before the first request needs them. */
    fun warmUp() {
        appFinder.warmUp()
        decider.warmUp()
    }

    /** Debug: the interactive window list, including whether the IME is visible. */
    fun windowsDebug(): JSONObject {
        val arr = JSONArray()
        for (w in runCatching { svc.windows }.getOrNull().orEmpty()) {
            val r = Rect()
            w.getBoundsInScreen(r)
            arr.put(
                JSONObject()
                    .put("type", w.type)
                    .put("layer", w.layer)
                    .put("active", w.isActive)
                    .put("focused", w.isFocused)
                    .put("bounds", Events.bounds(r))
                    .put("pkg", runCatching { w.root?.packageName?.toString() ?: "" }.getOrDefault("")),
            )
        }
        return ok().put("windows", arr)
    }

    /** Debug: every launchable app and its label, for calibrating the routing table. */
    fun listApps(): JSONObject {
        val arr = JSONArray()
        for (a in appFinder.list()) {
            arr.put(JSONObject().put("pkg", a.pkg).put("label", a.label))
        }
        return ok().put("count", arr.length()).put("apps", arr)
    }

    /** A new request, or a tap on the ball, puts the previous bubble away at once. */
    fun dismiss() {
        waitingApp = null
        pendingGoal = null
        if (busy() || sayText != null) {
            // Taking over counts as closing a suggestion: reject this goal for a while.
            coach()?.dismiss("ball")
        }
        clear(dock = true)
    }

    /**
     * A bubble is a hint, not a poster: it goes away on its own after a few seconds. If
     * the step is still needed, the next screen change points at it again.
     */
    private fun armHide(ms: Long = 8000L) {
        disarmHide()
        val tick = Runnable {
            if (task != null) {
                // A task outlives its bubble: re-point instead of giving up, unless we are
                // waiting for the person to open the next app.
                if (waitingFor == null) advance()
                return@Runnable
            }
            if (hit != null || sayText != null) {
                emitEvent(Events.base("guidance.expired"))
                // A timeout is not a rejection (Coco's rule): put the bubble away, but
                // keep the goal so the shadow judge can still see whether the person
                // is stuck on it.
                clear(dock = true, keepGoal = true)
            }
        }
        hideTick = tick
        main.postDelayed(tick, ms)
    }

    private fun disarmHide() {
        hideTick?.let { main.removeCallbacks(it) }
        hideTick = null
    }

    fun handle(cmd: JSONObject): JSONObject = when (cmd.optString("cmd")) {
        // Closing a suggestion is a rejection, not a timeout: it earns a cooldown.
        "dismiss" -> onMain {
            coach()?.dismiss("explicit")
            clear(dock = true)
            ok()
        }
        "guide" -> {
            val targets = cmd.optString("text").split(',', '，')
                .map { it.trim() }.filter { it.isNotEmpty() }
            val say = cmd.optString("say").takeIf { it.isNotBlank() }
            onMain { guide(targets, say, cmd.optBoolean("speak", true)) }
        }
        "ask" -> onMain { begin(cmd.optString("q")) }
        "task" -> onMain { startModelTask() }
        "reanchor" -> onMain { reanchor(); ok() }
        "clear" -> onMain { clear(cmd.optBoolean("dock", true)); ok() }
        "dock" -> onMain { clear(dock = true); ok() }
        "say" -> onMain {
            val text = cmd.optString("text").takeIf { it.isNotBlank() } ?: return@onMain fail("no_text")
            val (bx, by) = ball()?.position() ?: (0 to 0)
            val s = ball()?.sidePx() ?: dp(76)
            overlay.say(text.take(60), bx, by, s, true, null, emptyList())
            ok()
        }
        "status" -> onMain { status() }
        "nudge" -> onMain {
            coach()?.debugNudge()
            ok()
        }
        // UI-only helpers for the plan board's waiting state.
        "plan_test" -> onMain {
            val b = ball()
            val (bx, by) = b?.position() ?: (0 to 0)
            val s = b?.sidePx() ?: dp(76)
            planCard.show(listOf("Display & touch", "Dark theme"), bx, by, s)
            planCard.markStarted()
            planCard.progress("Display & touch")
            ok()
        }
        "plan_step" -> onMain {
            planCard.progress(cmd.optString("text"))
            ok()
        }
        // Test hook: press the plan card's 开始, which is otherwise a UI-only control.
        "plan_start" -> onMain {
            startPlanned()
            ok()
        }
        "plan_hide" -> onMain {
            planCard.hide()
            ok()
        }
        "dump" -> onMain { dump(cmd.optInt("limit", 40)) }
        "probe" -> onMain {
            val root = runCatching { svc.rootInActiveWindow }.getOrNull()
                ?: return@onMain fail("no_window")
            ok().put("nodes", UiTree.probe(root, cmd.optString("text")))
        }
        "scrollable" -> onMain {
            val root = runCatching { svc.rootInActiveWindow }.getOrNull()
                ?: return@onMain fail("no_window")
            val sc = UiTree.scrollable(root) ?: return@onMain fail("none")
            val r = Rect()
            sc.getBoundsInScreen(r)
            ok().put("cls", sc.className?.toString() ?: "").put("bounds", Events.bounds(r))
        }
        "trace" -> onMain {
            val root = runCatching { svc.rootInActiveWindow }.getOrNull()
                ?: return@onMain fail("no_window")
            ok().put("chain", UiTree.traceNode(root, cmd.optString("text")))
        }
        "ping" -> ok().put("pong", true)
        else -> fail("unknown_cmd")
    }

    private fun guide(targets: List<String>, say: String?, speak: Boolean): JSONObject {
        if (targets.isEmpty()) return fail("no_text")
        if (!svc.canObserve()) return fail("paused_or_locked")
        clear(false)
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return fail("no_window")
        pointedApp = root.packageName?.toString()
        val found = UiTree.find(root, targets)
            ?: return fail("not_found").put("tried", JSONArray(targets))
        if (AmbientPolicy.review(found.label)) {
            note("请自行核对信息，确认后由你操作")
            return ok().put("review", true)
        }
        // A direct guide is a goal too: the shadow judge should be able to read it.
        coach()?.onGoalSet(found.label, null, null, null, found.label)
        hit = found
        watch = found
        // A direct guide has no map goal, but the app's map still knows the control's
        // kind: a slider is "拖动", not "点".
        val semantic = AppMap.load(svc, root.packageName?.toString().orEmpty())
            ?.elementByText(found.label)?.semantic
        val slider = semantic == "slider"
        gestureTarget = slider
        liveTarget = found.label
        stateChangedAt = 0L
        startWatch()
        val verb = if (slider) "拖动" else "点"
        sayText = if (speak) (say ?: "$verb『${found.label.take(18)}』") else null
        armHide(if (slider) 60_000L else 8000L)
        val b = ball()
        val s = b?.sidePx() ?: dp(76)
        obstacles = obstaclesAround(root, found.bounds)
        val (bx, by) = anchorFor(found.bounds, s, obstacles)
        b?.moveTo(bx, by)
        paint(found.bounds, bx, by, s, retype = true)
        coach()?.onGuidanceShown()
        armHide()
        scheduleSettle(found.fp)
        val ev = Events.base("guidance.shown")
            .put("source", when {
                detour -> "detour"
                waitingApp != null -> "app"
                route != null -> "route"
                recipe != null -> "recipe"
                lastModelLabel == found.label -> "model"
                else -> "local"
            })
            .put("fp", found.fp)
            .put("chars", found.label.length)
            .put("clickable", found.clickable)
            .put("range", found.range ?: -1f)
            .put("checked", found.checked ?: false)
            .put("bounds", Events.bounds(found.bounds))
            .put("ball_rect", JSONArray().put(bx).put(by).put(s).put(s))
        lastBubble?.let { ev.put("bubble", Events.bounds(it)) }
        emitEvent(ev)
        return ok()
            .put("fp", found.fp)
            .put("bounds", Events.bounds(found.bounds))
            .put("ball", JSONArray().put(bx).put(by).put(s))
    }

    /** A request from the ball: "把字体调大", typed or heard. */
    fun ask(query: String): JSONObject = onMain { begin(query) }

    /**
     * An accepted nudge. Coco says what it is about to do before it does it; so do we,
     * but only when the map shows more than one step. A single step starts at once.
     */
    fun acceptOffer(query: String): JSONObject = onMain {
        clear(dock = false)
        val plan = computePlan(query)
        if (plan != null && plan.size >= 2) {
            val b = ball()
            val (bx, by) = b?.position() ?: (0 to 0)
            val s = b?.sidePx() ?: dp(76)
            plannedQuery = query
            plannedStart = null
            planCard.show(plan, bx, by, s)
            emitEvent(Events.base("plan.shown").put("steps", plan.size))
            ok()
        } else {
            askInternal(query)
        }
    }

    /** The plan for [query] from here, in the person's words. Null when nothing to show. */
    private fun computePlan(query: String): List<String>? {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == svc.packageName) return null
        val map = AppMap.load(svc, pkg) ?: return listOf(query)
        val goal = map.findGoal(query) ?: return listOf(query)
        val target = goal.second
        val cur = map.identify(UiTree.labels(root, 60).map { it.first })
        if (cur == null || cur.id == goal.first.id) return listOf(target.text)
        val path = map.path(cur.id, goal.first.id) ?: return listOf(target.text)
        val steps = path.map { it.text }.toMutableList()
        steps.add(target.text)
        return if (steps.size > 4) steps.take(4) else steps
    }

    private fun startPlanned() {
        val q = plannedQuery
        val action = plannedStart
        plannedQuery = null
        plannedStart = null
        planCard.markStarted()
        emitEvent(Events.base("plan.started"))
        // The list stays up while the guide walks: it is the round's own panel, and it
        // ticks as each step is pointed at. It comes down with the ring (clear()).
        when {
            action != null -> action()
            q != null -> askInternal(q)
        }
    }

    private fun cancelPlan() {
        planCard.hide()
        waitingApp = null
        pendingGoal = null
        recipeApp = null
        watchingRecipe = false
        recipe = null
        recipeIndex = 0
        plannedQuery = null
        plannedStart = null
        task = null
        taskIndex = 0
        waitingFor = null
        coach()?.dismiss("plan_cancel")
        clear(dock = true)
        emitEvent(Events.base("plan.cancelled"))
    }

    /** The window belongs to this controller; the service takes it down with it. */
    fun destroy() {
        clear(dock = false)
        planCard.remove()
        plannedQuery = null
    }

    private fun askInternal(query: String): JSONObject {
        if (!svc.canObserve()) return fail("paused_or_locked")
        val q = query.trim()
        if (q.isEmpty()) return fail("empty")
        val root = runCatching { svc.rootInActiveWindow }.getOrNull()
        val pkg = root?.packageName?.toString() ?: ""
        // Right after the panel goes away the active window can still be ours, or null
        // for a frame. Wait for the app underneath rather than reading our own UI.
        if (root == null || pkg == svc.packageName) {
            if (askRetry < 5) {
                askRetry += 1
                later(70L) { askInternal(query) }
                return fail("retry")
            }
            askRetry = 0
            return fail("no_window")
        }
        askRetry = 0
        goalText = q
        emitEvent(Events.base("ask.begin").put("chars", q.length).put("app", svc.appLabel(pkg)))
        // "打开设置" while in Settings is done, not a question for a model.
        val openName = q.removePrefix("打开").removePrefix("进入").removePrefix("启动").trim()
        if (openName != q && openName.isNotEmpty()) {
            val hasTask = listOf("搜", "找", "发", "买", "订单", "外卖", "打车", "导航", "新建", "写", "编辑")
                .any { openName.contains(it) }
            val here = Goal.key(svc.appLabel(pkg))
            val want = Goal.key(openName)
            if (!hasTask && here.isNotEmpty() && want.isNotEmpty() &&
                (here.contains(want) || want.contains(here))
            ) {
                clear(dock = true)
                note("到了，这就是『${svc.appLabel(pkg)}』")
                return ok()
            }
        }
        // Whole-errand knowledge first: if this is 订外卖, the answer may live in 美团.
        Recipes.find(q)?.let { r ->
            val target = appFinder.find(r.appLabel)
            if (target == null) {
                note("没找到『${r.appLabel}』，先在应用市场装一下")
                return fail("app_missing").put("app", r.appLabel)
            }
            if (!sameFamily(target.pkg, pkg)) return guideToApp(root, pkg, target, q)
            return startRecipe(r, q)
        }
        // Then a one-app intent: a Settings page, "闹钟" in Clock, "搜索" in Taobao.
        // Local labels only; this is the path that must not wait for a model.
        Intents.resolve(q)?.let { r -> return startIntent(root, pkg, r, q) }
        val map = AppMap.load(svc, pkg)
            ?: MapCatalog.forPackage(pkg)
            ?: MapCatalog.forLabel(svc.appLabel(pkg))
        appMap = map
        goalScreen = null
        goalElement = null
        liveTarget = null
        liveTargets = emptyList()
        lastTarget = null
        repeats = 0
        steps = 0

        val byMap = map?.findGoal(q)
        if (byMap != null) {
            goalScreen = byMap.first.id
            goalElement = byMap.second.text
        } else {
            // No map, or the map does not know this word: try the screen itself.
            var best: String? = null
            var bestScore = 0.0
            val nq = Goal.norm(q)
            for ((label, _) in UiTree.labels(root, 60)) {
                val sc = Goal.similarity(nq, Goal.norm(label))
                if (sc > bestScore) {
                    bestScore = sc
                    best = label
                }
            }
            if (best != null && bestScore >= 0.45) {
                liveTarget = best
                liveTargets = listOf(best)
            }
        }
        coach()?.onGoalSet(q, if (map != null) pkg else null, goalScreen, goalElement, liveTarget)
        emitEvent(Events.base("guidance.ask").put("chars", q.length).put("mapped", byMap != null))

        if (goalElement == null && liveTarget == null) {
            // The answer may live in another app: name it and pick up when it opens.
            appFinder.find(q)?.let { app ->
                if (app.pkg != pkg) return guideToApp(root, pkg, app, q)
            }
            // Otherwise let the fast model pick one control off this screen.
            return decideNext(root, q)
        }
        return advance()
    }

    /**
     * A named app and the words to look for inside it. The app is opened first if it is
     * not in front; the person taps the icon, and the request resumes when the app opens.
     */
    private fun startIntent(
        root: AccessibilityNodeInfo,
        pkg: String,
        r: Intents.Route,
        q: String,
    ): JSONObject {
        val app = if (r.appKeys.isEmpty()) null else appFinder.findAny(r.appKeys)
        if (app == null) {
            // Some intents name the app by a word the launcher does not use; if the
            // current screen already belongs to it, the labels are still worth trying.
            val current = Goal.key(svc.appLabel(pkg))
            val here = r.appKeys.any { k -> Goal.key(k).let { it.isNotEmpty() && current.contains(it) } }
            if (!here) {
                note("没找到『${r.appKeys.firstOrNull() ?: "应用"}』，先在应用市场装一下")
                return fail("app_missing")
            }
        }
        if (app != null && !sameFamily(app.pkg, pkg)) return guideToApp(root, pkg, app, q)
        if (r.hops.isEmpty()) {
            note("你在『${app?.label ?: svc.appLabel(pkg)}』里了")
            clear(dock = true)
            return ok()
        }
        route = r
        routeQuery = q
        hopIndex = 0
        hopArmed = false
        liveTargets = emptyList()
        appMap = null
        goalScreen = null
        goalElement = null
        liveTarget = null
        lastTarget = null
        repeats = 0
        steps = 0
        coach()?.onGoalSet(q, null, null, null, null)
        emitEvent(Events.base("guidance.intent").put("id", r.id).put("hops", r.hops.size))
        return runRoute()
    }

    /**
     * Walk an intent's hops. A hop that matches only a page title (the header of the
     * page we already opened) is behind us; a hop that is not on screen but a list can
     * reveal becomes "slide up/down"; a hop that is not in this app at all ends at the
     * app's own search box, with the word to type.
     */
    private fun runRoute(): JSONObject {
        val r = route ?: return fail("no_route")
        val q = routeQuery.orEmpty()
        val searchObj = Intents.searchObject(q)
        var guard = 0
        while (guard++ < 8) {
            val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return fail("no_window")
            val hop = r.hops.getOrNull(hopIndex) ?: break
            val found = UiTree.findNode(root, hop)
            if (found != null) {
                val screen = Rect()
                root.getBoundsInScreen(screen)
                // The title bar of the page we are already on carries the same words as
                // the row that opened it. It is not a control, and pointing at it would
                // trap the route on its own header.
                val titleLike = !found.selfClickable && !found.editable &&
                    found.range == null && found.checked == null && !found.selected &&
                    found.bounds.top < screen.height() * 0.08f
                if (actionable(found) && !titleLike && !found.selected) {
                    liveTargets = hop
                    lastTarget = found.label
                    hopArmed = true
                    val out = pointAt(root, found, routeWords(found, searchObj, r), slider = found.range != null)
                    // A navigation hop can sit on screen while the person reads it.
                    armHide(60_000L)
                    return out
                }
                if (!titleLike && !found.selected) {
                    if (instructScroll(root, hop.first())) return ok().put("scroll", true)
                    clear(true)
                    note("没找到可用的入口")
                    return fail("inactive_target")
                }
                hopIndex++
                continue
            }
            // A login page or a tab in front of the home screen is not the screen.
            val way = UiTree.findNode(root, DISMISS_LABELS)
            if (way != null && actionable(way) && !way.selected && way.label in DISMISS_LABELS && hop.none { it == way.label }) {
                detour = true
                return pointAt(root, way, "先点『${way.label.take(14)}』")
            }
            val next = r.hops.getOrNull(hopIndex + 1)
            if (next != null && UiTree.findNode(root, next)?.let { actionable(it) && it.label in next } == true) {
                hopIndex++
                continue
            }
            if (instructScroll(root, hop.first())) return ok().put("scroll", true)
            val box = searchBox(root)
            if (box != null) {
                val hint = searchObj ?: r.settingsHint ?: q
                liveTargets = hop
                return pointAt(root, box, "在搜索框输入『${hint.take(16)}』")
            }
            clear(dock = true)
            note("这页没找到『${hop.first()}』")
            return fail("route_dead_end").put("hop", hopIndex)
        }
        route = null
        clear(dock = true)
        return ok()
    }

    private fun actionable(h: UiTree.NodeHit): Boolean =
        h.clickable || h.editable || h.range != null || h.checked != null || h.selected

    private fun routeWords(found: UiTree.NodeHit, searchObj: String?, r: Intents.Route): String {
        val label = found.label
        return when {
            found.range != null -> "拖动『${label.take(14)}』"
            found.editable -> if (searchObj.isNullOrBlank()) "在这里输入" else "输入『${searchObj.take(14)}』"
            label == "搜索设置项" || label == "搜索" || label == "Search" ->
                if (searchObj.isNullOrBlank()) "点『${label.take(14)}』" else "在搜索框输入『${searchObj.take(14)}』"
            r.id.startsWith("weibo") -> "点『${label.take(14)}』写一条"
            else -> "点『${label.take(18)}』"
        }
    }

    /** A search field on this screen: the way out of any app we have no table for. */
    private fun searchBox(root: AccessibilityNodeInfo): UiTree.NodeHit? {
        UiTree.findNode(root, listOf("搜索设置项", "搜索", "Search", "搜一搜", "查找"))?.let { return it }
        return UiTree.firstEditable(root)
    }

    /**
     * One step: read the screen, work out whether the goal is here or one hop away, and
     * point at it. Called again whenever the pointed control disappears, so a multi-screen
     * map becomes a walk instead of a single hint.
     */
    private fun advance(): JSONObject {
        if (detour) {
            // The dialog is gone; the step it was covering is still the current one.
            detour = false
            route?.let { return runRoute() }
            recipe?.let { return runRecipeStep() }
            if (liveTargets.isNotEmpty()) return stepAny(liveTargets)
        }
        route?.let {
            // The control we pointed at is gone: its hop is done, walk to the next one.
            if (hopArmed) {
                hopIndex += 1
                hopArmed = false
            }
            return runRoute()
        }
        recipe?.let { return advanceRecipe() }
        steps += 1
        if (steps > 20) {
            clear(dock = true)
            return fail("too_many_steps")
        }
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return fail("no_window")
        val map = appMap
        val gs = goalScreen
        val ge = goalElement
        val target: String?
        if (map != null && gs != null && ge != null) {
            val labels = UiTree.labels(root, 60).map { it.first }
            val cur = map.identify(labels)
            val taskStep = task?.getOrNull(taskIndex)
            if (taskStep?.until != null && cur?.id == taskStep.until) {
                planCard.complete(taskStep.goal)
                taskIndex += 1
                return runTaskStep()
            }
            if (taskStep != null && taskStep.read && cur != null && cur.id == gs) {
                return readNow(root, taskStep)
            }
            target = when {
                cur == null -> null
                cur.id == gs -> ge
                else -> map.firstHop(cur.id, gs)?.text
            }
            if (target == null) {
                if (task != null && cur == null) {
                    // Off the map mid-task: wait for the person to come back rather than
                    // throwing the task away.
                    note("这一页我不认识，先返回刚才那页")
                    return fail("off_path")
                }
                goalText?.let { g -> if (!deciding) return decideNext(root, g) }
                note(if (cur == null) "这一页我不认识" else "这里没找到去那儿的入口")
                clear(dock = true)
                return fail(if (cur == null) "unknown_screen" else "no_path")
            }
        } else {
            if (liveTargets.isEmpty() && liveTarget != null) liveTargets = listOf(liveTarget!!)
            if (liveTargets.isEmpty()) {
                val g = goalText
                if (g != null && !deciding) return decideNext(root, g)
                clear(dock = true)
                return fail("no_goal")
            }
            target = liveTargets.first()
        }
        if (target == lastTarget) {
            repeats += 1
            if (repeats >= 2) {
                clear(dock = true)
                return fail("loop")
            }
        } else {
            repeats = 0
            stepRetries = 0
            stableRetries = 0
            pendingFp = null
            pendingBounds = null
            lastTarget = target
            overlay.tick()
        }
        return stepAny(liveTargets.ifEmpty { listOf(target!!) })
    }

    /**
     * Point at [target]: the ball moves next to the control, the ring marks it, and one
     * short line says what to do there. Nothing is tapped — the person is the only actor.
     * The bubble has a life of its own ([armHide]), so it never sits on the screen forever.
     */
    private fun step(target: String): JSONObject = stepAny(listOf(target))

    private fun stepAny(targets: List<String>): JSONObject {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return fail("no_window")
        val pkg = root.packageName?.toString()
        val found = UiTree.findNode(root, targets)?.takeIf { actionable(it) }
        if (found == null) {
            // A new screen animates its rows in; a control can be present but report
            // mid-animation bounds. Wait briefly before deciding it is not here.
            if (stepRetries < 6) {
                stepRetries += 1
                later(105L) { if (svc.currentAppPackage() == pkg) stepAny(targets) else clear(true) }
                return ok().put("waiting", true)
            }
            // A dialog or a login page may be standing in the way ("Got it", "Skip",
            // "回到首页"). Point at the way out first; the step is retried once it is gone.
            val way = UiTree.findNode(root, DISMISS_LABELS)
            if (way != null && actionable(way) && !way.selected && way.label in DISMISS_LABELS && targets.none { it == way.label }) {
                detour = true
                return pointAt(root, way, "先点『${way.label.take(14)}』")
            }
            if (instructScroll(root, targets.first())) return ok().put("scroll", true)
            searchBox(root)?.let { box ->
                val obj = goalText?.let { Intents.searchObject(it) }
                val hint = obj ?: goalText ?: targets.first()
                return pointAt(root, box, "在搜索框输入『${hint.take(16)}』")
            }
            note("这页没找到『${targets.first()}』")
            return fail("not_found").put("target", targets.first())
        }
        // The same control, with the same box, on two consecutive reads? Only then is
        // the layout at rest. A RecyclerView item animator otherwise reports a shifted
        // x (seen: +184 px, then +110 px), and the ring lands beside the control.
        val prevFp = pendingFp
        val prevRect = pendingBounds
        if (prevFp != found.fp || prevRect == null || prevRect != found.bounds) {
            pendingFp = found.fp
            pendingBounds = Rect(found.bounds)
            if (stableRetries < 8) {
                stableRetries += 1
                later(65L) { if (svc.currentAppPackage() == pkg) stepAny(targets) else clear(true) }
                return ok().put("settling", true)
            }
        }
        pendingFp = null
        pendingBounds = null
        liveTargets = targets
        val semantic = appMap?.elementByText(found.label)?.semantic
        val words = when {
            semantic == "slider" || found.range != null -> "拖动『${found.label.take(14)}』"
            found.editable -> "在这里输入"
            else -> "点『${found.label.take(18)}』"
        }
        return pointAt(root, found, words, slider = semantic == "slider" || words.startsWith("拖动"))
    }

    private fun pointAt(
        root: AccessibilityNodeInfo,
        found: UiTree.NodeHit,
        words: String,
        slider: Boolean = words.startsWith("拖动"),
    ): JSONObject {
        if (!svc.canObserve()) return fail("paused_or_locked")
        if (AmbientPolicy.review(found.label)) {
            clear(dock = true)
            note("请自行核对信息，确认后由你操作")
            return ok().put("review", true)
        }
        noteTick?.let { main.removeCallbacks(it) }
        searchTarget = null
        observedTap = false
        pointedApp = root.packageName?.toString()
        lastIme = svc.imeTop()
        scrollMisses = 0
        hit = found.toHit()
        gestureTarget = slider
        watch = hit
        stateChangedAt = 0L
        startWatch()
        sayText = words
        val b = ball()
        val s = b?.sidePx() ?: dp(76)
        obstacles = obstaclesAround(root, found.bounds)
        val (bx, by) = anchorFor(found.bounds, s, obstacles)
        b?.moveTo(bx, by)
        paint(found.bounds, bx, by, s, retype = true)
        planCard.progress(found.label)
        planCard.follow(bx, by, s, found.bounds)
        coach()?.onGuidanceShown()
        // A slider or switch keeps its label after the person acts: give it time to be
        // used instead of taking the pointer away after eight seconds.
        val stateful = found.range != null || found.checked != null ||
            found.editable || found.selected
        armHide(if (stateful) 60_000L else 8000L)
        scheduleSettle(found.fp)
        val ev = Events.base("guidance.shown")
            .put("source", when {
                detour -> "detour"
                waitingApp != null -> "app"
                route != null -> "route"
                recipe != null -> "recipe"
                lastModelLabel == found.label -> "model"
                else -> "local"
            })
            .put("fp", found.fp)
            .put("chars", found.label.length)
            .put("clickable", found.clickable)
            .put("stateful", stateful)
            .put("range", found.range ?: -1f)
            .put("checked", found.checked ?: false)
            .put("bounds", Events.bounds(found.bounds))
            .put("ball_rect", JSONArray().put(bx).put(by).put(s).put(s))
        lastBubble?.let { ev.put("bubble", Events.bounds(it)) }
        ev.put("bubble_debug", overlay.lastChoice)
        if (BuildConfig.DEBUG) {
            ev.put("label", found.label.take(24))
            ev.put("pkg", root.packageName?.toString() ?: "")
        }
        emitEvent(ev)
        return ok().put("target", found.label)
    }

    // ---- cross-app task: guidance only ----

    /** Cross-app guidance: read the model here, then point at Chrome's address bar. */
    private fun startModelTask(): JSONObject {
        val script = listOf(
            TaskStep("com.android.settings", "About emulated device", false, until = "screen_about"),
            TaskStep("com.android.settings", "Model", true),
            TaskStep("com.android.chrome", "Search or type URL", false),
        )
        task = script
        taskIndex = 0
        waitingFor = null
        emitEvent(Events.base("guidance.task").put("name", "model_to_chrome"))
        // Same "say what you will do" gate as an accepted offer, with the app named on
        // each line because this round crosses apps.
        val steps = script.map { "${svc.appLabel(it.pkg)} · ${it.goal}" }
        val b = ball()
        val (bx, by) = b?.position() ?: (0 to 0)
        val s = b?.sidePx() ?: dp(76)
        planCard.show(steps, bx, by, s)
        plannedStart = { runTaskStep() }
        emitEvent(Events.base("plan.shown").put("steps", steps.size).put("task", true))
        return ok()
    }

    private fun runTaskStep(): JSONObject {
        val script = task ?: return fail("no_task")
        if (taskIndex >= script.size) {
            task = null
            note("到这儿就行了")
            clear(dock = true)
            return ok()
        }
        val step = script[taskIndex]
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return fail("no_window")
        val pkg = root.packageName?.toString() ?: ""
        if (pkg != step.pkg) {
            waitingFor = step.pkg
            note("打开 " + if (step.pkg.contains("chrome")) "Chrome" else "设置" + "，我接着指")
            return ok().put("wait", step.pkg)
        }
        waitingFor = null
        appMap = AppMap.load(svc, pkg)
        // The person may already be past this step (or restarted the task here).
        if (step.until != null) {
            val cur = appMap?.identify(UiTree.labels(root, 60).map { it.first })
            if (cur?.id == step.until) {
                taskIndex += 1
                return runTaskStep()
            }
        }
        goalScreen = null
        goalElement = null
        liveTarget = null
        val byMap = appMap?.findGoal(step.goal)
        if (byMap != null) {
            goalScreen = byMap.first.id
            goalElement = byMap.second.text
        } else {
            liveTarget = step.goal
        }
        coach()?.onGoalSet(step.goal, pkg, goalScreen, goalElement, liveTarget)
        lastTarget = null
        repeats = 0
        steps = 0
        return advance()
    }

    /** A step whose whole purpose is to read a value, not to point at it. */
    private fun readNow(root: AccessibilityNodeInfo, step: TaskStep): JSONObject {
        val value = UiTree.valueBelow(root, listOf(step.goal, "型号", "Device name"))
        if (value == null) {
            note("没找到『${step.goal}』")
            task = null
            clear(dock = true)
            return fail("no_value")
        }
        copyToClipboard(value)
        note("${step.goal}：$value，已复制")
        planCard.complete(step.goal)
        taskIndex += 1
        later(1600L) { runTaskStep() }
        return ok().put("value", value)
    }

    private fun copyToClipboard(value: String) {
        runCatching {
            val cm = svc.getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("value", value))
        }
    }

    /** The person opened the app the task was waiting for. */
    fun onPackageChanged(pkg: String) {
        val pg = pendingGoal
        if (pg != null && waitingApp?.let { sameFamily(pkg, it) } == true) {
            waitingApp = null
            pendingGoal = null
            clear(dock = false)
            later(90L) { askInternal(pg) }
            return
        }
        val w = waitingFor ?: return
        if (pkg == w) {
            waitingFor = null
            later(280L) { runTaskStep() }
        }
    }

    /** Words without a ring: "don't know this page", "not here". */
    private fun note(msg: String) {
        hit = null
        stopWatch()
        overlay.ring(null)
        overlay.tether(null, null)
        val b = ball()
        val (bx, by) = b?.position() ?: (0 to 0)
        val s = b?.sidePx() ?: dp(76)
        overlay.say(msg.take(40), bx, by, s, true, null, obstacles, top = true)
        // A failure note is a whisper, not a poster: it leaves on its own even inside a
        // task. Only the "open the other app" note stays, because it is waiting on you.
        noteTick?.let { main.removeCallbacks(it) }
        if (waitingFor == null) {
            val t = Runnable {
                if (hit == null && waitingFor == null) {
                    overlay.clear()
                    sayText = null
                }
            }
            noteTick = t
            main.postDelayed(t, 5000L)
        }
        val ev = Events.base("guidance.note").put("chars", msg.length)
        if (BuildConfig.DEBUG) ev.put("msg", msg.take(40))
        emitEvent(ev)
    }

    /**
     * A list animates its new rows in; one reanchor 300 ms after the change can read
     * bounds from the middle of that animation (a switch reported at x=1089, off
     * screen). Read once more after things settle, and only trust bounds on screen.
     */
    private fun scheduleSettle(fp: String) {
        settleRetries = 0
        settleTick?.let { main.removeCallbacks(it) }
        val t = Runnable { if (hit?.fp == fp) reanchor() }
        settleTick = t
        main.postDelayed(t, 650L)
    }

    /** Re-reads the screen; if the target is gone, everything comes down. */
    fun reanchor() {
        if (watchingRecipe) checkRecipeProgress()
        val t = hit ?: return
        if (!svc.canObserve()) { clear(true); return }
        val root = runCatching { svc.rootInActiveWindow }.getOrNull()
        if (root == null) {
            clear(dock = true)
            return
        }
        // The ask panel is in front: that is our own UI, not the screen to re-read.
        if (root.packageName?.toString() == svc.packageName) return
        // Waiting for another app: the package hook will take over.
        if (waitingFor != null) return
        if (root.packageName?.toString() != pointedApp && pointedApp != null) {
            if (waitingApp != null) { overlay.clear(); hit = null; stopWatch() }
            else clear(dock = true)
            return
        }
        val again = UiTree.findByFp(root, t.fp)
        if (again == null) {
            overlay.clear()
            val age = android.os.SystemClock.uptimeMillis() - lastScroll
            if (lastScroll > 0 && age < 240L && !observedTap) {
                later(250L - age) { if (hit?.fp == t.fp) reanchor() }
                return
            }
            emitEvent(Events.base("highlight.stale").put("fp", t.fp))
            stopWatch()
            hit = null
            if (waitingApp != null) return
            if (!observedTap && !detour) {
                if (recipe != null) { runRecipeStep(); return }
                if (route != null) {
                    hopArmed = false
                    runRoute()
                    return
                }
            }
            // The pointed control is gone: either the person did the step and moved on,
            // or the screen changed underneath. Either way, re-plan from where we are.
            if (goalScreen != null || liveTarget != null || route != null || recipe != null || detour) {
                advance()
            } else {
                clear(dock = true)
            }
            return
        }
        val dm = svc.resources.displayMetrics
        val sane = again.bounds.left >= 0 && again.bounds.top >= 0 &&
            again.bounds.right <= dm.widthPixels && again.bounds.bottom <= dm.heightPixels &&
            again.bounds.width() <= dm.widthPixels
        if (!sane) {
            // Mid-animation reading: ask again shortly instead of pointing at a ghost.
            if (settleRetries < 4) {
                settleRetries += 1
                val fp = t.fp
                later(150L) { if (hit?.fp == fp) reanchor() }
            }
            return
        }
        watch?.let { w ->
            if (w.fp == again.fp && stateChanged(w, again)) {
                watch = again
                stateChangedAt = System.currentTimeMillis()
                stateLabel = again.label
            }
        }
        val ime = svc.imeTop()
        if (ime == lastIme && t.bounds == again.bounds && overlay.isRinging()) return
        lastIme = ime
        hit = again
        val b = ball()
        val s = b?.sidePx() ?: dp(76)
        obstacles = obstaclesAround(root, again.bounds)
        val (bx, by) = anchorFor(again.bounds, s, obstacles)
        b?.moveTo(bx, by)
        paint(again.bounds, bx, by, s, retype = false)
        planCard.follow(bx, by, s, again.bounds)
    }

    private fun paint(r: Rect, bx: Int, by: Int, s: Int, retype: Boolean) {
        overlay.ring(r)
        overlay.tether(null, null)
        val words = sayText
        lastBubble = words?.let {
            overlay.say(it, bx, by, s, ballOnRight, r, obstacles, retype)
        }
    }

    /** Start an errand: say the steps, wait for one tap, then guide them one by one. */
    private fun startRecipe(r: Recipes.Recipe, query: String): JSONObject {
        recipeApp = svc.currentAppPackage()
        recipe = r
        recipeIndex = 0
        appMap = null
        goalScreen = null
        goalElement = null
        liveTarget = null
        lastTarget = null
        repeats = 0
        steps = 0
        coach()?.onGoalSet(query, null, null, null, null)
        emitEvent(Events.base("guidance.recipe").put("id", r.id).put("steps", r.steps.size))
        val b = ball()
        val (bx, by) = b?.position() ?: (0 to 0)
        val s = b?.sidePx() ?: dp(76)
        planCard.show(r.steps.map { it.text }, bx, by, s)
        plannedQuery = null
        plannedStart = { runRecipeStep() }
        emitEvent(Events.base("plan.shown").put("steps", r.steps.size).put("recipe", r.id))
        return ok().put("recipe", r.id)
    }

    private fun runRecipeStep(): JSONObject {
        val r = recipe ?: return fail("no_recipe")
        if (recipeIndex >= r.steps.size) {
            recipe = null
            clear(dock = true)
            note("好了，到这儿就行")
            return ok()
        }
        if (svc.currentAppPackage() != recipeApp) {
            clear(true)
            return fail("app_changed")
        }
        planCard.markStarted()
        val step = r.steps[recipeIndex]
        planCard.progress(step.text)
        watchingRecipe = step.targets.isEmpty() && !step.sensitive
        if (watchingRecipe) {
            later(350L) { checkRecipeProgress() }
            val index = recipeIndex
            later(120_000L) { if (watchingRecipe && recipeIndex == index) clear(true) }
        }
        if (step.sensitive) {
            clear(true)
            note("请自行核对信息，确认后由你操作")
            return ok().put("review", true)
        }
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return fail("no_window")
        if (step.targets.isNotEmpty()) {
            val found = UiTree.findNode(root, step.targets)?.takeIf { actionable(it) }
            if (found != null) {
                val words = "点『${found.label.take(18)}』"
                return pointAt(root, found, words)
            }
            val way = UiTree.findNode(root, DISMISS_LABELS)
            if (way != null && actionable(way) && !way.selected && way.label in DISMISS_LABELS && step.targets.none { it == way.label }) {
                detour = true
                return pointAt(root, way, "先点『${way.label.take(14)}』")
            }
            if (instructScroll(root, step.targets.first())) return ok().put("scroll", true)
        }
        if (BuildConfig.ZAI_KEY.isBlank()) {
            note(step.text)
            return ok().put("step", step.text)
        }
        if (!deciding) return decideNext(root, step.text)
        note(step.text)
        return ok().put("step", step.text)
    }

    private fun advanceRecipe(): JSONObject {
        val r = recipe ?: return fail("no_recipe")
        r.steps.getOrNull(recipeIndex)?.let { planCard.complete(it.text) }
        recipeIndex += 1
        return runRecipeStep()
    }

    private fun sameFamily(a: String, b: String): Boolean =
        a == b || a.startsWith("$b.") || b.startsWith("$a.")

    /** Point at the app that owns the answer; resume the request once it opens. */
    private fun guideToApp(
        root: AccessibilityNodeInfo,
        curPkg: String,
        app: AppFinder.App,
        goal: String,
    ): JSONObject {
        waitingApp = app.pkg
        pendingGoal = goal
        if (svc.isHomePkg(curPkg)) {
            val icon = UiTree.findNode(root, listOf(app.label))
            if (icon != null) {
                note("点『${app.label}』打开")
                pointAt(root, icon, "打开『${app.label.take(14)}』")
                emitEvent(Events.base("guidance.app").put("label_chars", app.label.length))
                return ok().put("open_app", app.pkg)
            }
            // The icon may be on another home page; the launcher is one big list.
            if (instructScroll(root, app.label)) {
                emitEvent(Events.base("guidance.app").put("label_chars", app.label.length).put("scroll", true))
                return ok().put("open_app", app.pkg).put("scroll", true)
            }
        }
        note("先回桌面，打开『${app.label}』")
        emitEvent(Events.base("guidance.app").put("label_chars", app.label.length).put("home", 0))
        return ok().put("open_app", app.pkg)
    }

    /** The person reached the launcher: point at the app icon we are waiting for. */
    fun onHome() {
        val g = pendingGoal ?: return
        if (pendingGoal == null) return
        later(100L) { if (pendingGoal == g) askInternal(g) }
    }

    /** The control is not on this screen: say which way to slide and wait for it. */
    private fun instructScroll(root: AccessibilityNodeInfo, target: String): Boolean {
        if (!svc.canObserve()) return false
        val sc = UiTree.scrollable(root) ?: return false
        val r = Rect()
        sc.getBoundsInScreen(r)
        if (r.isEmpty || scrollMisses >= 8) {
            scrollMisses = 0
            return false
        }
        // The launcher's pages turn sideways; every other list moves up and down.
        val home = svc.isHomePkg(root.packageName?.toString().orEmpty())
        val forward = scrollMisses < 4
        scrollMisses += 1
        searchTarget = target
        val attempt = scrollMisses
        later(45_000L) {
            if (searchTarget == target && attempt == scrollMisses) clear(true)
        }
        val dir = when {
            home -> if (forward) "left" else "right"
            forward -> "down"
            else -> "up"
        }
        val msg = when (dir) {
            "left" -> "向左滑，找『${target.take(10)}』"
            "right" -> "向右滑，找『${target.take(10)}』"
            "down" -> "向上滑，往下找『${target.take(10)}』"
            else -> "向下滑，往上找『${target.take(10)}』"
        }
        hit = null
        fun dotAt(x: Int, y: Int) = Rect(x, y, x + 1, y + 1)
        val dot = when (dir) {
            "left" -> dotAt(r.right - dp(28), r.centerY())
            "right" -> dotAt(r.left + dp(28), r.centerY())
            "down" -> dotAt(r.centerX(), r.bottom - dp(28))
            else -> dotAt(r.centerX(), r.top + dp(28))
        }
        overlay.ring(dot)
        val b = ball()
        val (bx, by) = b?.position() ?: (0 to 0)
        val s = b?.sidePx() ?: dp(76)
        overlay.say(msg, bx, by, s, true, null, emptyList(), top = true)
        noteTick?.let { main.removeCallbacks(it) }
        val t = Runnable {
            if (hit == null && searchTarget == target) {
                overlay.clear()
                sayText = null
            }
        }
        noteTick = t
        main.postDelayed(t, 6000L)
        emitEvent(Events.base("guidance.scroll").put("down", dir == "down").put("dir", dir))
        return true
    }

    /**
     * Ask the fast model which visible control advances the goal. The map is the common
     * path and costs nothing; this runs only where the map has nothing to say.
     */
    private fun decideNext(root: AccessibilityNodeInfo, goal: String): JSONObject {
        if (deciding) return ok().put("deciding", true)
        if (BuildConfig.ZAI_KEY.isBlank()) {
            note("没找到对应入口，试试说出按钮名称")
            return fail("no_local_match")
        }
        if (!svc.canObserve() || UiTree.hasPassword(root)) {
            clear(true)
            return fail("private_screen")
        }
        val ticket = ++decisionId
        val pkg = root.packageName?.toString()
        val window = root.windowId
        val candidates = UiTree.candidates(root, 30)
        if (candidates.isEmpty()) {
            note("这一页没有可点的东西")
            return fail("empty_screen")
        }
        deciding = true
        val ask = Events.base("decision.ask")
            .put("goal_chars", goal.length)
            .put("candidates", candidates.size)
        if (BuildConfig.DEBUG) {
            ask.put("labels", JSONArray().apply { candidates.take(12).forEach { put(it.label.take(14)) } })
        }
        emitEvent(ask)
        note("看一下…")
        val started = System.currentTimeMillis()
        val app = svc.appLabel(root.packageName?.toString().orEmpty())
        decider.decide(goal, app, candidates) { choice, reason ->
            if (ticket != decisionId) return@decide
            deciding = false
            val fresh = runCatching { svc.rootInActiveWindow }.getOrNull()
            if (!svc.canObserve() || fresh == null || fresh.windowId != window ||
                fresh.packageName?.toString() != pkg || UiTree.hasPassword(fresh) ||
                UiTree.candidates(fresh, 30).map { it.label } != candidates.map { it.label }) {
                overlay.clear()
                emitEvent(Events.base("decision.stale"))
                return@decide
            }
            if (choice == null) {
                emitEvent(
                    Events.base("decision.failed")
                        .put("ms", System.currentTimeMillis() - started)
                        .put("reason", reason ?: "no_window"),
                )
                note("这页没看到下一步")
                return@decide
            }
            if (choice.label.isBlank()) {
                emitEvent(
                    Events.base("decision.action")
                        .put("ms", System.currentTimeMillis() - started)
                        .put("action", choice.action ?: "none"),
                )
                decisionAction(choice.action, fresh, goal)
                return@decide
            }
            val now = System.currentTimeMillis()
            if (choice.label == lastModelLabel && now - lastModelAt < 20_000L) {
                note("再看看别的地方")
                return@decide
            }
            val target = UiTree.findNode(fresh, listOf(choice.label))
            if (target == null || !actionable(target) || target.label != choice.label) {
                // The model named something that is not touchable (or the screen moved).
                // A slide is a better answer than a ring on a title.
                if (instructScroll(fresh, choice.label)) return@decide
                note("这一步没找到")
                return@decide
            }
            lastModelLabel = choice.label
            lastModelAt = now
            liveTarget = choice.label
            liveTargets = listOf(choice.label)
            emitEvent(
                Events.base("decision.model")
                    .put("ms", now - started)
                    .put("label_chars", choice.label.length),
            )
            val say = if (target.range != null && !choice.say.startsWith("拖动")) {
                "拖动『${target.label.take(14)}』"
            } else {
                choice.say
            }
            pointAt(fresh, target, say, slider = target.range != null)
        }
        return ok().put("deciding", true)
    }

    /** The model saw no control to pick: slide, go back, or say so. */
    private fun decisionAction(action: String?, root: AccessibilityNodeInfo, goal: String) {
        when (action) {
            "scroll" -> {
                val word = Intents.targets(goal).firstOrNull()
                    ?: Intents.searchObject(goal)
                    ?: goal.take(12)
                if (!instructScroll(root, word)) note("往下滑，看看下面有没有")
            }
            "back" -> note("先点左上角返回")
            "home" -> note("先回桌面")
            else -> note("这页没看到下一步")
        }
    }

    /**
     * Poll the pointed control while the guide is up. Sliders, switches and fields are
     * checked against the state captured when the pointer landed; when the value has
     * been stable for 600 ms, the step is done. Navigation targets keep the old rule:
     * the control goes away and [reanchor] advances.
     */
    private fun startWatch() {
        stopWatch()
        watch?.let { w -> android.util.Log.i(EventSink.TAG, "watch range=${w.range} checked=${w.checked} labelChars=${w.label.length}") }
        val tick = object : Runnable {
            override fun run() {
                val w = watch ?: return
                if (!svc.canObserve() || hit == null) return
                if (waitingFor != null) {
                    main.postDelayed(this, 700L)
                    return
                }
                val root = runCatching { svc.rootInActiveWindow }.getOrNull()
                if (root == null) {
                    main.postDelayed(this, 700L)
                    return
                }
                val now = UiTree.findByFp(root, w.fp)
                if (now == null) {
                    reanchor()
                    if (watchTick === this) main.postDelayed(this, 700L)
                    return
                }
                val t = System.currentTimeMillis()
                if (stateChanged(w, now)) {
                    watch = now
                    stateChangedAt = t
                    stateLabel = now.label
                } else if (stateChangedAt > 0 && t - stateChangedAt >= 600L) {
                    statefulDone(stateLabel)
                    return
                }
                main.postDelayed(this, 700L)
            }
        }
        watchTick = tick
        main.postDelayed(tick, 700L)
    }

    /** A scroll/touch gesture happened: a slider with no readable state is being used. */
    fun onUserGesture() {
        // A "look for it" round: after the person scrolls, read the screen again.
        val looking = searchTarget
        if (looking != null) {
            gestureTick?.let { main.removeCallbacks(it) }
            val t = Runnable {
                if (svc.canObserve() && searchTarget == looking) {
                    searchTarget = null
                    when {
                        route != null -> runRoute()
                        recipe != null -> runRecipeStep()
                        else -> step(looking)
                    }
                }
            }
            gestureTick = t
            main.postDelayed(t, 190L)
            return
        }
        if (!gestureTarget || hit == null || hit?.range != null) return
        val label = hit?.label ?: return
        gestureTick?.let { main.removeCallbacks(it) }
        val t = Runnable {
            if (observedTap && hit?.label == label) statefulDone(label)
        }
        gestureTick = t
        main.postDelayed(t, 700L)
    }

    /**
     * Font size, display size and dark mode recreate the Activity: the change itself is
     * the completion, even for a button whose state the tree does not expose.
     */
    fun onConfigurationChanged() {
        // Rotation and split screen also change configuration. Verify the actual control.
        lastIme = -1
        later(140L) { reanchor() }
    }

    private fun stopWatch() {
        watchTick?.let { main.removeCallbacks(it) }
        watchTick = null
    }

    private fun stateChanged(a: UiTree.Hit, b: UiTree.Hit): Boolean {
        if (a.fp != b.fp) return false
        a.checked?.let { if (b.checked != null && b.checked != it) return true }
        a.range?.let { if (b.range != null && kotlin.math.abs(b.range - it) > 0.001f) return true }
        if (a.text != b.text && (!a.text.isNullOrEmpty() || !b.text.isNullOrEmpty())) return true
        if (a.selected != b.selected) return true
        return false
    }

    /** The pointed control changed: tick its plan step, or finish the goal. */
    private fun statefulDone(label: String) {
        if (detour) {
            detour = false
            watch = null
            stopWatch()
            route?.let { runRoute(); return }
            recipe?.let { runRecipeStep(); return }
            if (liveTargets.isNotEmpty()) {
                hit = null
                stepAny(liveTargets)
                return
            }
        }
        watch = null
        stopWatch()
        stateChangedAt = 0L
        emitEvent(Events.base("guidance.done").put("label_chars", label.length))
        route?.let { r ->
            hopIndex += 1
            hopArmed = false
            if (hopIndex >= r.hops.size) {
                route = null
                clear(dock = true)
                note("好了")
            } else {
                runRoute()
            }
            return
        }
        recipe?.let {
            it.steps.getOrNull(recipeIndex)?.let { st -> planCard.complete(st.text) }
            recipeIndex += 1
            runRecipeStep()
            return
        }
        val step = task?.getOrNull(taskIndex)
        if (step != null) {
            hit = null
            planCard.complete(step.goal)
            taskIndex += 1
            later(220L) { runTaskStep() }
            return
        }
        val reached = (goalElement != null && goalElement == label) ||
            (liveTarget != null && liveTarget == label) ||
            hit?.label == label
        if (reached) {
            clear(dock = true)
            note("好了")
        } else {
            hit = null
            advance()
        }
    }

    /**
     * Controls the ball and the bubble must not cover. A container that *contains* the
     * target is not an obstacle: a switch inside a clickable row is the target, and the
     * row's own box would otherwise block every free spot on it and push the ball onto
     * the switch.
     */
    private fun obstaclesAround(root: AccessibilityNodeInfo, target: Rect): List<Rect> =
        UiTree.obstacles(root).filter { !it.contains(target) }

    /**
     * Where the ball stands. It must not cover the target and must not cover any other
     * control or label, so candidates are tried in order of how natural they look (beside
     * it, above a bottom bar, above a full-width row) and the first clear one wins.
     * A tab in a bottom bar gets the ball above it, because beside it is the next tab.
     */
    private fun anchorFor(r: Rect, s: Int, obstacles: List<Rect>): Pair<Int, Int> {
        val dm = svc.resources.displayMetrics
        // The cluster should read as one object: the ball hugs the control it points at.
        val gap = dp(3)
        val edge = dp(6)
        val w = dm.widthPixels
        val h = dm.heightPixels
        val minY = dp(24)
        val maxY = (h - s - dp(24)).coerceAtLeast(minY)
        fun cx(x: Int) = x.coerceIn(edge, (w - s - edge).coerceAtLeast(edge))
        fun cy(y: Int) = y.coerceIn(minY, maxY)

        val centeredX = cx(r.centerX() - s / 2)
        val rightX = cx(r.right + gap)
        val leftX = cx(r.left - gap - s)
        val edgeX = cx(w - s - edge)
        val sideY = cy(r.centerY() - s / 2)
        val aboveY = cy(r.top - gap - s)
        val belowY = cy(r.bottom + gap)
        val higherY = cy(aboveY - s - gap)
        val lowerY = cy(belowY + s + gap)

        val nearBottom = r.centerY() > h * 0.84f
        val nearTop = r.centerY() < h * 0.16f
        val wide = r.width() > w * 0.45f

        val spots = ArrayList<Pair<Int, Int>>(12)
        when {
            nearBottom -> {
                spots += centeredX to aboveY
                spots += edgeX to aboveY
                spots += centeredX to higherY
                spots += edgeX to higherY
            }
            nearTop -> {
                spots += centeredX to belowY
                spots += edgeX to belowY
                spots += edgeX to lowerY
            }
            wide -> {
                spots += edgeX to aboveY
                spots += centeredX to aboveY
                spots += edgeX to higherY
                spots += edgeX to belowY
            }
            else -> {
                spots += rightX to sideY
                spots += leftX to sideY
                spots += centeredX to aboveY
                spots += centeredX to belowY
            }
        }
        spots += edgeX to aboveY
        spots += edgeX to belowY
        spots += centeredX to aboveY
        spots += centeredX to belowY
        spots += leftX to sideY
        spots += rightX to sideY
        spots += edgeX to sideY

        // The target is a hard constraint: a ring the ball covers cannot be tapped, and
        // a person aiming at the control would hit the ball instead. Other controls are
        // a preference; if every spot is busy, covering a neighbour is better than
        // covering the thing being pointed at.
        val blocksTarget = { x: Int, y: Int ->
            Rect.intersects(Rect(x, y, x + s, y + s), r)
        }
        val blocksOther = { x: Int, y: Int ->
            val b = Rect(x, y, x + s, y + s)
            obstacles.any {
                it != r && Rect.intersects(b, it) && it.width() < w * 0.9f && it.height() < h * 0.45f
            }
        }
        // Among the clear spots, take the one closest to the control, not merely the
        // first one that fits: an edge-of-screen ball on a full-width row reads as far
        // away even when it is technically beside the row. Ties keep the natural order.
        val offTarget = spots.withIndex().filter { !blocksTarget(it.value.first, it.value.second) }
        val clear = offTarget.filter { !blocksOther(it.value.first, it.value.second) }
        val pool = clear.ifEmpty { offTarget }.ifEmpty { spots.withIndex().toList() }
        val chosen = pool.minByOrNull { (i, xy) ->
            val cx2 = xy.first + s / 2
            val cy2 = xy.second + s / 2
            val dx = maxOf(r.left - cx2, 0, cx2 - r.right)
            val dy = maxOf(r.top - cy2, 0, cy2 - r.bottom)
            (dx * dx + dy * dy).toFloat() + i * 4f
        }!!.value
        ballOnRight = chosen.first >= r.centerX()
        return chosen
    }

    /**
     * Takes the ring and the line down. [keepGoal] is for an expired bubble: the request
     * still stands, so the judge keeps its goal. An explicit clear or a dismissal drops
     * the goal as well.
     */
    private fun clear(dock: Boolean, keepGoal: Boolean = false) {
        epoch++
        decisionId++
        deciding = false
        lastModelLabel = null
        pointedApp = null
        observedTap = false
        lastScroll = 0L
        waitingApp = null
        pendingGoal = null
        detour = false
        stepRetries = 0
        askRetry = 0
        settleRetries = 0
        disarmHide()
        noteTick?.let { main.removeCallbacks(it) }
        noteTick = null
        stopWatch()
        watch = null
        stateChangedAt = 0L
        gestureTick?.let { main.removeCallbacks(it) }
        gestureTick = null
        gestureTarget = false
        searchTarget = null
        scrollMisses = 0
        recipeApp = null
        watchingRecipe = false
        recipe = null
        recipeIndex = 0
        route = null
        hopIndex = 0
        hopArmed = false
        routeQuery = null
        liveTargets = emptyList()
        settleTick?.let { main.removeCallbacks(it) }
        settleTick = null
        pendingFp = null
        pendingBounds = null
        stableRetries = 0
        planCard.hide()
        plannedQuery = null
        plannedStart = null
        overlay.clear()
        hit = null
        sayText = null
        appMap = null
        goalText = null
        goalScreen = null
        goalElement = null
        liveTarget = null
        lastTarget = null
        repeats = 0
        steps = 0
        task = null
        taskIndex = 0
        waitingFor = null
        if (!keepGoal) coach()?.onGoalClear()
        if (dock) ball()?.dock()
        emitEvent(Events.base("guidance.clear").put("dock", dock))
    }

    private fun status(): JSONObject {
        val (bx, by) = ball()?.position() ?: (0 to 0)
        return ok()
            .put("active", hasTarget())
            .put("fp", hit?.fp ?: "")
            .put("chars", hit?.label?.length ?: 0)
            .put("ball", JSONArray().put(bx).put(by))
    }

    private fun dump(limit: Int): JSONObject {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return fail("no_window")
        val arr = JSONArray()
        for ((label, r) in UiTree.labels(root, limit)) {
            arr.put(JSONObject().put("label", label).put("bounds", Events.bounds(r)))
        }
        return ok().put("count", arr.length()).put("items", arr)
    }

    private fun ok(): JSONObject = JSONObject().put("ok", true)

    private fun fail(why: String): JSONObject = JSONObject().put("ok", false).put("error", why)

    private fun onMain(block: () -> JSONObject): JSONObject {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var out: JSONObject? = null
        val latch = CountDownLatch(1)
        main.post {
            out = runCatching(block).getOrElse {
                JSONObject().put("ok", false).put("error", it.message ?: "error")
            }
            latch.countDown()
        }
        val done = latch.await(5, TimeUnit.SECONDS)
        return if (done && out != null) out!! else JSONObject().put("ok", false).put("error", "timeout")
    }
}
