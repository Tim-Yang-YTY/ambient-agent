package app.balltracker

import java.util.Locale

/**
 * The step between "what the person asked" and "which control on this screen".
 *
 * A screen tree cannot answer "我想定闹钟": the word 闹钟 is not on the home screen.
 * [Recipes] covers whole errands that span many screens (订外卖, 打车). This covers the
 * much larger middle: one app, a few screens, a named destination. It is a small table
 * of intents — a settings page, an app and the word to look for there — not a model.
 *
 * Each intent is a list of **hops**: ordered label sets. A hop is satisfied by a control
 * that can be touched. That one rule also handles starting in the middle: on
 * Settings > 显示和亮度, the header "显示和亮度" is a title, not a control, so the first
 * hop is skipped and the next one is pointed at. If a hop is below the fold, the guide
 * says which way to slide; if it is not in this app at all, the app's own search box is
 * the way out (we say what to type, the person types it).
 *
 * This is guidance only, as everywhere else: a hop is a control the person taps.
 */
internal object Intents {
    class Route(
        val id: String,
        /** Launcher labels the owning app may have. Empty means "the current app". */
        val appKeys: List<String>,
        /** Ordered label sets; a label set is tried together. */
        val hops: List<List<String>>,
        /** What to type if the route ends at a search box. */
        val searchFor: String? = null,
        /** The concept to type into Settings' search box if a hop is missing. */
        val settingsHint: String? = null,
    )

    private class Rule(
        val id: String,
        val keywords: List<String>,
        val appKeys: List<String>,
        val hops: List<List<String>>,
        val settingsHint: String? = null,
    )

    private val SEARCH = listOf("搜索", "搜一搜", "Search", "查找")
    private val POST = listOf("发布", "写微博", "发微博", "+")

