package app.balltracker

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * The one screen, built like andee's settings card: a light backdrop, one white card,
 * accent section titles, recessed panels inside it, and segmented pickers whose pane
 * slides between cells. Same tokens as the floating cards, so the app and the overlays
 * read as one product.
 */
class MainActivity : Activity() {
    companion object {
        private const val SHOWN_LINES = 30
        private val TIME = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        private const val BACKDROP = 0xFFF6F7F9.toInt()

        /** Whether this app's service is among the enabled accessibility services. */
        fun accessibilityEnabled(context: Context): Boolean {
            val expected = ComponentName(context, TrackerService::class.java).flattenToString()
            val enabled = try {
                Settings.Secure.getString(context.contentResolver, "enabled_accessibility_services")
            } catch (e: Exception) {
                null
            } ?: return false
            return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }

    private lateinit var status: TextView
    private lateinit var statusPath: TextView
    private lateinit var followSeg: AndeeSkin.Segmented
    private lateinit var nudgeSeg: AndeeSkin.Segmented
    private lateinit var cloudSeg: AndeeSkin.Segmented
    private lateinit var learned: TextView
    private lateinit var log: TextView
    private val lines = ArrayDeque<String>()
    private var observer: ((String) -> Unit)? = null
    private val store by lazy { NudgeStore(this) }
    private var launched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(28))
        }

        column.addView(
            TextView(this).apply {
                text = s(R.string.app_name)
                textSize = 26f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(AndeeSkin.TITLE)
            },
        )
        column.addView(
            TextView(this).apply {
                text = "跟着你做，需要时再开口"
                textSize = AndeeSkin.BODY_SP
                setTextColor(AndeeSkin.SECONDARY)
                setPadding(0, dp(2), 0, dp(12))
            },
        )

        val card = card()
        card.addView(section("状态"))
        val statusPanel = panel(card)
        status = TextView(this).apply {
            textSize = 13.5f
            setTextColor(AndeeSkin.TITLE)
            setLineSpacing(0f, 1.15f)
        }
        statusPanel.addView(status)
        statusPath = TextView(this).apply {
            textSize = AndeeSkin.CAPTION_SP
            setTextColor(AndeeSkin.MUTED)
            setLineSpacing(0f, 1.1f)
            setPadding(0, dp(4), 0, 0)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        statusPanel.addView(statusPath)

        card.addView(section("环境感知"))
        val followPanel = panel(card)
        followSeg = segRow(
            followPanel,
            "跟随球",
            AndeeSkin.Segmented(this, listOf("感知中", "已暂停"), 0) { i ->
                TrackerService.instance?.setPaused(i == 1)
                refresh()
            },
        )

        card.addView(section("Qwen 实时指引"))
        val realtimePanel = panel(card)
        linkRow(realtimePanel,"配置百炼连接") { LiveSetup.show(this) }
        realtimePanel.addView(TextView(this).apply {
            text = "默认本地。点悬浮球后，可单独开启本次实时指引。切换应用或点顶部 × 结束。"
            textSize = AndeeSkin.CAPTION_SP
            setTextColor(AndeeSkin.MUTED)
        })
        card.addView(section("适时提醒"))
        val activePanel = panel(card)
        nudgeSeg = segRow(
            activePanel,
            "主动提示",
            AndeeSkin.Segmented(this, listOf("开", "关"), 0) { i ->
                store.enabled = i == 0
                refresh()
            },
        )
        cloudSeg = segRow(
            activePanel,
            "联网生成提示文案",
            AndeeSkin.Segmented(this, listOf("开", "关"), 0) { i ->
                store.cloudCopy = i == 0
                refresh()
            },
        )

        activePanel.addView(TextView(this).apply {
            text = if (BuildConfig.ZAI_KEY.isBlank()) "本地模式 · 重复操作时可能提示。未配置模型，联网文案不可用。"
                else "模型兜底会发送目标和候选控件。联网文案开启后还会发送部分界面文字。"
            textSize = AndeeSkin.CAPTION_SP
            setTextColor(AndeeSkin.MUTED)
            setPadding(0, dp(8), 0, dp(8))
        })
        if (BuildConfig.ZAI_KEY.isBlank()) {
            activePanel.getChildAt(activePanel.indexOfChild(cloudSeg) - 1).visibility = View.GONE
            cloudSeg.visibility = View.GONE
        }
        card.addView(section("权限"))
        val permPanel = panel(card)
        linkRow(permPanel, s(R.string.open_accessibility)) {
            runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        linkRow(permPanel, s(R.string.open_overlay)) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                )
            }
        }

        card.addView(section(s(R.string.learned_title)))
        val learnedPanel = panel(card)
        learned = TextView(this).apply {
            textSize = AndeeSkin.BODY_SP
            setTextColor(AndeeSkin.LABEL)
            setLineSpacing(0f, 1.2f)
        }
        learnedPanel.addView(learned)

        card.addView(section(s(R.string.events_title)))
        val logPanel = panel(card)
        log = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            text = s(R.string.no_events_yet)
            setTextColor(AndeeSkin.LABEL)
            setLineSpacing(0f, 1.2f)
        }
        logPanel.addView(log)
        logPanel.addView(
            TextView(this).apply {
                text = s(R.string.where_events_go)
                textSize = AndeeSkin.CAPTION_SP
                setTextColor(AndeeSkin.MUTED)
                setLineSpacing(0f, 1.2f)
                setPadding(0, dp(10), 0, 0)
            },
        )

        column.addView(card)
        setContentView(
            ScrollView(this).apply {
                setBackgroundColor(BACKDROP)
                addView(column)
            },
        )
    }

    override fun onResume() {
        super.onResume()
        refresh()
        val sink = TrackerService.instance?.events()
        if (sink != null) {
            lines.clear()
            for (line in sink.recent().takeLast(SHOWN_LINES)) lines.addLast(pretty(line))
            if (lines.isNotEmpty()) log.text = lines.joinToString("\n")
            observer = sink.observe { line -> show(line) }
        }
        TrackerService.instance?.ensureBall()
        if (!launched) {
            launched = true
            TrackerService.instance?.playLaunch()
        }
    }

    override fun onPause() {
        observer?.let { o -> TrackerService.instance?.events()?.stopObserving(o) }
        observer = null
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        refresh()
    }

    private fun refresh() {
        val service = TrackerService.instance
        status.text = when {
            service == null || !accessibilityEnabled(this) -> s(R.string.status_accessibility_off)
            !Settings.canDrawOverlays(this) -> s(R.string.status_overlay_off)
            service.isPaused() -> s(R.string.status_paused)
            else -> s(R.string.status_following)
        }
        statusPath.text = if (service == null) "开启后可在其他应用中获得提示"
            else "轻点提问 · 长按说话 · 双击暂停或恢复"
        statusPath.visibility = if (statusPath.text.isNullOrBlank()) View.GONE else View.VISIBLE

        followSeg.select(if (service?.isPaused() == true) 1 else 0, notify = false)
        nudgeSeg.select(if (store.enabled) 0 else 1, notify = false)
        cloudSeg.select(if (store.cloudCopy) 0 else 1, notify = false)
        learned.text = store.summary()
    }

    private fun show(line: String) {
        if (lines.size >= SHOWN_LINES) lines.removeFirst()
        lines.addLast(pretty(line))
        log.text = lines.joinToString("\n")
    }

    /** `12:03:41 tap 微信 [12 chars] [540,980,180,220]`. */
    private fun pretty(line: String): String {
        val o = try {
            JSONObject(line)
        } catch (e: Exception) {
            return line
        }
        val b = StringBuilder(TIME.format(Date(o.optLong("t"))))
        b.append(' ').append(o.optString("kind"))
        for (k in listOf("app", "text", "desc", "flips", "after_ms", "count", "home")) {
            if (o.has(k)) b.append(' ').append(o.get(k).toString())
        }
        if (o.has("bounds")) b.append(' ').append(o.getJSONArray("bounds"))
        return b.toString()
    }

    // ---- andee-shaped pieces ----

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(6), dp(16), dp(18))
        background = AndeeSkin.card(this@MainActivity, dp(20))
    }

    private fun section(title: String): TextView = TextView(this).apply {
        text = title
        textSize = AndeeSkin.CAPTION_SP
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(AndeeSkin.ACCENT)
        letterSpacing = 0.08f
        setPadding(0, dp(18), 0, dp(8))
    }

    private fun panel(parent: LinearLayout): LinearLayout {
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = AndeeSkin.panel(this@MainActivity, dp(16))
        }
        parent.addView(
            p,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(2) },
        )
        return p
    }

    private fun segRow(parent: LinearLayout, label: String, seg: AndeeSkin.Segmented): AndeeSkin.Segmented {
        parent.addView(
            TextView(this).apply {
                text = label
                textSize = AndeeSkin.BODY_SP
                setTextColor(AndeeSkin.LABEL)
                setPadding(0, 0, 0, dp(6))
            },
        )
        parent.addView(
            seg,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(12) },
        )
        return seg
    }

    private fun linkRow(parent: LinearLayout, label: String, onClick: () -> Unit) {
        parent.addView(
            TextView(this).apply {
                text = label
                textSize = 13.5f
                setTextColor(AndeeSkin.ACCENT)
                setPadding(0, dp(8), 0, dp(8))
                isClickable = true
                setOnClickListener { onClick() }
            },
        )
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    /** The product's voice is Chinese; keep this screen in Chinese on any device. */
    private fun s(id: Int): String {
        val cfg = Configuration(resources.configuration)
        cfg.setLocale(Locale.SIMPLIFIED_CHINESE)
        return createConfigurationContext(cfg).getString(id)
    }
}
