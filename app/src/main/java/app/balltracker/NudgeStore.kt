package app.balltracker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the assistant has learned about *when to speak*, kept on the phone.
 *
 * Coco calls this deep personalization: a rule that moves with the person's reactions.
 * The phone version is deliberately small — a counter per (app, signal, goal) and a
 * threshold — but it is the same loop:
 *
 * - accept  → this kind of offer works here; speak sooner next time;
 * - ignore  → half a strike; the bubble was fine but the moment was not;
 * - dismiss → the person said no to this goal; suppress it for a while;
 * - the rate decides whether the next stall in this app earns a card at all.
 *
 * Nothing here leaves the device, and nothing is a profile: it is a table of counts.
 */
internal class NudgeStore(context: Context) {
    companion object {
        private const val PREFS = "nudges"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_CLOUD = "cloud_copy"
        private const val KEY_STATS = "stats"
        private const val KEY_RECENT = "recent"
        private const val KEY_LAST_OFFER = "last_offer"
        private const val KEY_DISMISSED = "dismissed"

        /** At most one offer this often, and at most this many per hour. */
        private const val MIN_GAP_MS = 90_000L
        private const val MAX_PER_HOUR = 3
        private const val DISMISS_SUPPRESS_MS = 30 * 60_000L
        private const val RECENT_KEEP = 20
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    /** Let the copy model name the reason. Off means the rule sentence is used. */
    var cloudCopy: Boolean
        get() = prefs.getBoolean(KEY_CLOUD, false)
        set(value) {
            prefs.edit().putBoolean(KEY_CLOUD, value).apply()
        }

    /** Coco's default is silence: no offer unless the counters say this one works. */
    fun allow(app: String, signal: String, goal: String, now: Long): Boolean {
        if (!enabled) return false
        if (signal !in setOf("stalled", "off_path", "dead_tap", "ping_pong", "rage_tap")) return false
        if (now - prefs.getLong(KEY_LAST_OFFER, 0L) < MIN_GAP_MS) return false
        val dismissedAt = dismissed().optLong(key(app, signal, goal), 0L)
        if (dismissedAt > 0 && now - dismissedAt < DISMISS_SUPPRESS_MS) return false
        if (offersLastHour(now) >= MAX_PER_HOUR) return false
        val s = stat(app, signal, goal)
        // Accepts pull the rate up; ignores count half; dismisses pull it down.
        val accept = s.optInt("a") + 1.0
        val ignore = s.optInt("i") * 0.5
        val dismiss = s.optInt("d")
        return accept / (accept + ignore + dismiss + 1.0) >= 0.5
    }

    fun noteOffer(now: Long) {
        val recent = recent()
        recent.put(
            JSONObject()
                .put("t", now)
                .put("outcome", "offered"),
        )
        trim(recent)
        prefs.edit().putLong(KEY_LAST_OFFER, now).putString(KEY_RECENT, recent.toString()).apply()
    }

    fun outcome(app: String, signal: String, goal: String, outcome: String, now: Long) {
        val stats = stats()
        val k = key(app, signal, goal)
        val s = stats.optJSONObject(k) ?: JSONObject().put("a", 0).put("i", 0).put("d", 0)
        when (outcome) {
            "accepted" -> s.put("a", s.optInt("a") + 1)
            "ignored" -> s.put("i", s.optInt("i") + 1)
            "dismissed" -> s.put("d", s.optInt("d") + 1)
        }
        stats.put(k, s)
        val edit = prefs.edit().putString(KEY_STATS, stats.toString())
        if (outcome == "dismissed") {
            val d = dismissed().put(k, now)
            edit.putString(KEY_DISMISSED, d.toString())
        }
        val recent = recent().put(
            JSONObject()
                .put("t", now)
                .put("app", app)
                .put("signal", signal)
                .put("goal", goal)
                .put("outcome", outcome),
        )
        trim(recent)
        edit.putString(KEY_RECENT, recent.toString()).apply()
    }

    /** The screen the person opens from the long-press: what it has worked out so far. */
    fun summary(): String {
        val stats = stats()
        if (stats.length() == 0) return "还没有学到什么。用几次就会开始记。"
        val b = StringBuilder()
        var bestLine = ""
        var bestScore = 0.0
        for (k in stats.keys()) {
            val s = stats.optJSONObject(k) ?: continue
            val parts = k.split('|')
            if (parts.size < 3) continue
            val app = parts[0].substringAfterLast('.')
            val signal = signalWords(parts[1])
            val goal = parts[2].take(18)
            b.append("· ").append(app).append(" · ").append(signal)
                .append(" · ").append(goal)
                .append("：接受 ").append(s.optInt("a"))
                .append(" / 忽略 ").append(s.optInt("i"))
                .append(" / 拒绝 ").append(s.optInt("d"))
                .append('\n')
            val accept = s.optInt("a")
            val total = accept + s.optInt("i") + s.optInt("d")
            if (total > 0) {
                val score = accept.toDouble() / total
                if (score > bestScore) {
                    bestScore = score
                    bestLine = "在 $app 里$signal，你更愿意我接一句（接受 $accept / 共 $total）。"
                }
            }
        }
        val recent = recent()
        if (recent.length() > 0) {
            b.append("\n最近：\n")
            for (i in (recent.length() - 1) downTo 0) {
                val o = recent.optJSONObject(i) ?: continue
                val raw = o.optString("outcome")
                if (raw == "offered") continue
                val outcome = when (raw) {
                    "accepted" -> "接受"
                    "ignored" -> "忽略"
                    "dismissed" -> "拒绝"
                    "expired" -> "过期"
                    else -> raw
                }
                b.append("· ").append(o.optString("goal").take(18))
                    .append(" → ").append(outcome).append('\n')
                if (recent.length() - i > 6) break
            }
        }
        if (bestLine.isNotEmpty()) b.insert(0, "学到：$bestLine\n\n")
        return b.toString().trim()
    }

    private fun signalWords(signal: String): String = when (signal) {
        "stalled" -> "停住时"
        "off_path" -> "走错页时"
        "dead_tap" -> "点空时"
        "ping_pong" -> "来回翻时"
        "rage_tap" -> "点不动时"
        else -> signal
    }

    private fun key(app: String, signal: String, goal: String): String =
        "$app|$signal|${goal.trim().take(40)}"

    private fun stats(): JSONObject =
        runCatching { JSONObject(prefs.getString(KEY_STATS, "{}") ?: "{}") }.getOrDefault(JSONObject())

    private fun stat(app: String, signal: String, goal: String): JSONObject =
        stats().optJSONObject(key(app, signal, goal)) ?: JSONObject()

    private fun dismissed(): JSONObject =
        runCatching { JSONObject(prefs.getString(KEY_DISMISSED, "{}") ?: "{}") }.getOrDefault(JSONObject())

    private fun recent(): JSONArray =
        runCatching { JSONArray(prefs.getString(KEY_RECENT, "[]")) }.getOrDefault(JSONArray())

    private fun trim(arr: JSONArray) {
        while (arr.length() > RECENT_KEEP) arr.remove(0)
    }

    private fun offersLastHour(now: Long): Int {
        val recent = recent()
        var n = 0
        for (i in 0 until recent.length()) {
            val o = recent.optJSONObject(i) ?: continue
            if (o.optString("outcome") != "offered") continue
            if (now - o.optLong("t") <= 3_600_000L) n++
        }
        return n
    }
}