    // Settings rows on a recent Honor/HarmonyOS phone, in the order a person meets them.
    private val settings = listOf(
        Rule("wlan", listOf("wlan", "wi-fi", "wifi", "无线网", "无线局域网", "连网", "网络"),
            listOf("设置"), listOf(listOf("WLAN", "WLAN和网络", "无线局域网", "Wi-Fi")), "WLAN"),
        Rule("bluetooth", listOf("蓝牙", "bluetooth", "耳机配对"),
            listOf("设置"), listOf(listOf("蓝牙", "Bluetooth")), "蓝牙"),
        Rule("mobile", listOf("移动网络", "流量", "双卡", "sim卡"),
            listOf("设置"), listOf(listOf("移动网络", "流量管理", "双卡与移动网络")), "移动网络"),
        Rule("sound", listOf("声音", "铃声", "音量", "静音", "振动", "触感"),
            listOf("设置"), listOf(
                listOf("声音和触感", "声音和振动", "声音"),
                listOf("静音", "响铃", "铃声", "振动", "媒体音量"),
            ), "声音"),
        Rule("dnd", listOf("勿扰", "免打扰", "专注模式", "免打扰模式"),
            listOf("设置"), listOf(listOf("声音和触感", "声音和振动"), listOf("免打扰", "勿扰模式", "专注")), "免打扰"),
        Rule("notification", listOf("通知", "通知栏", "状态栏"),
            listOf("设置"), listOf(listOf("通知和状态栏", "通知")), "通知"),
        Rule("display", listOf("亮度", "屏幕亮度", "自动亮度"),
            listOf("设置"), listOf(listOf("显示和亮度", "显示"), listOf("亮度", "自动调节")), "亮度"),
        Rule("dark", listOf("深色", "夜间模式", "暗色", "深色模式"),
            listOf("设置"), listOf(listOf("显示和亮度", "显示"), listOf("深色", "深色模式", "夜间模式")), "深色"),
        Rule("font", listOf("字体", "字号", "字体大小", "显示大小", "字太小", "字太大"),
            listOf("设置"), listOf(listOf("显示和亮度", "显示"), listOf("字体与显示大小", "字体设置", "字体大小", "显示大小")), "字体"),
        Rule("eye", listOf("护眼", "绿洲护眼"),
            listOf("设置"), listOf(listOf("荣耀绿洲护眼", "护眼模式", "护眼")), "护眼"),
        Rule("battery", listOf("电池", "省电", "耗电", "电量"),
            listOf("设置"), listOf(listOf("电池", "电池管理", "省电模式")), "电池"),
        Rule("storage", listOf("存储", "空间", "内存", "清理垃圾"),
            listOf("设置"), listOf(listOf("存储", "存储和内存")), "存储"),
        Rule("apps", listOf("应用", "卸载", "应用管理", "应用权限"),
            listOf("设置"), listOf(listOf("应用", "应用和服务", "应用管理")), "应用"),
        Rule("password", listOf("密码", "锁屏", "指纹", "人脸", "生物识别", "解锁"),
            listOf("设置"), listOf(listOf("生物识别和密码", "安全和隐私", "安全"), listOf("锁屏密码", "指纹", "人脸识别")), "锁屏密码"),
        Rule("location", listOf("定位", "位置信息", "gps"),
            listOf("设置"), listOf(listOf("隐私和安全", "隐私"), listOf("定位服务", "位置信息")), "定位"),
        Rule("accessibility", listOf("无障碍", "辅助功能"),
            listOf("设置"), listOf(listOf("辅助功能", "无障碍")), "无障碍"),
        Rule("update", listOf("更新", "升级", "系统更新", "软件更新"),
            listOf("设置"), listOf(listOf("系统和更新", "系统更新"), listOf("软件更新", "检查更新", "系统更新")), "系统更新"),
        Rule("about", listOf("型号", "关于手机", "版本", "手机信息", "设备信息"),
            listOf("设置"), listOf(listOf("关于手机", "关于设备")), "关于手机"),
        Rule("language", listOf("语言", "输入法", "键盘"),
            listOf("设置"), listOf(listOf("系统和更新"), listOf("语言和输入法", "语言")), "语言和输入法"),
        Rule("datetime", listOf("日期", "时间", "时区"),
            listOf("设置"), listOf(listOf("系统和更新"), listOf("日期和时间", "时间")), "日期和时间"),
        Rule("hotspot", listOf("热点", "共享网络", "网络共享"),
            listOf("设置"), listOf(listOf("更多连接", "移动网络"), listOf("个人热点", "热点")), "个人热点"),
        Rule("airplane", listOf("飞行模式", "飞行"),
            listOf("设置"), listOf(listOf("飞行模式", "Airplane mode")), "飞行模式"),
    )

