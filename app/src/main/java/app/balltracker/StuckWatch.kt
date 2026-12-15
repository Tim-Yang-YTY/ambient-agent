package app.balltracker

import java.util.ArrayDeque

/**
 * The two "stuck" shapes a phone can see without a model, next to the dead-tap streak
 * the coach already counts:
 *
 * - **ping-pong**: A → B → A → B between two screens inside 25 s. People do this when
 *   the thing they need is one level away and they cannot tell which side it is on.
 *   Session replay tools call the single quick return a "quick back"; the loop is the
 *   version worth interrupting.
 * - **rage tap**: three taps inside 1 s within 40 px — the classic frustration signal
 *   (FullStory / Clarity call it a rage click), usually "this looks tappable and is not".
 *
 * Thresholds are deliberately conservative: one loop or one double tap happens in
 * normal use. Each signal has its own cooldown so a long stuck spell is one offer, not
 * a stream.
 */
internal class StuckWatch {
    enum class Signal { NONE, PING_PONG, RAGE_TAP }

    private val screens = ArrayDeque<Pair<String, Long>>()
    private val taps = ArrayDeque<Triple<Int, Int, Long>>()
    private var lastPingPongAt = 0L
    private var lastRageAt = 0L

    /** Called on every settled screen change with a stable key (package/activity). */
    fun onScreen(key: String, now: Long): Signal {
        if (screens.peekLast()?.first == key) return Signal.NONE
        taps.clear()
        screens.addLast(key to now)
        while (screens.size > 8) screens.removeFirst()
        if (now - lastPingPongAt < 30_000L) return Signal.NONE
        if (screens.size < 4) return Signal.NONE
        val t = screens.toList()
        val n = t.size
        val a = t[n - 4]
        val b = t[n - 3]
        val c = t[n - 2]
        val d = t[n - 1]
        val loop = a.first == c.first && b.first == d.first && a.first != b.first
        val quick = d.second - a.second <= 25_000L
        if (loop && quick) {
            lastPingPongAt = now
            return Signal.PING_PONG
        }
        return Signal.NONE
    }

    /** Called for every single tap, with its screen position. */
    fun onTap(x: Int, y: Int, now: Long): Signal {
        if (taps.peekLast()?.let { now - it.third < 65L } == true) return Signal.NONE
        taps.addLast(Triple(x, y, now))
        while (taps.isNotEmpty() && now - taps.first().third > 1_000L) taps.removeFirst()
        if (now - lastRageAt < 15_000L) return Signal.NONE
        val near = taps.count {
            kotlin.math.abs(it.first - x) <= 40 && kotlin.math.abs(it.second - y) <= 40
        }
        if (near >= 3) {
            lastRageAt = now
            return Signal.RAGE_TAP
        }
        return Signal.NONE
    }

    fun reset() {
        screens.clear()
        taps.clear()
        lastPingPongAt = 0L
        lastRageAt = 0L
    }
}
