package app.balltracker

import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject

/**
 * The stream's vocabulary. One JSON object per line, and every line says what it is
 * in `kind`, so a reader that does not know a kind can skip the line and keep going.
 *
 * | kind         | when                                                  |
 * |--------------|-------------------------------------------------------|
 * | session.start| the service came up (or came back after a re-enable)  |
 * | screen       | the app or Activity in front changed                  |
 * | app_open     | an app was opened from somewhere else                 |
 * | tap / long_tap| the person tapped something                          |
 * | scroll       | something was scrolled; on the home screen, a page turn|
 * | home_items   | what the home screen is showing once it settled        |
 * | wander       | several home page turns in a row without opening anything |
 * | idle         | no tap, scroll or screen change for a while            |
 * | ball.tap     | the ball itself was tapped                             |
 * | ball.launch  | the app was opened; the ball came out to the edge      |
 * | stuck.ping_pong / stuck.rage_tap | behaviour-shaped "stuck" signals      |
 * | tracking.paused / tracking.resumed | the person paused or resumed        |
 * | goal.set     | the guide took a request (length + whether a map answered) |
 * | observation.state | the coach's reading: app, map screen, on-path, status |
 * | judge.decision | whether this moment would be worth speaking (shadow) |
 * | nudge.written | the card's two lines are ready (cloud or rule, + latency) |
 * | plan.shown / plan.started / plan.cancelled | the "我打算这样" card     |
 * | feedback.dismiss | a suggestion was closed; cooldown started          |
 *
 * `home` on every event says whether the home screen was in front at the time.
 *
 * `observation.state` and `judge.decision` are shadow-only: recorded for calibration,
 * never turned into an interruption.
 */
internal object Events {
    fun base(kind: String): JSONObject = JSONObject().put("t", System.currentTimeMillis()).put("kind", kind)

    /** `[left, top, width, height]` in screen pixels; null for an empty rect. */
    fun bounds(r: Rect): JSONArray = JSONArray().put(r.left).put(r.top).put(r.width()).put(r.height())

    /** Short enough for one line of a log; never the middle of a surrogate pair. */
    fun clip(s: String, max: Int = 40): String = if (s.length <= max) s else s.take(max)
}
