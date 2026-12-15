package app.balltracker

/** Local-only intervention rules. A pause alone never starts a new conversation. */
internal object AmbientPolicy {
    private val irreversible = listOf("提交", "付款", "支付确认", "确认支付", "立即支付",
        "立即下单", "确认下单", "确认呼叫", "立即打车", "验证身份", "人脸验证", "确认转账",
        "place order", "pay now", "submit", "confirm payment")

    fun review(label: String) = irreversible.any { label.contains(it, ignoreCase = true) }

    fun offer(signal: String?, ageMs: Long, sameApp: Boolean, sensitive: Boolean) =
        sameApp && !sensitive && ageMs in 0L..8_000L &&
            (signal == "ping_pong" || signal == "rage_tap")

    fun canShow(origin: String, current: String?, expires: Long, now: Long) =
        origin.isNotBlank() && origin == current && now < expires
}
