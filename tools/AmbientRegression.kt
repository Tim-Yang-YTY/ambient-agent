package app.balltracker

/** Pure Kotlin replay tests. Run without Android, adb, a key or a network. */
fun main() {
    val routes = mapOf(
        "打开蓝牙" to "bluetooth", "开WiFi" to "wlan", "调大字体" to "font",
        "打开移动网络" to "mobile", "共享网络" to "hotspot", "设置锁屏密码" to "password",
        "飞行模式" to "airplane", "打开护眼模式" to "eye", "调亮度" to "display",
        "查看手机型号" to "about", "打开闹钟" to "clock_alarm", "秒表" to "clock_stopwatch",
        "打开图库" to "photos", "打开相机" to "camera", "打开美团" to "meituan",
        "淘宝搜蓝牙耳机" to "taobao", "京东搜手机" to "jd", "微信搜视频" to "wechat",
        "小红书搜字体" to "xhs", "抖音搜外卖" to "douyin", "B站搜网络" to "bili",
        "微博搜热点" to "weibo", "美团搜披萨" to "meituan", "在淘宝里搜蓝牙" to "search_in"
    )
    for ((q, expected) in routes) {
        val r = Intents.resolve(q)
        check(Recipes.find(q) == null && r?.id == expected) { "$q -> ${r?.id}, expected $expected" }
        if ("搜" in q) check(r!!.hops.first().contains("搜索"))
    }
    check(Intents.resolve("打开美团")!!.hops.isEmpty())
    check(Intents.resolve("调大字体")!!.hops.size == 2)
    check(Intents.resolve("飞行模式")!!.hops.isNotEmpty())
    check(Recipes.find("美团点外卖")?.id == "takeout")
    check(Recipes.find("饿了么点外卖") == null)
    val watch = StuckWatch()
    val none = StuckWatch.Signal.NONE
    val t = 100000L
    check(listOf("a","b","a","b").mapIndexed { i,s -> watch.onScreen(s,t+i*1000) } ==
        listOf(none,none,none,StuckWatch.Signal.PING_PONG))
    check(watch.onScreen("a",t+5000) == none && watch.onScreen("b",t+6000) == none)
    for (ms in listOf(0,20,200)) check(watch.onTap(10,20,t+7000+ms) == none)
    check(watch.onTap(10,20,t+7450) == StuckWatch.Signal.RAGE_TAP)
    check(watch.onTap(10,20,t+7600) == none)
    check(AmbientPolicy.offer("rage_tap",1000,true,false))
    check(!AmbientPolicy.offer("rage_tap",1000,true,true))
    check(!AmbientPolicy.offer("ping_pong",1000,false,false))
    check(!AmbientPolicy.offer("ping_pong",9000,true,false))
    check(!AmbientPolicy.offer("idle",2000,true,false))
    check(!AmbientPolicy.canShow("a","b",100,50))
    check(!AmbientPolicy.canShow("a","a",100,100))
    check(AmbientPolicy.canShow("a","a",100,99))
    listOf("提交订单","确认支付","Pay now","确认呼叫").forEach { check(AmbientPolicy.review(it)) }
    check(!AmbientPolicy.review("支付宝"))
    println("PASS: ${routes.size} intent cases plus recipe, intervention, cooldown and review checks")
}
