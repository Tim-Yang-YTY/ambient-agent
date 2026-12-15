package app.balltracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The look of andee's cards, reduced to the parts a floating hint needs.
 *
 * Tokens are taken verbatim from andee's `Glass` (day palette): white card, a hairline
 * edge, a black film at low alpha for the recessed field, and one saturated blue for
 * the committing action. Motion is andee's: 320 ms rise with a slight overshoot in,
 * 170 ms sink out, durations short enough that nobody waits for them.
 */
internal object AndeeSkin {
    const val CARD = 0xFFFFFFFF.toInt()
    const val HAIRLINE = 0x24000000
    const val PANEL = 0x0A000000
    const val PANEL_EDGE = 0x14000000
    const val WELL = 0x0D000000
    const val WELL_EDGE = 0x1A000000
    const val TITLE = 0xFF0E1116.toInt()
    const val LABEL = 0xFF2B313B.toInt()
    const val SECONDARY = 0xFF5A6270.toInt()
    const val MUTED = 0xFF7D8592.toInt()
    const val ACCENT = 0xFF3B62E0.toInt()
    const val ON_TINT = 0xFFFFFFFF.toInt()

    const val BODY_SP = 12f
    const val TITLE_SP = 13.5f
    const val CAPTION_SP = 11f
    const val RADIUS_DP = 18

    fun dp(context: Context, v: Int): Int =
        (v * context.resources.displayMetrics.density + 0.5f).toInt()

