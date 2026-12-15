package app.balltracker

import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/**
 * The half of Coco that is not a model: *when* to speak, and when to stay quiet.
 *
 * Coco splits the work three ways — an observer describes the screen, a separate judge
 * decides whether this moment is worth a nudge, and the tutor writes the nudge. This is
 * the judge's skeleton on a phone, with the task map as ground truth:
 *
 * - [Perceiver] turns the screen into a state (no model, no image);
 * - the trigger below calls a moment `stalled`, `off_path`, `dead_tap`, `unknown`,
 *   `sensitive` or `none`;
 * - a rule judge answers `should_intervene`, with Coco's rules: default false, cool down
 *   after a shown hint, and treat a dismissal as "not now" until the task changes.
 *
 * v1 is **shadow only**. Nothing is shown; every reading and decision goes to the event
 * stream so the thresholds can be calibrated before a single interruption is allowed.
 *
 * A timeout is not rejection (Coco's rule): a bubble that expired earns no cooldown. Only
 * an explicit close does.
 */
internal class Coach(
    private val svc: TrackerService,
    private val store: NudgeStore,
    private val emit: (JSONObject) -> Unit,
) {
    /** Set once the card exists; a null means "record only" (shadow mode). */
    var nudges: ((Nudge) -> Unit)? = null
    companion object {
        /** On the right path but nothing touched it for this long. */
        private const val STALL_MS = 20_000L
        /** On the wrong screen for this long before a redirect would be fair. */
        private const val OFF_PATH_MS = 6_000L
        private const val DEAD_TAP_WINDOW_MS = 12_000L
        private const val DEAD_TAP_COUNT = 3
        /** After a hint is shown, stay quiet this long even if the map says "stalled". */
        private const val COOLDOWN_MS = 120_000L
        /** A dismissed goal stays suppressed until it changes or this much time passes. */
        private const val DISMISS_SUPPRESS_MS = 30 * 60_000L
        /** The person just asked; give them time to act before judging. */
        private const val GOAL_GRACE_MS = 15_000L
        /** Tree reading cadence while idle; screen settle also triggers one. */
        private const val TICK_MS = 5_000L
        private const val STATE_HEARTBEAT_MS = 30_000L
        private const val DECISION_HEARTBEAT_MS = 60_000L
    }

    private val main = Handler(Looper.getMainLooper())
    private val writer = NudgeWriter()
    private val deadTaps = ArrayDeque<Long>()

    // What the person asked for (Coco's "problem statement").
    private var goal: String? = null
    private var mapPkg: String? = null
    private var goalScreen: String? = null
    private var goalElement: String? = null
    private var liveTarget: String? = null

    private var goalSetAt = 0L
    private var lastProgressAt = 0L
    private var lastShownAt = 0L
    private var offPathSince = 0L
    private var lastExpected: String? = null

    // Coco's SupportFeedback, reduced to the two things that matter on a phone.
    private var cooldownUntil = 0L
    private var dismissedGoal: String? = null
    private var dismissedAt = 0L

    private var cachedMapPkg: String? = null
    private var cachedMap: AppMap? = null

    /** The newest behaviour-shaped stuck signal from the service (loop, rage taps). */
    private var stuckKind: String? = null
    private var stuckPkg: String? = null
    private var generation = 0L
    private var stuckAt = 0L

    private var lastPkg = ""

    private var lastTickAt = 0L
    private var lastStateAt = 0L
    private var lastSignature = ""
    private var lastStatus = ""
    private var lastSignal = "none"
    private var lastShould = false
    private var lastDecisionAt = 0L

    private val ticker = object : Runnable {
        override fun run() {
            tick(force = false)
            main.postDelayed(this, 1_000L)
        }
    }

    fun start() {
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, 1_000L)
    }

    fun stop() {
        main.removeCallbacks(ticker)
        onGoalClear()
    }

    /** The guide found a goal, or moved on to a new task step. */
    fun onGoalSet(
        query: String,
        mapPkg: String?,
        screen: String?,
        element: String?,
        liveTarget: String?,
    ) {
        val now = System.currentTimeMillis()
        generation++
        stuckKind = null
        goal = query
        this.mapPkg = mapPkg
        goalScreen = screen
        goalElement = element
        this.liveTarget = liveTarget
        goalSetAt = now
        lastProgressAt = now
        lastExpected = null
        offPathSince = 0L
        deadTaps.clear()
        if (dismissedGoal != null && dismissedGoal != query) dismissedGoal = null
        emit(
            Events.base("goal.set")
                .put("chars", query.length)
                .put("mapped", mapPkg != null),
        )
    }

    fun onGoalClear() {
        generation++
        stuckKind = null
        goal = null
        mapPkg = null
        goalScreen = null
        goalElement = null
        liveTarget = null
        lastExpected = null
        offPathSince = 0L
        deadTaps.clear()
    }

    /** The guide painted a ring. Start the quiet period. */
    fun onGuidanceShown() {
        lastShownAt = System.currentTimeMillis()
    }

    /** One line of context for the chat a suggestion opens: what it was looking at. */
    fun contextLine(): String {
        val app = if (lastPkg.isBlank()) "" else svc.appLabel(lastPkg)
        val why = when (lastSignal) {
            "stalled" -> "在原地停了一会儿"
            "ping_pong" -> "在两个页面来回"
            "rage_tap" -> "同一个地方点不动"
            "dead_tap" -> "点在不可点的位置"
            "off_path" -> "走到了别的页面"
            else -> ""
        }
        return listOf(app, goal?.let { "目标：$it" } ?: "", why)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    }

    /** The service saw a navigation loop or a rage tap. */
    fun onStuck(kind: String) {
        stuckKind = kind
        stuckPkg = svc.currentAppPackage()
        main.postDelayed({ tick(true) }, 900L)
        stuckAt = System.currentTimeMillis()
    }

    /** A tap landed on something that is not clickable: one of the "stuck" signals. */
    fun onTap(clickable: Boolean) {
        if (clickable) return
        val now = System.currentTimeMillis()
        deadTaps.addLast(now)
        while (deadTaps.isNotEmpty() && now - deadTaps.first() > DEAD_TAP_WINDOW_MS) {
            deadTaps.removeFirst()
        }
    }

    /** The screen settled; read it soon, off the event callback. */
    fun onScreenSettled() {
        main.postDelayed({ tick(force = true) }, 350L)
    }

    /** The person closed a suggestion: reject this goal for a while. */
    fun dismiss(reason: String) {
        val now = System.currentTimeMillis()
        cooldownUntil = now + COOLDOWN_MS
        dismissedGoal = goal
        dismissedAt = now
        emit(
            Events.base("feedback.dismiss")
                .put("reason", reason)
                .put("cooldown_ms", COOLDOWN_MS),
        )
    }

    fun tick(force: Boolean) {
        if (!svc.canObserve()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastTickAt < TICK_MS) return
        if (now - lastTickAt < 800L) return // a settle burst is still one reading
        lastTickAt = now

        // No periodic tree walks while idle. Local event signals wake us.
        if (goal == null && (stuckKind == null || !store.enabled)) return
        val root = svc.windowRoot() ?: return
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == svc.packageName) return // never read our own overlay
        lastPkg = pkg
        if (goal == null) {
            val kind = stuckKind ?: return
            stuckKind = null
            if (svc.isHomePkg(pkg) || !svc.allowOffer() || cooldownActive(now)) return
            if (!AmbientPolicy.offer(kind, now - stuckAt, pkg == stuckPkg, UiTree.hasPassword(root))) return
            if (!store.allow(pkg, kind, "", now)) return
            store.noteOffer(now)
            nudges?.invoke(Nudge(pkg, kind, "", "需要帮忙吗？",
                "告诉我想做什么，我可以指出下一步。", now, now + 8_000L))
            return
        }

        // A map only speaks for the app it was built for; mid-task, another app is off-path.
        val map = if (mapPkg != null && pkg == mapPkg) mapFor(pkg) else null
        val state = Perceiver.read(root, map, goalScreen, goalElement, liveTarget)

        if (state.expected != lastExpected) {
            lastExpected = state.expected
            lastProgressAt = now
        }
        pruneDeadTaps(now)

        val signal = when {
            state.sensitive -> "sensitive"
            goal == null -> "none"
            map != null && !state.recognized -> "unknown"
            map != null && !state.onPath -> "off_path"
            now - goalSetAt < GOAL_GRACE_MS -> "none"
            // Behaviour shapes are more specific than a timer: a loop or a rage tap
            // says *why* the person is stuck, not just that time passed.
            stuckKind != null && now - stuckAt < 12_000L -> stuckKind!!
            deadTaps.size >= DEAD_TAP_COUNT -> "dead_tap"
            state.onPath && now - lastProgressAt >= STALL_MS -> "stalled"
            else -> "none"
        }
        if (signal == "off_path") {
            if (offPathSince == 0L) offPathSince = now
        } else {
            offPathSince = 0L
        }

        val blocked = cooldownActive(now) || goalDismissed(now) || svc.guideShowing()
        val cooled = now - lastShownAt < COOLDOWN_MS
        val should = when (signal) {
            "stalled", "dead_tap", "ping_pong", "rage_tap" -> !blocked && !cooled
            "off_path" -> !blocked && !cooled &&
                offPathSince > 0 && now - offPathSince >= OFF_PATH_MS
            else -> false
        }
        val reason = reasonOf(signal, now)

        // The moment is judged worth speaking. Whether it is worth speaking *here and
        // about this* is the learned part: [NudgeStore] may still say no. The sentence
        // itself is written by the small model, with the rule copy as a 2.5 s fallback.
        if (should && svc.allowOffer()) {
            val g = goal ?: ""
            if (store.allow(pkg, signal, g, now)) {
                val samples = if (store.cloudCopy) {
                    UiTree.labels(root, 12).map { it.first }
                        .filter { it.length in 2..14 }
                        .take(6)
                } else {
                    emptyList()
                }
                offerCopy(pkg, signal, g, now, samples)
            }
        }

        val status = when {
            state.sensitive -> "sensitive"
            goal == null -> "observing"
            map != null && !state.recognized -> "unknown"
            map != null && !state.onPath -> "off_path"
            signal == "stalled" || signal == "dead_tap" ||
                signal == "ping_pong" || signal == "rage_tap" -> "stuck"
            else -> "progress"
        }

        // Observation line: per change, plus a heartbeat, so a long read is visible.
        if (state.signature != lastSignature || status != lastStatus ||
            now - lastStateAt >= STATE_HEARTBEAT_MS
        ) {
            emit(
                Events.base("observation.state")
                    .put("app", pkg)
                    .put("screen", state.screen ?: "")
                    .put("recognized", state.recognized)
                    .put("on_path", state.onPath)
                    .put("expected_chars", state.expected?.length ?: 0)
                    .put("sensitive", state.sensitive)
                    .put("goal_chars", goal?.length ?: 0)
                    .put("status", status),
            )
            lastSignature = state.signature
            lastStatus = status
            lastStateAt = now
        }

        // Decision line: the judge's answer, with the same default-false discipline.
        if (signal != lastSignal || should != lastShould ||
            now - lastDecisionAt >= DECISION_HEARTBEAT_MS
        ) {
            emit(
                Events.base("judge.decision")
                    .put("signal", signal)
                    .put("should_intervene", should)
                    .put("reason", reason)
                    .put("blocked", blocked)
                    .put("cooled", cooled)
                    .put("dead_taps", deadTaps.size),
            )
            lastSignal = signal
            lastShould = should
            lastDecisionAt = now
        }
    }

    /**
     * Ask for the card's two lines, then post it. The model has 2.5 s; the rule copy is
     * the fallback, so a slow network degrades the wording, never the timing.
     */
    private fun offerCopy(pkg: String, signal: String, g: String, now: Long, samples: List<String>) {
        store.noteOffer(now)
        val fallback = copyFor(signal, g)
        val key = "$pkg|$g|$signal|${samples.joinToString("|")}"
        val token = generation
        val startedAt = System.currentTimeMillis()
        val deliver: (Pair<String, String>) -> Unit = deliver@{ copy ->
            if (token != generation || goal != g || !svc.allowOffer() || svc.currentAppPackage() != pkg) return@deliver // the person moved on while it wrote
            val at = System.currentTimeMillis()
            nudges?.invoke(
                Nudge(
                    app = pkg,
                    signal = signal,
                    goal = g,
                    title = copy.first,
                    body = copy.second,
                    createdAt = at,
                    expiresAt = at + 12_000L,
                ),
            )
            emit(
                Events.base("nudge.written")
                    .put("cloud", store.cloudCopy)
                    .put("ms", at - startedAt)
                    .put("title_chars", copy.first.length)
                    .put("body_chars", copy.second.length),
            )
        }
        if (store.cloudCopy) writer.write(key, svc.appLabel(pkg), g, signal, samples, fallback, deliver)
        else deliver(fallback)
    }

    /** One line of "why now", in plain words — Coco's card carries the same. */
    private fun copyFor(signal: String, goal: String): Pair<String, String> = when (signal) {
        "off_path" -> "回到『${goal.take(18)}』？" to "这一页好像不是要找的地方。"
        "dead_tap" -> "在找『${goal.take(18)}』？" to "点了几下都没反应，我帮你指。"
        "ping_pong" -> "在两个页面来回？" to "刚才反复进出，我帮你从头理一遍。"
        "rage_tap" -> "这个地方点不动" to "换一个入口试试，我带你找。"
        else -> "继续『${goal.take(18)}』？" to "你在这页停了一会儿，我可以接着指。"
    }

    /** Control-socket helper: show the card now, for a demo or a test. */
    fun debugNudge() {
        val g = goal ?: "当前这一页"
        val now = System.currentTimeMillis()
        val root = svc.windowRoot() ?: return
        if (!svc.allowOffer() || UiTree.hasPassword(root)) return
        val samples = if (store.cloudCopy) {
            UiTree.labels(root, 12).map { it.first }.filter { it.length in 2..14 }.take(6)
        } else {
            emptyList()
        }
        offerCopy(svc.currentAppPackage() ?: "", "stalled", g, now, samples)
    }

    private fun reasonOf(signal: String, now: Long): String = when (signal) {
        "sensitive" -> "sensitive_page"
        "unknown" -> "unknown_screen"
        "off_path" -> if (offPathSince > 0 && now - offPathSince < OFF_PATH_MS) {
            "off_path_settling"
        } else {
            "off_path"
        }
        "stalled" -> "on_path_stalled"
        "dead_tap" -> "dead_taps"
        "ping_pong" -> "nav_loop"
        "rage_tap" -> "rage_taps"
        else -> if (goal == null) "no_goal" else "on_track"
    }

    private fun pruneDeadTaps(now: Long) {
        while (deadTaps.isNotEmpty() && now - deadTaps.first() > DEAD_TAP_WINDOW_MS) {
            deadTaps.removeFirst()
        }
    }

    private fun cooldownActive(now: Long): Boolean = now < cooldownUntil

    private fun goalDismissed(now: Long): Boolean {
        val dismissed = dismissedGoal ?: return false
        if (goal == null || dismissed != goal) return false
        if (now - dismissedAt > DISMISS_SUPPRESS_MS) {
            dismissedGoal = null
            return false
        }
        return true
    }

    private fun mapFor(pkg: String): AppMap? {
        if (pkg == cachedMapPkg) return cachedMap
        cachedMapPkg = pkg
        cachedMap = AppMap.load(svc, pkg)
            ?: MapCatalog.forPackage(pkg)
            ?: MapCatalog.forLabel(svc.appLabel(pkg))
        return cachedMap
    }
}
