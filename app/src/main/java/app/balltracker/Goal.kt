package app.balltracker

/**
 * Turning what a person types or says into something a map can match.
 *
 * This is deliberately dumb: strip the request words, then compare two strings. It is a
 * placeholder for a model call, not a substitute for one — but it makes "把字体调大"
 * find "Display size and text" (alias 字体大小) without a network round trip.
 */
internal object Goal {
    private val STOP = listOf(
        "我想", "我要", "帮我", "请您", "请", "怎么", "如何", "怎样", "在哪", "哪里", "哪儿",
        "设置", "打开", "关闭", "把", "一下", "调大", "调小", "变大", "变小", "改成", "设为",
        "换成", "我的", "需要", "想要", "可以", "麻烦",
        "i want to", "how do i", "where is", "please", "turn on", "turn off", "open", "change",
        "set", "the", "to", "a",
    )

    private val punctuation = Regex("[^0-9a-z\\u4e00-\\u9fff]+")
    private val spaces = Regex("\\s+")

    fun norm(s: String): String {
        var t = s.lowercase()
        for (w in STOP) t = t.replace(w, " ")
        t = t.replace(punctuation, " ")
        return t.replace(spaces, " ").trim()
    }

    /**
     * A label as itself: case and punctuation only. Stop words are for requests, not for
     * names — "设置" is a stop word and also the launcher label of Settings, and stripping
     * it made that app impossible to find.
     */
    fun key(s: String): String =
        s.lowercase().replace(punctuation, "")

    /** 1.0 same, 0.9 one contains the other, otherwise bigram Jaccard. */
    fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        if (a.contains(b) || b.contains(a)) return 0.9
        val ga = grams(a)
        val gb = grams(b)
        if (ga.isEmpty() || gb.isEmpty()) return 0.0
        val inter = ga.count { it in gb }
        return inter.toDouble() / (ga.size + gb.size - inter)
    }

    private fun grams(s: String): Set<String> {
        if (s.length < 2) return if (s.isEmpty()) emptySet() else setOf(s)
        val out = HashSet<String>(s.length)
        for (i in 0 until s.length - 1) out.add(s.substring(i, i + 2))
        return out
    }
}