    /** A card: white base, hairline rim, and the light film andee draws on top. */
    fun card(context: Context, radius: Int): Drawable {
        val base = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(CARD)
            cornerRadius = radius.toFloat()
            setStroke(dp(context, 1), HAIRLINE)
        }
        val sheen = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x1FFFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x14000000),
        ).apply { cornerRadius = radius.toFloat() }
        return LayerDrawable(arrayOf(base, sheen))
    }

    /** A grouped surface inside a card: andee's translucent black film. */
    fun panel(context: Context, radius: Int): Drawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(PANEL)
        cornerRadius = radius.toFloat()
        setStroke(dp(context, 1), PANEL_EDGE)
    }

    /** The raised pane that slides between segments. */
    fun thumb(context: Context, radius: Int): Drawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(0xFFFFFFFF.toInt())
        cornerRadius = radius.toFloat()
        setStroke(dp(context, 1), 0x2E000000)
    }

    /** A recessed field. */
    fun well(context: Context, radius: Int): Drawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(WELL)
        cornerRadius = radius.toFloat()
        setStroke(dp(context, 1), WELL_EDGE)
    }

    /** The one loud surface: the action that commits. */
    fun tinted(context: Context, radius: Int): Drawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(ACCENT)
        cornerRadius = radius.toFloat()
    }

    /** andee's entrance: a short rise with a slight overshoot. */
    fun enter(v: View) {
        if (Motion.reduced()) {
            v.alpha = 1f
            v.scaleX = 1f
            v.scaleY = 1f
            v.translationY = 0f
            return
        }
        v.alpha = 0f
        v.scaleX = 0.94f
        v.scaleY = 0.94f
        v.translationY = dp(v.context, 14).toFloat()
        v.animate()
            .alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
            .setDuration(320L)
            .setInterpolator(OvershootInterpolator(0.9f))
            .start()
    }

    /** andee's exit: sink, then hand the view back for removal. Runs once. */
    fun exit(v: View, done: () -> Unit) {
        var ran = false
        val once = Runnable {
            if (ran) return@Runnable
            ran = true
            done()
        }
        if (Motion.reduced()) {
            once.run()
            return
        }
        v.animate()
            .alpha(0f).scaleX(0.96f).scaleY(0.96f)
            .translationY(dp(v.context, 8).toFloat())
            .setDuration(170L)
            .withEndAction(once)
            .start()
        v.postDelayed(once, 400L)
    }

    /**
     * andee's segmented picker: one pane slides between cells instead of each cell
     * blinking its own background. Two or three short options, the current one in
     * TITLE and the others in SECONDARY.
     */
    internal class Segmented(
        context: Context,
        options: List<String>,
        initial: Int,
        private val onPick: (Int) -> Unit,
    ) : android.widget.FrameLayout(context) {
        private val thumb = View(context).apply {
            background = AndeeSkin.thumb(context, dp(context, 16))
        }
        private val cells = ArrayList<TextView>()
        private var index = initial.coerceIn(0, options.lastIndex)

        init {
            background = well(context, dp(context, 18))
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(context, 3), dp(context, 3), dp(context, 3), dp(context, 3))
            }
            options.forEachIndexed { i, label ->
                val cell = TextView(context).apply {
                    text = label
                    textSize = BODY_SP
                    gravity = android.view.Gravity.CENTER
                    setPadding(0, dp(context, 7), 0, dp(context, 7))
                    isClickable = true
                    setOnClickListener { select(i) }
                }
                cells.add(cell)
                row.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            addView(thumb, LayoutParams(1, 1))
            addView(row)
            paint()
            post { place(false) }
        }

        fun select(i: Int, notify: Boolean = true) {
            if (i !in cells.indices) return
            index = i
            paint()
            place(true)
            if (notify) onPick(i)
        }

        private fun paint() {
            cells.forEachIndexed { i, c ->
                c.setTextColor(if (i == index) TITLE else SECONDARY)
                c.setTypeface(c.typeface, if (i == index) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            }
        }

        private fun place(animate: Boolean) {
            val cell = cells.getOrNull(index) ?: return
            if (cell.width == 0) {
                post { place(false) }
                return
            }
            val lp = thumb.layoutParams as LayoutParams
            lp.width = cell.width
            lp.height = cell.height
            thumb.layoutParams = lp
            if (animate && !Motion.reduced()) {
                thumb.animate().translationX(cell.left.toFloat()).translationY(cell.top.toFloat())
                    .setDuration(200L).setInterpolator(Motion.easeOut).start()
            } else {
                thumb.translationX = cell.left.toFloat()
                thumb.translationY = cell.top.toFloat()
            }
        }
    }

    /**
     * A card with a tail on its bottom edge, drawn the way andee draws it: one path
     * for body and tail, then base, film and a rim that follows the union.
     */
    internal class TailCard(context: Context) : LinearLayout(context) {
        var tailX: Int = -1
            set(value) {
                field = value
                silhouette = null
            }

        private val density = resources.displayMetrics.density
        private val radius = dp(context, RADIUS_DP).toFloat()
        private val rimWidth = (density * 0.7f).coerceAtLeast(1f)
        private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CARD }
        private val film = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = HAIRLINE
            strokeWidth = rimWidth
        }
        private var silhouette: Path? = null

        private fun tailLength(): Int = dp(context, 14).coerceAtLeast(12)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            if (tailX >= 0) setMeasuredDimension(measuredWidth, measuredHeight + tailLength())
        }

        override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
            super.onSizeChanged(w, h, oldW, oldH)
            silhouette = null
            if (h > 0) {
                film.shader = LinearGradient(
                    0f, 0f, 0f, h.toFloat(),
                    intArrayOf(0x1FFFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x14000000),
                    floatArrayOf(0f, 0.33f, 0.66f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
        }

        override fun dispatchDraw(canvas: Canvas) {
            val shape = silhouette ?: build().also { silhouette = it }
            canvas.drawPath(shape, base)
            canvas.drawPath(shape, film)
            canvas.drawPath(shape, rim)
            super.dispatchDraw(canvas)
        }

        private fun build(): Path {
            val t = if (tailX >= 0) tailLength() else 0
            val inset = rimWidth / 2f
            val body = Path().apply {
                addRoundRect(
                    inset, inset,
                    width - inset, (height - t) - inset,
                    radius, radius, Path.Direction.CW,
                )
            }
            if (t <= 0) return body
            val half = t * 0.62f
            val tail = Path().apply {
                val baseY = (height - t) - inset - dp(context, 3)
                moveTo(tailX - half, baseY)
                lineTo(tailX + half, baseY)
                lineTo(tailX.toFloat(), height - inset)
                close()
            }
            body.op(tail, Path.Op.UNION)
            return body
        }
    }
}
