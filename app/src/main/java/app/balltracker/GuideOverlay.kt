package app.balltracker

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView

/**
 * The pointing layer: a ring around one control, a short tether from the ball to it, and
 * one short line of text that types itself out.
 *
 * The window cannot be touched ([WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE]): every
 * finger on it lands on the app underneath, exactly as if this window were not there.
 * It belongs to the accessibility service, so it needs no extra grant and disappears when
 * the service does.
 *
 * One target at a time, always: [ring] replaces the previous ring rather than adding one,
 * and [clear] takes everything down together.
 */
internal class GuideOverlay(private val svc: AccessibilityService) {
    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = svc.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())

    private var host: FrameLayout? = null
    private var painter: Painter? = null
    private var bubble: TextView? = null
    private var bubbleParams: FrameLayout.LayoutParams? = null
    private var typing: Runnable? = null
    private var lastText = ""

    /** Diagnostic: how many clean spots existed and which one won. */
    var lastChoice = ""

    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()

    /** Point at a control: a cursor lands on it, the way Skydive's pointer does. */
    fun ring(r: Rect?) {
        ensure()
        painter?.showPointer(r)
    }

    /** A short, quiet tactile tick for a step that just began. */
    fun tick() {
        host?.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    }

    /** True while a pointer is up; the judge uses it to avoid double-guiding. */
    fun isRinging(): Boolean = painter?.isPointing() == true

    /** Kept for callers that used the old tether; the pointer needs no line. */
    fun tether(from: Point?, to: Point?) {}

    /**
     * Puts one line next to the ball, on [ballOnRight]'s side of it, and types it in.
     * The box is measured once and then frozen, so the words fill it without it growing.
     */
    fun say(
        text: String,
        ballX: Int,
        ballY: Int,
        ballSize: Int,
        ballOnRight: Boolean,
        avoid: Rect?,
        obstacles: List<Rect>,
        retype: Boolean = true,
        /** A status pill under the status bar instead of a card beside the ball. */
        top: Boolean = false,
    ): Rect? {
        val h = ensure() ?: return null
        val tv = bubble ?: TextView(svc).apply {
            // andee's card tokens: near-black label on a white pane with a hairline,
            // one step above the content instead of a separate poster.
            setTextColor(AndeeSkin.LABEL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setLineSpacing(0f, 1.12f)
            setPadding(dp(13), dp(9), dp(13), dp(9))
            background = AndeeSkin.card(svc, dp(18))
            elevation = dp(8).toFloat()
            maxLines = 3
            hideFromAccessibility()
        }.also {
            bubble = it
            val lp = FrameLayout.LayoutParams(dp(110), dp(36))
            bubbleParams = lp
            h.addView(it, lp)
        }

        val dm = svc.resources.displayMetrics
        val maxW = minOf(dm.widthPixels - dp(32), if (top) dp(280) else dp(220)).coerceAtLeast(1)
        tv.ellipsize = android.text.TextUtils.TruncateAt.END
        tv.maxLines = if (top) 1 else 3
        tv.setPadding(
            if (top) dp(11) else dp(13),
            if (top) dp(6) else dp(9),
            if (top) dp(11) else dp(13),
            if (top) dp(6) else dp(9),
        )
        tv.setText(text)
        tv.measure(
            View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val w = tv.measuredWidth.coerceIn(minOf(dp(84), maxW), maxW)
        val ht = tv.measuredHeight.coerceAtLeast(if (top) dp(28) else dp(36))

        if (top) {
            // A status pill, not a poster: under the status bar, centred, one line.
            // It covers the app's title area at most, never the list the person reads.
            val barId = svc.resources.getIdentifier("status_bar_height", "dimen", "android")
            val statusBar = if (barId > 0) svc.resources.getDimensionPixelSize(barId) else dp(32)
            val x = ((dm.widthPixels - w) / 2).coerceAtLeast(dp(8))
            val y = statusBar + dp(6)
            bubbleParams?.let {
                it.leftMargin = x
                it.topMargin = y
                it.width = w
                it.height = ht
            }
            tv.visibility = View.VISIBLE
            tv.layoutParams = bubbleParams
            lastChoice = "top w=$w h=$ht"
            typeOut(tv, text, retype)
            return Rect(x, y, x + w, y + ht)
        }
        // Keep the line tucked against the ball: the whole cluster reads as one object.
        val gap = dp(6)
        val edge = dp(8)
        val screenW = dm.widthPixels
        val screenH = minOf(dm.heightPixels, (svc as? TrackerService)?.imeTop()?.takeIf { it > 0 } ?: dm.heightPixels)
        val safeTop = dp(32)
        val ballRect = Rect(ballX, ballY, ballX + ballSize, ballY + ballSize)

        // Candidate places, then a score — not "first that fits". The old rule sent the
        // bubble to a far corner the moment the beside-the-ball box overflowed the screen,
        // and it happily sat on the row above. Covering the ball costs most, then the
        // control, then any other label; among clean boxes, the nearest to the ball wins.
        val spots = ArrayList<Rect>(14)
        fun spot(x: Int, y: Int) = spots.add(Rect(x, y, x + w, y + ht))
        val ballRight = ballX + ballSize
        val midY = ballY + ballSize / 2 - ht / 2
        spot(if (ballOnRight) ballRight + gap else ballX - gap - w, midY)
        spot(if (ballOnRight) ballX - gap - w else ballRight + gap, midY)
        // Beside the ball but flush with its top or bottom: a few pixels of difference
        // often clears a section header the centred box would just clip.
        spot(if (ballOnRight) ballX - gap - w else ballRight + gap, ballY)
        spot(if (ballOnRight) ballX - gap - w else ballRight + gap, ballY + ballSize - ht)
        spot(if (ballOnRight) ballRight - w else ballX, ballY - gap - ht)
        spot(if (ballOnRight) ballRight - w else ballX, ballY + ballSize + gap)
        spot(ballX + ballSize / 2 - w / 2, ballY - gap - ht)
        spot(ballX + ballSize / 2 - w / 2, ballY + ballSize + gap)
        avoid?.let {
            spot(it.left, it.top - gap - ht)
            spot(it.right - w, it.top - gap - ht)
            spot(it.left, it.bottom + gap)
            spot(it.right - w, it.bottom + gap)
            spot(it.left - gap - w, it.centerY() - ht / 2)
            spot(it.right + gap, it.centerY() - ht / 2)
        }

        // Include side gutters and gaps between rows on dense screens.
        for (y in safeTop..(screenH - ht - edge) step dp(24).coerceAtLeast(1)) {
            spot(edge, y)
            spot(screenW - edge - w, y)
        }
        fun overlap(a: Rect, b: Rect): Long {
            val l = maxOf(a.left, b.left)
            val r = minOf(a.right, b.right)
            val t = maxOf(a.top, b.top)
            val btm = minOf(a.bottom, b.bottom)
            return if (l < r && t < btm) (r - l).toLong() * (btm - t) else 0L
        }
        // Hard rule first: if any candidate covers nothing, choose among those, nearest
        // to the ball. Only when every spot covers something does overlap decide.
        fun coverage(r: Rect): Long {
            var c = overlap(r, ballRect) * 400 + (avoid?.let { overlap(r, it) } ?: 0L) * 40
            for (o in obstacles) c += overlap(r, o) * 4
            return c
        }
        fun distance(r: Rect): Long {
            val dx = (r.centerX() - ballRect.centerX()).toLong()
            val dy = (r.centerY() - ballRect.centerY()).toLong()
            return dx * dx + dy * dy
        }
        val clamped = spots.map { r ->
            val x0 = r.left.coerceIn(edge, (screenW - w - edge).coerceAtLeast(edge))
            val y0 = r.top.coerceIn(safeTop, (screenH - ht - edge).coerceAtLeast(safeTop))
            Rect(x0, y0, x0 + w, y0 + ht)
        }
        val usable = clamped.filter { !Rect.intersects(it, ballRect) && (avoid == null || !Rect.intersects(it, avoid)) && it.bottom <= screenH }
        if (usable.isEmpty()) {
            tv.visibility = View.INVISIBLE
            return null
        }
        val clean = usable.filter { coverage(it) == 0L }
        val chosen = if (clean.isNotEmpty()) {
            clean.minByOrNull { distance(it) } ?: clean.first()
        } else {
            // Every spot covers something: least covered wins, then nearest.
            usable.minWithOrNull(
                compareBy<Rect> { coverage(it) }.thenBy { distance(it) },
            ) ?: clamped.first()
        }
        lastChoice = "clean=${clean.size}/${clamped.size} w=$w h=$ht " +
            "ball=$ballX,$ballY avoid=${avoid?.let { "${it.left},${it.top},${it.width()},${it.height()}" }}"
        val x = chosen.left
        val y = chosen.top

        bubbleParams?.let {
            it.leftMargin = x
            it.topMargin = y
            it.width = w
            it.height = ht
        }
        tv.visibility = View.VISIBLE
        tv.layoutParams = bubbleParams

        typeOut(tv, text, retype)
        return chosen
    }

    /** Show [text], typing it out unless it is the same line in a new place. */
    private fun typeOut(tv: TextView, text: String, retype: Boolean) {
        typing?.let { main.removeCallbacks(it) }
        typing = null
        if (!retype && text == lastText) {
            // Same line, new place: move it, do not type it again.
            tv.text = text
            return
        }
        lastText = text
        if (Motion.reduced() || text.length <= 24) {
            // Short instructions are legible immediately. Reduce Motion: no typewriter, the line is simply there.
            tv.text = text
            Motion.appear(tv, dp(4))
            return
        }
        Motion.appear(tv, dp(4))
        tv.text = ""
        val full = text
        var shown = 0
        val step = object : Runnable {
            override fun run() {
                val b = bubble ?: return
                shown = (shown + 2).coerceAtMost(full.length)
                b.text = full.substring(0, shown)
                if (shown < full.length) main.postDelayed(this, 26L)
            }
        }
        typing = step
        main.postDelayed(step, 60L)
    }

    fun clear() {
        typing?.let { main.removeCallbacks(it) }
        typing = null
        bubble?.visibility = View.GONE
        painter?.showPointer(null)
    }

    fun remove() {
        clear()
        val h = host ?: return
        host = null
        painter = null
        bubble = null
        bubbleParams = null
        runCatching { wm.removeView(h) }
    }

    private fun ensure(): FrameLayout? {
        host?.let { return it }
        return try {
            val p = Painter(svc)
            val h = FrameLayout(svc).apply {
                hideFromAccessibility()
                addView(p, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS),
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                fitInsetsTypes = 0
                title = "GuideOverlay"
            }
            wm.addView(h, lp)
            host = h
            painter = p
            h
        } catch (t: Throwable) {
            Log.e(EventSink.TAG, "the guide overlay could not be shown", t)
            null
        }
    }

    private fun View.hideFromAccessibility() {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
        }
    }

    /**
     * Ring and tether. Strokes sit outside the control, so its pixels stay uncovered.
     *
     * Three tones, because two were not enough: a white ring disappears on a white list
     * and a dark halo disappears on a dark player. White + accent + soft shadow reads on
     * either, and the accent carries the meaning when colour contrast is weak. The slow
     * breath makes the ring findable without making colour the only signal.
     */
    /**
     * The pointer. Skydive moves a real cursor instead of drawing a highlight box, and
     * so do we: a white arrow with a dark edge lands on the control, then glides to the
     * next one. It reads as "look here" without covering the screen in colour.
     */
    private inner class Painter(context: Context) : View(context) {
        private var shown = false
        private var tx = 0f
        private var ty = 0f
        private var move: ValueAnimator? = null

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0xC0000000.toInt()
            strokeWidth = 1.4f * density
            strokeJoin = Paint.Join.ROUND
        }
        private val cast = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0x33000000
        }
        private var destinationX = Float.NaN
        private var destinationY = Float.NaN
        fun isPointing(): Boolean = shown

        /** Land on the middle of [r], gliding there from wherever the pointer was. */
        fun showPointer(r: Rect?) {
            if (r == null) {
                move?.cancel()
                shown = false
                invalidate()
                return
            }
            val nx = r.centerX().toFloat()
            val ny = r.centerY().toFloat()
            if (shown && destinationX == nx && destinationY == ny) return
            destinationX = nx
            destinationY = ny
            if (!shown || Motion.reduced()) {
                move?.cancel()
                tx = nx
                ty = ny
                shown = true
                invalidate()
                return
            }
            move?.cancel()
            val fx = tx
            val fy = ty
            move = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (kotlin.math.abs(nx - fx) + kotlin.math.abs(ny - fy) < 90 * density) 95L else 210L
                interpolator = Motion.easeOut
                addUpdateListener { a ->
                    val f = a.animatedFraction
                    tx = fx + (nx - fx) * f
                    ty = fy + (ny - fy) * f
                    invalidate()
                }
            }
            (move as ValueAnimator).start()
        }

        override fun onDetachedFromWindow() {
            move?.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            if (!shown) return
            val r = 9f * density
            // Matte dot: one flat fill, a white rim, a soft shadow — no gloss, no arrow.
            cast.color = 0x2E000000
            canvas.drawCircle(tx + density, ty + density, r + 1.2f * density, cast)
            fill.color = AndeeSkin.ACCENT
            canvas.drawCircle(tx, ty, r, fill)
            edge.color = Color.WHITE
            edge.strokeWidth = 2f * density
            canvas.drawCircle(tx, ty, r, edge)
            fill.color = Color.WHITE
            canvas.drawCircle(tx, ty, 2.4f * density, fill)
        }
    }
}
