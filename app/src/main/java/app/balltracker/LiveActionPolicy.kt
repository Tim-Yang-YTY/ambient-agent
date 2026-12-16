package app.balltracker

/** Decisions use a fresh observation; uncertainty always returns control to the person. */
internal object LiveActionPolicy {
    enum class Decision { CLICK, GUIDE }
    private val confirmation = Regex("发送|提交|删除|购买|支付|付款|转账|确认|允许|授权|安装|卸载|send|submit|delete|purchase|pay|allow|install", RegexOption.IGNORE_CASE)
    fun decide(action: String, label: String, hint: String, matches: Int, fresh: Boolean): Decision =
        if (action == "click" && fresh && matches == 1 &&
            !confirmation.containsMatchIn(label + " " + hint)) Decision.CLICK else Decision.GUIDE
}
