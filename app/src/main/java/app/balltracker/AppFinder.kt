package app.balltracker

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Which app could answer this request. Guidance-only: this never launches anything, it
 * only names the app so the guide can say "open Clock" and pick up when the person does.
 *
 * Names are matched with [Goal.key], which keeps "设置" intact; the request's stop words
 * are stripped by [Goal.norm] instead. The package list is read once on a background
 * thread at service start, because the first query otherwise pays for enumerating every
 * app on the phone (~2 s on a Honor ROM).
 */
internal class AppFinder(private val context: Context) {
    class App(val pkg: String, val label: String, val score: Double)

    private var cached: List<App>? = null

    /** Apps whose launcher label differs from the word people use, and the system set. */
    private val aliases = listOf(
        Triple(listOf("闹钟", "时钟", "起床", "clock", "alarm"), "clock", 0.92),
        Triple(listOf("设置", "settings", "系统设置"), "settings", 0.95),
        Triple(listOf("浏览器", "chrome", "网页"), "browser", 0.85),
        Triple(listOf("相机", "拍照", "camera"), "camera", 0.85),
        Triple(listOf("日历", "calendar", "日程"), "calendar", 0.85),
        Triple(listOf("计算器", "calculator"), "calculator", 0.88),
        Triple(listOf("微信", "wechat"), "wechat", 0.95),
        Triple(listOf("相册", "photos", "图库", "照片"), "photos", 0.88),
        Triple(listOf("邮件", "gmail", "mail"), "gmail", 0.8),
        Triple(listOf("信息", "短信", "mms"), "mms", 0.88),
        Triple(listOf("联系人", "通讯录", "contacts"), "contacts", 0.88),
        Triple(listOf("电话", "拨号", "phone"), "dialer", 0.85),
        Triple(listOf("文件", "filemanager"), "filemanager", 0.85),
        Triple(listOf("天气", "weather"), "weather", 0.85),
        Triple(listOf("音乐", "music", "听歌"), "music", 0.8),
        Triple(listOf("视频", "video", "看剧"), "video", 0.78),
    )

    /** Package names on the phones this is tested on, as a first, unambiguous answer. */
    private val known = mapOf(
        "设置" to "com.android.settings",
        "settings" to "com.android.settings",
        "时钟" to "com.hihonor.deskclock",
        "闹钟" to "com.hihonor.deskclock",
        "图库" to "com.hihonor.photos",
        "相册" to "com.hihonor.photos",
        "相机" to "com.hihonor.camera",
        "日历" to "com.hihonor.calendar",
        "联系人" to "com.hihonor.contacts",
        "信息" to "com.hihonor.mms",
        "短信" to "com.hihonor.mms",
        "文件管理" to "com.hihonor.filemanager",
        "浏览器" to "com.honor.browser",
        "计算器" to "com.hihonor.calculator",
        "天气" to "com.hihonor.android.totemweather",
        "美团" to "com.sankuai.meituan",
        "淘宝" to "com.taobao.taobao",
        "京东" to "com.jingdong.app.mall",
        "拼多多" to "com.xunmeng.pinduoduo",
        "微博" to "com.sina.weibo",
        "小红书" to "com.xingin.xhs",
        "抖音" to "com.ss.android.ugc.aweme",
        "哔哩哔哩" to "tv.danmaku.bili",
        "b站" to "tv.danmaku.bili",
        "知乎" to "com.zhihu.android",
        "微信" to "com.tencent.mm",
        "大众点评" to "com.dianping.v1",
        "高德地图" to "com.autonavi.minimap",
        "高德" to "com.autonavi.minimap",
        "滴滴" to "com.sdu.didi.psnger",
        "滴滴出行" to "com.sdu.didi.psnger",
        "携程" to "ctrip.android.view",
        "12306" to "com.MobileTicket",
        "网易云音乐" to "com.netease.cloudmusic",
        "爱奇艺" to "com.qiyi.video",
        "keep" to "com.gotokeep.keep",
    )

    /** Read the launcher list off the main thread, before the first request needs it. */
    fun warmUp() {
        if (cached != null) return
        Thread({ runCatching { apps() } }, "ball-apps-warm").apply { isDaemon = true }.start()
    }

    fun find(query: String): App? {
        val q = Goal.key(query)
        if (q.isEmpty()) return null
        // A known package is one lookup and cannot be confused with a similar label.
        for ((k, pkg) in known) {
            val kk = Goal.key(k)
            if (kk.isNotEmpty() && q.contains(kk)) {
                installed(pkg)?.let { return App(pkg, label(pkg), 1.0) }
            }
        }
        var best: App? = null
        for (app in apps()) {
            val labelKey = Goal.key(app.label)
            val pkgKey = app.pkg.lowercase()
            var score = Goal.similarity(q, labelKey)
            if (labelKey.isNotEmpty() && q.contains(labelKey)) score = maxOf(score, 0.9)
            if (q.isNotEmpty() && labelKey.contains(q)) score = maxOf(score, 0.85)
            if (pkgKey.contains(q)) score = maxOf(score, 0.8)
            for ((words, key, bonus) in aliases) {
                val keyed = labelKey.contains(key) || pkgKey.contains(key) ||
                    words.any { Goal.key(it) == labelKey || Goal.key(it) == pkgKey }
                if (keyed && words.any { q.contains(Goal.key(it)) }) score = maxOf(score, bonus)
            }
            if (score >= 0.6 && (best == null || score > best!!.score)) {
                best = App(app.pkg, app.label, score)
            }
        }
        return best
    }

    /** The best of several names for one app ("时钟", "闹钟", "clock"). */
    fun findAny(keys: List<String>): App? =
        keys.mapNotNull { find(it) }.maxByOrNull { it.score }

    /** Debug only: the launchable apps this phone has. */
    fun list(): List<App> = apps().sortedBy { it.label }

    private fun installed(pkg: String): String? = try {
        context.packageManager.getApplicationInfo(pkg, 0)
        pkg
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    private fun label(pkg: String): String = try {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        pkg
    }

    private fun apps(): List<App> {
        cached?.let { return it }
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = runCatching {
            pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())
        val out = ArrayList<App>(infos.size)
        val seen = HashSet<String>()
        for (info in infos) {
            val pkg = info.activityInfo?.packageName ?: continue
            if (pkg == context.packageName || !seen.add(pkg)) continue
            val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
            out.add(App(pkg, label, 0.0))
        }
        cached = out
        return out
    }
}