    // One app, a word to look for inside it. Empty hops means "just open it".
    private val apps = listOf(
        Rule("clock_alarm", listOf("闹钟", "定闹钟", "叫醒", "起床闹钟"),
            listOf("时钟", "clock"), listOf(listOf("闹钟", "添加闹钟", "新建闹钟", "+"))),
        Rule("clock_timer", listOf("计时器", "倒计时"),
            listOf("时钟", "clock"), listOf(listOf("计时器", "倒计时"))),
        Rule("clock_stopwatch", listOf("秒表"),
            listOf("时钟", "clock"), listOf(listOf("秒表"))),
        Rule("clock_world", listOf("世界时钟", "时差"),
            listOf("时钟", "clock"), listOf(listOf("世界时钟"))),
        Rule("photos", listOf("相册", "照片", "图库", "看照片"),
            listOf("图库", "照片"), listOf(listOf("相册", "照片", "图库"))),
        Rule("camera", listOf("拍照", "录像", "照相"),
            listOf("相机", "camera"), listOf(listOf("拍照", "录像", "相机"))),
        Rule("calculator", listOf("计算", "计算器", "算一下"),
            listOf("计算器", "calculator"), emptyList()),
        Rule("calendar", listOf("日历", "日程", "日程表", "记事"),
            listOf("日历", "calendar"), listOf(listOf("日历", "日程"))),
        Rule("mms", listOf("短信", "信息", "发信息"),
            listOf("信息", "短信", "mms"), listOf(listOf("新建", "写信息", "写短信", "+"))),
        Rule("contacts", listOf("联系人", "通讯录"),
            listOf("联系人", "通讯录", "contacts"), listOf(listOf("新建联系人", "添加", "+"))),
        Rule("phone", listOf("打电话", "拨号", "通话"),
            listOf("电话", "拨号", "phone"), listOf(listOf("拨号", "键盘", "通话"))),
        Rule("files", listOf("文件", "文件管理"),
            listOf("文件管理", "文件", "files"), emptyList()),
        Rule("browser", listOf("浏览器", "网页", "网址"),
            listOf("浏览器", "browser"), listOf(listOf("地址栏", "搜索", "Search"))),
        Rule("music", listOf("音乐", "放歌", "播放音乐"),
            listOf("网易云音乐", "音乐", "music", "听歌"), listOf(listOf("搜索", "发现"))),
        Rule("video", listOf("视频", "看剧", "看电影"),
            listOf("爱奇艺", "视频", "哔哩哔哩", "bilibili"), listOf(listOf("搜索"))),
        Rule("weather", listOf("天气", "气温", "下雨"),
            listOf("天气", "weather"), emptyList()),
        Rule("wechat", listOf("微信", "发微信"),
            listOf("微信", "wechat"), listOf(listOf("搜索", "通讯录"))),
        Rule("taobao", listOf("淘宝", "买东西", "购物"),
            listOf("淘宝", "taobao"), listOf(SEARCH)),
        Rule("jd", listOf("京东"),
            listOf("京东", "jd"), listOf(SEARCH)),
        Rule("pdd", listOf("拼多多"),
            listOf("拼多多", "pdd"), listOf(SEARCH)),
        Rule("meituan", listOf("美团"),
            listOf("美团", "meituan"), listOf(listOf("外卖", "搜索"))),
        Rule("dianping", listOf("点评", "大众点评"),
            listOf("大众点评", "点评", "dianping"), listOf(SEARCH)),
        Rule("eleme", listOf("饿了么"),
            listOf("饿了么", "eleme"), listOf(listOf("搜索", "外卖"))),
        Rule("weibo", listOf("微博"),
            listOf("微博", "weibo"), listOf(POST)),
        Rule("xhs", listOf("小红书"),
            listOf("小红书", "xhs", "xiaohongshu"), listOf(SEARCH)),
        Rule("douyin", listOf("抖音"),
            listOf("抖音", "douyin"), listOf(SEARCH)),
        Rule("bili", listOf("b站", "哔哩哔哩", "bilibili"),
            listOf("哔哩哔哩", "bilibili", "b站"), listOf(SEARCH)),
        Rule("zhihu", listOf("知乎"),
            listOf("知乎", "zhihu"), listOf(SEARCH)),
        Rule("amap", listOf("导航", "地图", "高德"),
            listOf("高德地图", "地图", "高德", "amap"), listOf(listOf("搜索", "路线", "导航"))),
        Rule("didi", listOf("打车", "滴滴", "叫车"),
            listOf("滴滴出行", "滴滴", "didi"), listOf(listOf("打车", "快车", "出发"))),
        Rule("ctrip", listOf("酒店", "机票", "火车票", "携程"),
            listOf("携程旅行", "携程", "ctrip"), listOf(SEARCH)),
        Rule("12306", listOf("12306", "高铁"),
            listOf("铁路12306", "12306"), listOf(SEARCH)),
    )

    /** Common settings words that appear in many apps, not only Settings. */
    private val thesaurus = listOf(
        Pair(listOf("蓝牙"), listOf("蓝牙", "Bluetooth")),
        Pair(listOf("wlan", "wifi", "无线"), listOf("WLAN", "Wi-Fi", "无线局域网")),
        Pair(listOf("静音", "振动"), listOf("静音", "振动", "声音", "铃声")),
        Pair(listOf("亮度"), listOf("亮度", "自动调节")),
        Pair(listOf("深色", "夜间"), listOf("深色", "深色模式", "夜间模式")),
        Pair(listOf("字体", "字号"), listOf("字体与显示大小", "字体大小", "字体设置", "显示大小")),
        Pair(listOf("电池", "省电"), listOf("电池", "省电模式", "电池管理")),
        Pair(listOf("存储", "空间"), listOf("存储", "存储和内存")),
        Pair(listOf("定位", "位置"), listOf("定位服务", "位置信息")),
        Pair(listOf("通知"), listOf("通知", "通知和状态栏")),
        Pair(listOf("密码", "锁屏"), listOf("锁屏密码", "生物识别和密码", "安全")),
        Pair(listOf("更新", "升级"), listOf("软件更新", "系统更新", "检查更新")),
    )

