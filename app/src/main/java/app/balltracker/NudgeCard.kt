package app.balltracker

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView

/**
 * Coco's "SUPPORT AVAILABLE" card, drawn with andee's card recipe: a white pane with a
 * hairline, a tail toward the ball, a small caps eyebrow, one action, one way out, and
 * an X that closes it about a second faster than the timer would.
 *
 * Tapping the body opens the chat with the context; tapping the action starts the
 * guide. Ignoring it lets it fade on its own and counts as half a strike.
 */
internal class NudgeCard(
    private val svc: AccessibilityService,
    private val onAccept: (Nudge) -> Unit,
    private val onDecline: (Nudge) -> Unit,
    private val onOpen: (Nudge) -> Unit,
) {
    companion object {
        private const val TAG = "BallTracker"
        private const val WIDTH_DP = 252
        private const val GAP_DP = 10
        private const val EDGE_DP = 8
    }

    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = svc.resources.displayMetrics.density

    private var host: AndeeSkin.TailCard? = null
    private var params: WindowManager.LayoutParams? = null
    private var current: Nudge? = null

    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()

    fun isShowing(): Boolean = host != null

    fun show(n: Nudge, ballX: Int, ballY: Int, ballSize: Int) {
        hide()
        current = n
        val dm = svc.resources.displayMetrics
        val card = build(n) ?: return
        val width = dp(WIDTH_DP)
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val gap = dp(GAP_DP)
        val x = (ballX + ballSize / 2 - width / 2)
            .coerceIn(dp(EDGE_DP), (dm.widthPixels - width - dp(EDGE_DP)).coerceAtLeast(dp(EDGE_DP)))
        // The tail hangs off the bottom edge, so it only makes sense above the ball.
        val fitsAbove = ballY - gap - card.measuredHeight >= dp(24)
        card.tailX = if (fitsAbove) (ballX + ballSize / 2 - x) else -1
        // The tail adds to the measured height; measure again with it in place.
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val h = card.measuredHeight
        val above = ballY - gap - h
        val placeAbove = above >= dp(24)
        val y = (if (placeAbove) above else ballY + ballSize + gap)
            .coerceIn(dp(24), (dm.heightPixels - h - dp(EDGE_DP)).coerceAtLeast(dp(24)))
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
            this.x = x
            this.y = y
            title = "NudgeCard"
        }
        runCatching { wm.addView(card, p) }
            .onFailure { Log.e(TAG, "the nudge card could not be shown", it); return }
        host = card
        params = p
        AndeeSkin.enter(card)
        card.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    }

    /** Fade it out, then remove — an ignored card should not blink off. */
    fun fadeOutThenRemove() {
        val h = host ?: return
        host = null
        params = null
        current = null
        AndeeSkin.exit(h) { runCatching { wm.removeView(h) } }
    }

    fun hide() {
        val h = host ?: return
        host = null
        params = null
        current = null
        runCatching { wm.removeView(h) }
    }

    fun remove() = hide()

    private fun build(n: Nudge): AndeeSkin.TailCard? {
        val card = AndeeSkin.TailCard(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(10), dp(11))
            background = null
            isClickable = true
            setOnClickListener { current?.let(onOpen) }
        }

        val head = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(
            TextView(svc).apply {
                text = "✦ SUPPORT AVAILABLE"
                setTextColor(AndeeSkin.MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, AndeeSkin.CAPTION_SP)
                letterSpacing = 0.06f
                setTypeface(typeface, Typeface.BOLD)
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        // The X: Coco's bubble can be waved away, and so can this one.
        head.addView(
            TextView(svc).apply {
                text = "×"
                setTextColor(AndeeSkin.MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setPadding(dp(8), 0, dp(4), dp(2))
                isClickable = true
                setOnClickListener { current?.let(onDecline) }
            },
        )
        card.addView(head)

        card.addView(
            TextView(svc).apply {
                text = n.title
                setTextColor(AndeeSkin.TITLE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, AndeeSkin.TITLE_SP)
                setTypeface(typeface, Typeface.BOLD)
                setLineSpacing(0f, 1.08f)
                setPadding(0, dp(3), 0, dp(3))
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
        )
        card.addView(
            TextView(svc).apply {
                text = n.body
                setTextColor(AndeeSkin.SECONDARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, AndeeSkin.BODY_SP)
                setLineSpacing(0f, 1.1f)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, 0, 0, dp(9))
            },
        )

        val actions = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.addView(
            TextView(svc).apply {
                text = if (n.goal.isBlank()) "说说需求" else "继续指引"
                setTextColor(AndeeSkin.ON_TINT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, AndeeSkin.BODY_SP + 1f)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(16), dp(7), dp(16), dp(7))
                background = AndeeSkin.tinted(svc, dp(16))
                isClickable = true
                setOnClickListener { current?.let(onAccept) }
            },
        )
        actions.addView(Space(svc), LinearLayout.LayoutParams(0, 1, 1f))
        actions.addView(
            TextView(svc).apply {
                text = "不用"
                setTextColor(AndeeSkin.LABEL)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, AndeeSkin.BODY_SP + 1f)
                setPadding(dp(12), dp(7), dp(6), dp(7))
                isClickable = true
                setOnClickListener { current?.let(onDecline) }
            },
        )
        card.addView(actions)
        return card
    }
}
