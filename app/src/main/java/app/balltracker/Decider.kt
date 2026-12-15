package app.balltracker

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Skydive-style split, on a phone: a fast model makes one small decision — which
 * visible control advances the goal — while everything around it stays local.
 *
 * It is asked only when the intent table and the screen itself cannot answer. The map
 * and [Intents] are the zero-cost paths; this is the fallback that turns a dead end
 * into a next step. Budget 3.5 s, thinking off, one JSON answer, no prose. Answers are
 * cached per (goal, app, visible labels) for five minutes, so asking twice is instant.
 */
internal class Decider {
    companion object {
        private const val TAG = "BallTracker"
        private const val TIMEOUT_MS = 3500
        private const val CACHE_MS = 5 * 60_000L
        private const val CACHE_MAX = 48
    }

    class Choice(val label: String, val say: String, val action: String? = null)

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ball-decider").apply { isDaemon = true }
    }
    private val cache = LinkedHashMap<String, Pair<Long, Choice>>()

    fun decide(
        goal: String,
        appLabel: String,
        candidates: List<UiTree.Cand>,
        onResult: (Choice?, String?) -> Unit,
    ) {
        if (BuildConfig.ZAI_KEY.isBlank() || candidates.isEmpty()) {
            onResult(null, "no_key_or_candidates")
            return
        }
        val key = cacheKey(goal, appLabel, candidates)
        synchronized(cache) {
            val hit = cache[key]
            if (hit != null && System.currentTimeMillis() - hit.first < CACHE_MS) {
                onResult(hit.second, "cache")
                return
            }
        }
        io.execute {
            var reason: String? = null
            val choice = runCatching { request(goal, appLabel, candidates) }
                .onFailure { reason = it.javaClass.simpleName + ": " + (it.message ?: "") }
                .getOrNull()
            if (choice == null && reason == null) reason = "no_choice"
            if (choice != null && choice.label.isNotEmpty()) {
                synchronized(cache) {
                    cache[key] = System.currentTimeMillis() to choice
                    while (cache.size > CACHE_MAX) cache.remove(cache.keys.first())
                }
            }
            val r = reason
            main.post { onResult(choice, r) }
        }
    }

    /** Open the TLS connection before the first request needs it. */
    fun warmUp() {
        if (BuildConfig.ZAI_KEY.isBlank()) return
        io.execute {
            runCatching {
                val conn = (URL(BuildConfig.ZAI_URL.trimEnd('/') + "/models")
                    .openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 1800
                    readTimeout = 1800
                    setRequestProperty("Authorization", "Bearer ${BuildConfig.ZAI_KEY}")
                    setRequestProperty("Connection", "keep-alive")
                }
                runCatching { conn.responseCode }
                runCatching { conn.inputStream?.close() }
                runCatching { conn.errorStream?.close() }
            }
        }
    }

    private fun cacheKey(goal: String, appLabel: String, candidates: List<UiTree.Cand>): String =
        goal + "|" + appLabel + "|" + candidates.joinToString(",") { (it.label.take(16)) }

    private fun request(goal: String, appLabel: String, candidates: List<UiTree.Cand>): Choice? {
        val list = StringBuilder()
        for (c in candidates) {
            list.append(c.id).append(" | ")
                .append(c.label.take(20)).append(" | ")
                .append(c.cls).append(" | ")
                .append(if (c.clickable) "可点" else "文本").append('\n')
        }
        val sys = "你是手机界面的决策器。只输出一个 JSON 对象，不要代码块，不要解释。" +
            "从下面的控件里选一个能推进目标的：{\"id\": 数字, \"say\": \"不超过 18 字的一句操作\"}。" +
            "id 必须是标着“可点”的控件或输入框，不要选标题、纯文字、整页容器。" +
            "如果目标不在这页：{\"id\":-1,\"action\":\"scroll\"}（还能往下/上滑找）或 " +
            "{\"id\":-1,\"action\":\"back\"} / {\"id\":-1,\"action\":\"home\"} / {\"id\":-1,\"action\":\"none\"}。" +
            "say 是用户自己能做到的动作，不要承诺替他操作。"
        val user = "目标：$goal\n应用：$appLabel\n可见且可操作的控件：\n$list"
        val body = JSONObject()
            .put("model", BuildConfig.ZAI_MODEL)
            .put("temperature", 0.1)
            .put("max_tokens", 96)
            .put("thinking", JSONObject().put("type", "disabled"))
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", sys))
                    .put(JSONObject().put("role", "user").put("content", user)),
            )
        val conn = (URL(BuildConfig.ZAI_URL.trimEnd('/') + "/chat/completions")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${BuildConfig.ZAI_KEY}")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Connection", "keep-alive")
        }
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        if (conn.responseCode !in 200..299) {
            android.util.Log.w(TAG, "decider HTTP ${conn.responseCode}")
            runCatching { conn.errorStream?.close() }
            return null
        }
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        val content = JSONObject(text)
            .optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content").orEmpty()
        val start = content.indexOf('{')
        val end = content.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching { JSONObject(content.substring(start, end + 1)) }.getOrNull() ?: return null
        val action = obj.optString("action").takeIf { it.isNotBlank() }
        val id = obj.optInt("id", -1)
        if (id < 0) {
            return action?.let { Choice("", "", it) } // a navigation answer
        }
        val picked = candidates.firstOrNull { it.id == id } ?: return null
        if (!picked.clickable && !picked.editable) return null // never a title
        val say = obj.optString("say").trim().take(40)
        return Choice(picked.label, say.ifEmpty { "点『${picked.label.take(18)}』" })
        // No disconnect(): the connection stays in the JVM's pool, so the next decision
        // does not pay for DNS and TLS again. The streams above are fully closed.
    }
}
