package app.balltracker

/**
 * Task knowledge, not screen knowledge: what a whole errand looks like across an app.
 *
 * A screen tree can say "there is a 结算 button here"; it cannot say that 订外卖 starts
 * by opening 美团 and ends by confirming an address and an amount. These recipes are
 * that missing layer. They are guidance only: every step is something the person does.
 */
internal object Recipes {
    class Step(
        val text: String,
        /** Labels that, if present on this screen, are the control for this step. */
        val targets: List<String> = emptyList(),
        /** Money, identity or an irreversible submit: the line says to check it yourself. */
        val sensitive: Boolean = false,
    )

    class Recipe(
        val id: String,
        val name: String,
        val keywords: List<String>,
        /** Launcher label of the app that owns the errand. */
        val appLabel: String,
        val steps: List<Step>,
        val needsAddress: Boolean = false,
    )

    private val all = listOf(
        Recipe(
            "takeout", "订外卖",
            listOf("外卖", "点餐", "订餐", "吃饭", "夜宵"),
            "美团",
            listOf(
                Step("打开美团，点底部『外卖』", listOf("外卖")),
                Step("选一家店，把想吃的加入购物车"),
                Step("点『去结算』", listOf("去结算", "结算")),
                Step("核对收货地址和送达时间", listOf("收货地址", "地址", "送至")),
                Step("核对金额后，自己点『提交订单』", listOf("提交订单", "提交"), sensitive = true),
            ),
            needsAddress = true,
        ),
        Recipe(
            "ride", "打车",
            listOf("打车", "出租车", "滴滴", "网约车", "叫车"),
            "高德地图",
            listOf(
                Step("打开高德地图，点『打车』", listOf("打车")),
                Step("输入目的地"),
                Step("核对上车点和车型", listOf("上车点", "确认呼叫")),
                Step("自己点『呼叫车辆』并核对预估价", listOf("呼叫", "立即打车"), sensitive = true),
            ),
        ),
        Recipe(
            "hospital", "挂号",
            listOf("挂号", "看病", "医院", "预约医生", "门诊"),
            "支付宝",
            listOf(
                Step("打开支付宝，搜索『挂号』"),
                Step("选医院和科室"),
                Step("选医生和时段"),
                Step("自己核对就诊人和费用后提交", sensitive = true),
            ),
        ),
        Recipe(
            "phonebill", "交话费",
            listOf("话费", "充值", "缴费", "水电费", "燃气费"),
            "微信",
            listOf(
                Step("打开微信，点『我 → 服务』"),
                Step("选『手机充值』或『生活缴费』", listOf("手机充值", "生活缴费")),
                Step("输入号码或选账单"),
                Step("自己核对金额后支付", sensitive = true),
            ),
        ),
        Recipe(
            "express", "寄快递",
            listOf("寄快递", "快递", "寄件", "顺丰", "菜鸟"),
            "菜鸟",
            listOf(
                Step("打开菜鸟，点『寄件』", listOf("寄件")),
                Step("填寄件人和收件人"),
                Step("选上门时间和物品类型"),
                Step("自己核对运费后下单", sensitive = true),
            ),
        ),
    )

    /** The errand this request is about, if we have one. */
    fun find(query: String): Recipe? {
        val q = query.trim().lowercase()
        if (q.isEmpty() || Intents.searchObject(q) != null) return null
        if ("饿了么" in q || "滴滴" in q) return null
        return all.firstOrNull { r -> r.keywords.any { q.contains(it) } }
    }
}
