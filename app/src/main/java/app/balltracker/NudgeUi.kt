package app.balltracker

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * *When* the card goes up. Follows andee's proactive-nudge rules, which are the same
 * instinct as Coco's:
 *
 * - one at a time, the newest held one wins — a queue of bubbles is push spam;
 * - it waits for the person, never pushes: [Gate.WAIT] while a guide is up, the ask
 *   panel is open, the phone is locked or the screen is off;
 * - it has a shelf life (TTL): a "要继续吗" twenty minutes late is noise;
 * - silence is an answer: the card fades on its own and the moment is recorded as
 *   `ignored`, which is half a strike in [NudgeStore]. Only the "不用" button is a
 *   real rejection.
 */
internal class NudgeUi(
    private val svc: TrackerService,
    private val store: NudgeStore,
    private val gate: () -> Gate,
    private val ballAt: () -> Triple<Int, Int, Int>?,
    private val run: (Nudge) -> Unit,
    /** The body of the card opens the chat with its context instead of starting the guide. */
    private val openChat: (Nudge) -> Unit = {},
) {
    companion object {
        private const val TAG = "BallTracker"
        private const val RETRY_MS = 5_000L
        private const val STAY_MS = 10_000L
        private const val TTL_MS = 15 * 60_000L
    }

    enum class Gate { SHOW, WAIT }

    private val main = Handler(Looper.getMainLooper())
    private val card = NudgeCard(
        svc,
        onAccept = { n -> accept(n) },
        onDecline = { n -> decline(n) },
        onOpen = { n -> open(n) },
    )

    private var held: Nudge? = null
    private var showing: Nudge? = null

    private val retry = Runnable { pump() }
    private val timeout = Runnable {
        val n = showing ?: return@Runnable
        finish(n, "ignored", fade = true)
    }

    fun post(n: Nudge) {
        main.post {
            if (!valid(n)) return@post
            held?.let { Log.i(TAG, "nudge replaced before it was shown") }
            held = n
            pump()
        }
    }

    fun dismissAll() {
        main.post {
            main.removeCallbacks(retry)
            held = null
            showing?.let { finish(it, "dismissed") }
        }
    }

    fun remove() {
        main.removeCallbacksAndMessages(null)
        main.removeCallbacks(retry)
        main.removeCallbacks(timeout)
        card.remove()
        held = null
        showing = null
    }

    private fun valid(n: Nudge): Boolean = store.enabled && svc.canObserve() &&
        AmbientPolicy.canShow(n.app, svc.currentAppPackage(), n.expiresAt, System.currentTimeMillis()) &&
        svc.windowRoot()?.let { !UiTree.hasPassword(it) } == true

    private fun pump() {
        main.removeCallbacks(retry)
        val n = held ?: return
        if (!valid(n)) {
            held = null
            store.outcome(n.app, n.signal, n.goal, "expired", System.currentTimeMillis())
            return
        }
        if (showing != null) return // its own end calls pump again
        val g = gate()
        Log.i(TAG, "nudge pump gate=$g")
        if (g == Gate.WAIT) {
            main.postDelayed(retry, RETRY_MS)
            return
        }
        val at = ballAt() ?: run {
            main.postDelayed(retry, RETRY_MS)
            return
        }
        held = null
        showing = n
        Log.i(TAG, "nudge show at $at")
        card.show(n, at.first, at.second, at.third)
        main.postDelayed(timeout, minOf(STAY_MS, (n.expiresAt - System.currentTimeMillis()).coerceAtLeast(1L)))
    }

    private fun accept(n: Nudge) {
        if (showing !== n) return
        if (!valid(n) || !svc.allowOffer()) { remove(); return }
        finish(n, "accepted")
        run(n)
    }

    private fun decline(n: Nudge) {
        if (showing !== n) return
        finish(n, "dismissed", fade = true)
    }

    private fun open(n: Nudge) {
        if (showing !== n) return
        if (!valid(n) || !svc.allowOffer()) { remove(); return }
        finish(n, "accepted")
        openChat(n)
    }

    private fun finish(n: Nudge, outcome: String, fade: Boolean = false) {
        main.removeCallbacks(timeout)
        if (fade) card.fadeOutThenRemove() else card.hide()
        showing = null
        store.outcome(n.app, n.signal, n.goal, outcome, System.currentTimeMillis())
        pump()
    }
}
