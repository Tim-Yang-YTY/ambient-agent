package app.balltracker

import org.json.JSONObject

fun main() {
    check(LiveWire.endpoint("ws-example").startsWith("wss://ws-example.cn-beijing.maas.aliyuncs.com/"))
    for(host in listOf("bad.example.org","host/path","a@evil","")) {
        check(runCatching { LiveWire.endpoint(host) }.isFailure)
    }
    val cfg=LiveWire.session().getJSONObject("session")
    check(cfg.isNull("turn_detection") && cfg.getJSONArray("tools").length()==0 && !cfg.getBoolean("enable_search"))
    val input=LiveWire.question("找字体",listOf("显示和亮度","声音"))
    check(JSONObject(input).getJSONArray("controls").getJSONObject(0).getInt("id")==1)
    check(LiveWire.text(input).getJSONObject("item").getJSONArray("content").getJSONObject(0).getString("text")==input)
    check(LiveWire.imageRequest(input).getJSONObject("response").getString("instructions").contains(input))
    for(label in listOf("收银台","确认支付","验证码","输入密码","123456","abc@example.org","提交订单")) {
        check(!LiveWire.safeLabel(label))
    }
    check(LiveWire.safeLabel("显示和亮度"))
    check(LiveWire.parse("""{"id":1,"hint":"点显示和亮度"}""",2)?.id==1)
    check(LiveWire.parse("""{"id":0,"hint":"向上滑动"}""",0)?.id==0)
    check(LiveWire.parse("""{"id":-1,"hint":"已完成"}""",0)?.id==-1)
    for(bad in listOf("unknown","""{"id":3,"hint":"点这里"}""","""{"id":1,"hint":"确认支付"}""","""{"x":123,"y":456}""")) {
        check(LiveWire.parse(bad,2)==null)
    }
    println("PASS LiveWire endpoint, session, question, visual request, filter, validation")
}
