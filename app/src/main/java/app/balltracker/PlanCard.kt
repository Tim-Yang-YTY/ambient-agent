package app.balltracker

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Coco's `Look up relevant context · 2 taps / go ahead`, on a phone.
 *
 * Before the guide starts moving the ring, it says *what it is about to do* in two or
 * three lines and waits for one tap. Nothing is executed here — the guide only points;
 * the person still does every step, and the list ticks as each one is shown.
 */
internal class PlanCard(
    private val svc: AccessibilityService,
    private val onStart: () -> Unit,
    private val onCancel: () -> Unit,
) {
    companion object {
        private const val TAG = "BallTracker"
        private const val WIDTH_DP = 268
        private const val GAP_DP = 10
        private const val EDGE_DP = 8
    }

    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = svc.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())

    private var host: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var rows: List<TextView> = emptyList()
    private var actions: LinearLayout? = null
    private var counter: TextView? = null
    private var steps: List<String> = emptyList()

    /** Steps the person has actually passed; the pointed-at one is not counted yet. */
    private var done = 0

    /** The step the ring is on right now: highlighted and breathing until the person taps. */
    private var pointed = -1
    private var pulse: android.animation.ValueAnimator? = null
    private var started = false
    private val autoHide = Runnable {
        if (host == null || started) return@Runnable
        val h = host ?: return@Runnable
        host = null
        params = null
        AndeeSkin.exit(h) { runCatching { wm.removeView(h) } }
    }

    // The card's size changes when a step gains "等你点"; placement is re-run with the
    // real height after every render, not only when it first appears.
    private var anchorX = 0
    private var anchorY = 0
    private var anchorSize = 0
    private var anchorAvoid: Rect? = null

    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()

    fun isShowing(): Boolean = host != null

    fun show(steps: List<String>, ballX: Int, ballY: Int, ballSize: Int, avoid: Rect? = null) {
        hide()
        this.steps = steps
        done = 0
        pointed = -1
        remember(ballX, ballY, ballSize, avoid)
        val card = build() ?: return
        val width = minOf(dp(WIDTH_DP), (svc.resources.displayMetrics.widthPixels - dp(16)).coerceAtLeast(1))
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val p = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "PlanCard"
        }
        place(card, p, ballX, ballY, ballSize, avoid)
        runCatching { wm.addView(card, p) }
            .onFailure { Log.e(TAG, "the plan card could not be shown", it); return }
        host = card
        params = p
        started = false
        main.removeCallbacks(autoHide)
        main.postDelayed(autoHide, 30_000L)
        AndeeSkin.enter(card)
        card.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        Log.i(TAG, "plan card at ${p.x},${p.y} size $width x ${card.measuredHeight} steps=${steps.size}")
    }

    /**
     * Stay beside the ball as the guide walks. The card is the assistant's own panel,
     * so it follows the round rather than being left behind at the first screen.
     */
    fun follow(ballX: Int, ballY: Int, ballSize: Int, avoid: Rect? = null) {
        val h = host ?: return
        val p = params ?: return
        remember(ballX, ballY, ballSize, avoid)
        place(h, p, ballX, ballY, ballSize, avoid)
        runCatching { wm.updateViewLayout(h, p) }
    }

    private fun remember(ballX: Int, ballY: Int, ballSize: Int, avoid: Rect?) {
        anchorX = ballX
        anchorY = ballY
        anchorSize = ballSize
        anchorAvoid = avoid
    }

    /**
     * Above the ball when that is clean, below when it is not. A card that covers the
     * ball, or the control the ring is on, teaches the wrong thing: the person cannot
     * see what is being pointed at.
     */
    private fun place(
        h: View,
        p: WindowManager.LayoutParams,
        ballX: Int,
        ballY: Int,
        ballSize: Int,
        avoid: Rect?,
    ) {
        val dm = svc.resources.displayMetrics
        val gap = dp(GAP_DP)
        val w = p.width
        // Text may have changed since the last layout pass; measure before choosing.
        h.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val hgt = h.measuredHeight
        val ball = Rect(ballX, ballY, ballX + ballSize, ballY + ballSize)
        val x = (ballX + ballSize / 2 - w / 2)
            .coerceIn(dp(EDGE_DP), (dm.widthPixels - w - dp(EDGE_DP)).coerceAtLeast(dp(EDGE_DP)))
        val minY = dp(24)
        val bottom = (svc as? TrackerService)?.imeTop()?.takeIf { it > 0 } ?: dm.heightPixels
        val maxY = (bottom - hgt - dp(EDGE_DP)).coerceAtLeast(minY)
        fun cost(rawY: Int): Long {
            val y = rawY.coerceIn(minY, maxY)
            val r = Rect(x, y, x + w, y + hgt)
            var c = overlap(r, ball) * 1000L + (avoid?.let { overlap(r, it) } ?: 0L) * 200L
            if (rawY != y) c += 500_000L // it did not fit where it was asked to go
            return c
        }
        val aboveY = ballY - gap - hgt
        val belowY = ballY + ballSize + gap
        p.x = x
        p.y = if (cost(aboveY) <= cost(belowY)) aboveY else belowY
        p.y = p.y.coerceIn(minY, maxY)
    }

    private fun overlap(a: Rect, b: Rect): Long {
        val l = maxOf(a.left, b.left)
        val r = minOf(a.right, b.right)
        val t = maxOf(a.top, b.top)
        val btm = minOf(a.bottom, b.bottom)
        return if (l < r && t < btm) (r - l).toLong() * (btm - t) else 0L
    }

    /**
     * A step was just pointed at. Marks it, and anything before it, done; the next one
     * becomes current. Called from the guide as it walks.
     */
    fun progress(label: String) {
        if (host == null) return
        val at = indexOf(label)
        if (at < 0 || at == pointed || at < done) return
        // Pointing at a later step means the one that was waiting got done; skipped
        // steps are done too.
        if (pointed >= 0) done = maxOf(done, pointed + 1)
        done = maxOf(done, at)
        pointed = at
        render()
    }

    /** A step finished without a ring (a value read, or an app switch): tick it now. */
    fun complete(label: String) {
        if (host == null) return
        val at = indexOf(label)
        if (at < 0) return
        done = maxOf(done, at + 1)
        if (pointed <= at) pointed = -1
        render()
        rows.getOrNull(at)?.let { row ->
            row.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            if (!Motion.reduced()) {
                // A small settle, not a bounce: the tick is the signal, this is weight.
                row.animate()
                    .scaleX(1.04f).scaleY(1.04f)
                    .setDuration(90L).setInterpolator(Motion.easeOut)
                    .withEndAction {
                        row.animate()
                            .scaleX(1f).scaleY(1f)
                            .setDuration(120L).setInterpolator(Motion.easeOut)
                            .start()
                    }
                    .start()
            }
        }
    }

    /**
     * Steps may carry an app prefix ("Chrome · Search or type URL"). The guide names the
     * control, so match on the tail as well as the whole line.
     */
    private fun indexOf(label: String): Int = steps.indexOfFirst {
        it == label || it.endsWith("· $label") || it.endsWith(label)
    }

    /** The round has begun: the list is now a progress board, not a question. */
    fun markStarted() {
        started = true
        main.removeCallbacks(autoHide)
        actions?.visibility = View.GONE
        render()
        // It follows the ball across the app; a touchable card that size will swallow
        // taps meant for the very control it is pointing at. Once the walk is on, the
        // card is a picture: every touch goes through to the app underneath.
        params?.let { p ->
            p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            host?.let { runCatching { wm.updateViewLayout(it, p) } }
        }
    }

    fun hide() {
        val h = host ?: return
        main.removeCallbacks(autoHide)
        pulse?.cancel()
        pulse = null
        host = null
        params = null
        rows = emptyList()
        actions = null
        counter = null
        steps = emptyList()
        done = 0
        pointed = -1
        runCatching { wm.removeView(h) }
    }

    fun remove() = hide()

    private fun render() {
        rows.forEachIndexed { i, tv ->
            val active = if (pointed >= 0) pointed else done
            tv.visibility = if (started && i != active) View.GONE else View.VISIBLE
            val waiting = i == pointed
            val next = i == done && !waiting
            tv.text = when {
                i < done -> "✓  ${steps[i]}"
                // Keep the two words together: "等/你/点" split across lines reads
                // like a typo. The line break is deliberate, the word is not broken.
                waiting -> "${i + 1}.  ${steps[i]}"
                else -> "${i + 1}.  ${steps[i]}"
            }
            tv.setTextColor(
                when {
                    i < done -> AndeeSkin.MUTED
                    waiting || next -> AndeeSkin.ACCENT
                    else -> AndeeSkin.TITLE
                },
            )
            tv.setTypeface(tv.typeface, if (waiting || next) Typeface.BOLD else Typeface.NORMAL)
            if (!waiting) tv.alpha = 1f
        }
        counter?.text = "$done/${steps.size}"
        pulseTo(pointed)
        relayout()
    }

    /** The text grew or shrank: re-measure, then choose the side again. */
    private fun relayout() {
        val h = host ?: return
        val p = params ?: return
        place(h, p, anchorX, anchorY, anchorSize, anchorAvoid)
        runCatching { wm.updateViewLayout(h, p) }
    }

    /**
     * A slow breath on the step the ring is on. It says "I am waiting on you, not
     * working": the tick only appears after the person taps and the guide moves on.
     */
    private fun pulseTo(index: Int) {
        if (index < 0 || index >= rows.size || Motion.reduced()) {
            // Reduce Motion: no breathing; "· 等你点" still says it in words.
            pulse?.cancel()
            pulse = null
            rows.forEach { it.alpha = 1f }
            return
        }
        if (pulse != null) return
        pulse = android.animation.ValueAnimator.ofFloat(1f, 0.72f).apply {
            duration = 1600L
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.REVERSE
            interpolator = Motion.easeInOut
            addUpdateListener { rows.getOrNull(pointed)?.alpha = it.animatedValue as Float }
        }.also { it.start() }
    }

    private fun build(): LinearLayout? {
        val card = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(10))
            background = AndeeSkin.card(svc, dp(AndeeSkin.RADIUS_DP))
            elevation = dp(10).toFloat()
        }

        val head = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(
            TextView(svc).apply {
                text = "我打算这样"
                setTextColor(AndeeSkin.SECONDARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTypeface(typeface, Typeface.BOLD)
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        counter = TextView(svc).apply {
            text = "0/${steps.size}"
            setTextColor(AndeeSkin.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        head.addView(counter)
        card.addView(head)

        val list = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(8))
        }
        val built = ArrayList<TextView>(steps.size)
        for (s in steps) {
            val row = TextView(svc).apply {
                text = s
                setTextColor(AndeeSkin.TITLE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(0f, 1.1f)
                maxLines = 3
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, dp(3))
            }
            built.add(row)
            list.addView(row)
        }
        rows = built
        card.addView(list)

        val actions = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        this.actions = actions
        actions.addView(
            TextView(svc).apply {
                text = "开始"
                setTextColor(AndeeSkin.ON_TINT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(18), dp(7), dp(18), dp(7))
                background = AndeeSkin.tinted(svc, dp(16))
                isClickable = true
                setOnClickListener { onStart() }
            },
        )
        actions.addView(
            TextView(svc).apply {
                text = "算了"
                setTextColor(AndeeSkin.LABEL)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(dp(14), dp(7), dp(8), dp(7))
                isClickable = true
                setOnClickListener { onCancel() }
            },
        )
        card.addView(actions)
        render()
        return card
    }

    private val ACCENT = 0xFF2F7CF6.toInt()
}