    private fun matches(rule: Rule, q: String): Boolean =
        rule.keywords.any { k -> q.contains(k) } ||
            rule.appKeys.any { k -> k.length >= 2 && q.contains(k.lowercase(Locale.ROOT)) }

    /** The intent this request is about, if we have one. */
    fun resolve(raw: String): Route? {
        val q = raw.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return null
        val obj = searchObject(raw)
        // "在X里搜索Y" / "用X搜Y": any installed app can answer, even one not in the table.
        appInQuery(q)?.let { key ->
            return Route("search_in", listOf(key), listOf(SEARCH), searchFor = obj)
        }
        // A settings rule is chosen by its own words only. Its appKeys are "设置",
        // and every sentence about Settings contains that word; letting it match
        // would make "设置锁屏密码" resolve to whatever rule came first (WLAN).
        // Resolve an explicit app before reading the search object as a settings intent.
        if (obj != null) {
            val prefix = q.substringBefore("搜").substringBefore("找").substringBefore("查")
            apps.firstOrNull { r -> r.appKeys.any { it.length >= 2 && prefix.contains(it, true) } }
                ?.let { return Route(it.id, it.appKeys, listOf(SEARCH), searchFor = obj) }
        }
        val s = settings.mapNotNull { rule ->
            rule.keywords.filter { q.contains(it) }.maxOfOrNull { it.length }?.let { rule to it }
        }.maxByOrNull { it.second }?.first
        if (s != null) return Route(s.id, s.appKeys, s.hops, settingsHint = s.settingsHint)
        val a = apps.firstOrNull { matches(it, q) }
        if (a != null) {
            // "淘宝" alone opens it; "淘宝搜耳机" points at search. A word in the
            // request that is not just the app's own name is the task.
            val extra = a.keywords.any { k ->
                a.appKeys.none { it.equals(k, true) } && q.contains(k)
            }
            val verb = listOf(
                "搜", "找", "发", "买", "订单", "购物车", "外卖", "打车", "导航",
                "新建", "添加", "写", "编辑", "定", "拍", "录",
            ).any { q.contains(it) }
            val task = extra || verb
            return Route(a.id, a.appKeys, if (task) a.hops else emptyList(), searchFor = obj)
        }
        return null
    }

    /** Every label the request could be pointing at, for a live screen search. */
    fun targets(raw: String): List<String> {
        val q = raw.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        settings.filter { r -> r.keywords.any { q.contains(it) } }
            .forEach { r -> r.hops.forEach { out.addAll(it) } }
        apps.filter { matches(it, q) }.forEach { r -> r.hops.forEach { out.addAll(it) } }
        for ((keys, labels) in thesaurus) {
            if (keys.any { q.contains(it) }) out.addAll(labels)
        }
        searchObject(raw)?.let { out.add(it) }
        return out.toList()
    }

    /** What the person wants to search for, if the request says it. */
    fun searchObject(raw: String): String? {
        val m = Regex("(?:搜索|搜一下|搜搜|搜|查找|查一下|找一下|找找|找)\\s*[「『\"“]?([^」』\"”，。,！!?？\\s]{1,24})")
            .find(raw)
        val v = m?.groupValues?.getOrNull(1)?.trim()
            ?.removeSuffix("一下")?.removeSuffix("吧")?.trim()
        return v?.takeIf { it.isNotEmpty() }
    }

    /** The app a request names, when it says "在X里搜". */
    private fun appInQuery(q: String): String? {
        val m = Regex("(?:在|用)([^，。,.!！?？\\s]{2,8}?)(?:里|上|中)?(?:搜索|搜一下|搜|查找|找)")
            .find(q) ?: return null
        val key = m.groupValues[1]
        return key.takeIf { it.isNotEmpty() && it != "这里" && it != "手机" }
    }
}
