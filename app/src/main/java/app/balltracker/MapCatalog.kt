package app.balltracker

import android.content.Context
import java.util.Locale

/**
 * Every execution map we ship, read once at startup. PhoneGo's maps are iOS paths; the
 * lapels match, so several of them (Weibo, JD, Xiaohongshu) apply to the Android app by
 * package, and the rest are found by app name. The map is knowledge; the guide still
 * only points.
 */
internal object MapCatalog {
    private val byPackage = HashMap<String, AppMap>()
    private val byName = HashMap<String, AppMap>()
    @Volatile private var loaded = false
    fun ready() = loaded

    /** The maps' own app names in the languages the launcher shows. */
    private val nameAliases = mapOf(
        "dianping" to listOf("大众点评", "点评"),
        "settings" to listOf("设置", "settings"),
        "calendar" to listOf("日历", "calendar"),
        "music" to listOf("音乐", "music"),
        "foodpanda" to listOf("foodpanda", "外卖"),
        "jd" to listOf("京东", "jd"),
        "weibo" to listOf("微博", "weibo"),
        "xiaohongshu" to listOf("小红书", "xiaohongshu"),
    )

    fun loadAll(context: Context): Int {
        if (loaded) return byPackage.size
        val names = runCatching { context.assets.list("maps") }.getOrDefault(emptyArray()) ?: emptyArray()
        for (file in names) {
            if (!file.endsWith(".json")) continue
            val map = runCatching {
                val text = context.assets.open("maps/$file").bufferedReader().use { it.readText() }
                AppMap.parse(org.json.JSONObject(text))
            }.getOrNull() ?: continue
            byPackage[map.pkg] = map
            val key = map.appName.lowercase(Locale.ROOT)
            byName[key] = map
            nameAliases[key]?.forEach { alias -> byName[alias.lowercase(Locale.ROOT)] = map }
        }
        loaded = true
        android.util.Log.i("BallTracker", "execution maps loaded: ${byPackage.size}")
        return byPackage.size
    }

    fun warmIndexes() {
        if (loaded) byPackage.values.forEach { it.warmIndex() }
    }

    fun count(): Int = byPackage.size

    fun forPackage(pkg: String): AppMap? = byPackage[pkg]

    /** Match by the launcher label: exact, then contains, in either direction. */
    fun forLabel(label: String): AppMap? {
        if (label.isBlank()) return null
        val l = label.lowercase(Locale.ROOT)
        byName[l]?.let { return it }
        return byName.entries.firstOrNull { (k, _) ->
            k.isNotEmpty() && (l.contains(k) || k.contains(l))
        }?.value
    }
}
