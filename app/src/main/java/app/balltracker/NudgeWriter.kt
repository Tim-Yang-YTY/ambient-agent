package app.balltracker

import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * The one model call in the product: turn "why now" into a sentence in the person's
 * situation, instead of a template.
 *
 * It is deliberately tiny and bounded — the card must be quick, so the request has a
 * 2.5 s budget and a rule-written fallback; [thinking] is switched off (with it on,
 * glm-5.3-flash reasons for ~11 s and returns empty content at a small token cap).
 *
 * What leaves the phone is only what the card is about: app label, the goal in the
 * person's words, the signal, and up to six short visible labels. No screenshots, no
 * keystrokes, no identifiers. If the person turns cloud copy off, this is never called.
 */
internal class NudgeWriter {
    companion object {
        private const val TAG = "BallTracker"
        private const val TIMEOUT_MS = 2500
        private const val CACHE_MAX = 24
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "nudge-writer").apply { isDaemon = true }
    }
    private var inFlight: String? = null

    private val cache = object : LinkedHashMap<String, Pair<String, String>>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Pair<String, String>>?,
        ): Boolean = size > CACHE_MAX
    }

    fun write(
        key: String,
        appLabel: String,
        goal: String,
        signal: String,
        samples: List<String>,
        fallback: Pair<String, String>,
        onReady: (Pair<String, String>) -> Unit,
    ) {
        if (BuildConfig.ZAI_KEY.isBlank()) {
            onReady(fallback)
            return
        }
        cache[key]?.let {
            onReady(it)
            return
        }
        if (inFlight == key) return
        inFlight = key
        io.execute {
            val copy = runCatching { request(appLabel, goal, signal, samples) }
                .onFailure { Log.w(TAG, "copy request failed", it) }
                .getOrNull()
            main.post {
                inFlight = null
                if (copy != null) cache[key] = copy
                onReady(copy ?: fallback)
            }
        }
    }

    private fun request(
        appLabel: String,
        goal: String,
        signal: String,
        samples: List<String>,
    ): Pair<String, String>? {
        val sys = "你是手机助手的提示文案作者。只输出一个 JSON 对象：{\"title\":\"…\",\"body\":\"…\"}，" +
            "不要代码块，不要解释。title 不超过 16 个汉字，说明要继续做什么；" +
            "body 不超过 28 个汉字，说明为什么现在提示（依据停留、点空或走错页）。" +
            "不要客套，不要承诺替用户操作，不要编造屏幕上没有的内容；也不要断言目标控件不存在或不在当前页，只描述你观察到的停留、来回或点空。"
        val why = when (signal) {
            "off_path" -> "这一页不在目标路径上"
            "dead_tap" -> "连续点在不可点的位置"
            else -> "在这一页停了一会儿没有操作"
        }
        val visible = samples.take(6).joinToString("、")
        val user = "应用：$appLabel；目标：$goal；信号：$why；当前可见：$visible。请写这张提示卡。"

        val body = JSONObject()
            .put("model", BuildConfig.ZAI_MODEL)
            .put("temperature", 0.35)
            .put("max_tokens", 160)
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
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                Log.w(TAG, "copy HTTP $code: " + conn.errorStream?.bufferedReader()?.use { it.readText() }?.take(160))
                return null
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val content = JSONObject(text)
                .optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("message")?.optString("content").orEmpty()
            val parsed = parse(content)
            if (parsed == null) Log.w(TAG, "copy unparsable: " + content.take(120))
            return parsed
        } finally {
            conn.disconnect()
        }
    }

    /** Accepts the JSON the prompt asked for, fence or no fence. */
    private fun parse(raw: String): Pair<String, String>? {
        if (raw.isBlank()) return null
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching { JSONObject(raw.substring(start, end + 1)) }.getOrNull() ?: return null
        val title = clean(obj.optString("title"))
        val body = clean(obj.optString("body"))
        if (title.isEmpty() || body.isEmpty()) return null
        if (title.length > 24 || body.length > 44) return null
        return title to body
    }

    private fun clean(s: String): String =
        s.trim().trim('"', '「', '」', '“', '”', '。', '\n', '\r')
}
