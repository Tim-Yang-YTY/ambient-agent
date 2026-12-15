package app.balltracker

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import net.kuafuai.andee.ui.ball.Action
import net.kuafuai.andee.ui.ball.EmotionBallTextureView
import net.kuafuai.andee.ui.ball.Mood

/**
 * The ball, and nothing around it: one small window over whatever the person is doing,
 * holding Andee's OpenGL sphere. No toolbar, no card, no subtitle.
 *
 * What the person can do to it, which is the whole interface:
 * - **drag** it anywhere; on release it settles against the nearer side edge;
 * - **tap** it once: it nods, and the stream gets a `ball.tap` (「我在」);
 * - **double-tap**: pause or resume following;
 * - **long-press**: open the app's one screen.
 *
 * The window is a square and the ball is a circle, so a touch in a corner is not the
 * ball's: [BallFrame.onTouchEvent] answers `false` for it. (A touch the window has
 * already taken cannot be handed to the app underneath on this platform, so those four
 * corners are the one place the ball can hide something small; the square is kept tight
 * around the sphere for that reason.)
 *
 * Main thread for everything except the GL work, which is the sphere's own.
 */
internal class BallOverlay(
    private val context: Context,
    private val onTap: () -> Unit,
    private val onDoubleTap: () -> Unit,
    private val onLongPress: () -> Unit,
) {
    companion object {
        private const val TAG = "BallTracker"
        private const val SIDE_DP = 76
        private const val EDGE_DP = 6
        private const val BALL_SCALE = 0.94f
        private const val VOICE_SCALE = 1.6f
        private const val DOUBLE_TAP_MS = 320L
        private const val SNAP_MS = 200L

        /**
         * Out of the accessibility tree, so the tracker never reads its own ball back as
         * part of the screen. `NO_HIDE_DESCENDANTS` alone is undone by the service's own
         * `flagIncludeNotImportantViews`; the data-sensitive flag (API 34) is the one that
         * holds. Same two flags Andee sets on every overlay it owns, for the same reason.
         */
        private fun View.hideFromAccessibility() {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
            }
        }
    }

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())

    private var frame: BallFrame? = null
    private var params: WindowManager.LayoutParams? = null
    private var ball: EmotionBallTextureView? = null
    private var slide: ValueAnimator? = null

    private val calm = Runnable { ball?.setMood(Mood.CALM) }

    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()
    private fun side(): Int = dp(SIDE_DP)
    private fun width(): Int = context.resources.displayMetrics.widthPixels
    private fun height(): Int = context.resources.displayMetrics.heightPixels

    /**
     * Adds the window. False, and nothing on screen, if the service context cannot add one.
     *
     * The window is an accessibility overlay, not an app overlay. Settings, banking and
     * payment apps carry `HIDE_NON_SYSTEM_OVERLAY_WINDOWS`, which makes the system hide
     * `TYPE_APPLICATION_OVERLAY` windows on their screens — exactly where guidance is
     * needed. An accessibility overlay is trusted and stays. It also costs no extra
     * grant, and it disappears with the service, like the ring.
     */
    fun show(): Boolean {
        if (frame != null) return true
        val s = side()
        val area = BallFrame(context)
        val b = EmotionBallTextureView(context).apply {
            scaleX = BALL_SCALE
            scaleY = BALL_SCALE
        }
        ball = b
        area.addView(
            b,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        val p = WindowManager.LayoutParams(
            s,
            s,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = width() - s - dp(EDGE_DP)
            y = (height() * 0.36f).toInt()
            title = "TrailBall"
            // The window fits no system-bar inset (API 30+): its place is in display pixels.
            fitInsetsTypes = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            }
        }
        frame = area
        params = p
        return try {
            area.hideFromAccessibility()
            wm.addView(area, p)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "the ball window could not be shown", t)
            frame = null
            params = null
            false
        }
    }

    fun remove() {
        slide?.cancel()
        slide = null
        main.removeCallbacks(calm)
        val f = frame ?: return
        frame = null
        params = null
        runCatching { wm.removeView(f) }
    }

    /** A tap somewhere on the screen: the ball nods, once. */
    fun ack() {
        ball?.trigger(Action.NOD)
    }

    /** Side of the ball's window, in pixels. */
    fun sidePx(): Int = side()

    /** The window's top-left, in screen pixels. */
    fun position(): Pair<Int, Int> {
        val p = params ?: return 0 to 0
        return p.x to p.y
    }

    /**
     * Along the edge to the target's height, then inward: the ball travels around the
     * content instead of across it, so it never lands on something in the middle of the
     * screen on its way. Two short slides, no bounce.
     */
    fun moveTo(tx: Int, ty: Int) {
        val p = params ?: return
        slide?.cancel()
        val x0 = p.x
        val y0 = p.y
        val toX = clampX(tx)
        val toY = clampY(ty)
        if (Motion.reduced()) {
            // Reduce Motion: the ball still arrives, it just does not travel.
            p.x = toX
            p.y = toY
            update()
            return
        }
        val down = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180L
            interpolator = Motion.easeOut
            addUpdateListener { a ->
                val pp = params ?: return@addUpdateListener
                pp.y = (y0 + (toY - y0) * a.animatedFraction).toInt()
                update()
            }
        }
        down.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                val across = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 180L
                    interpolator = Motion.easeOut
                    addUpdateListener { a ->
                        val pp = params ?: return@addUpdateListener
                        pp.x = (x0 + (toX - x0) * a.animatedFraction).toInt()
                        update()
                    }
                }
                slide = across
                across.start()
            }
        })
        slide = down
        down.start()
    }

    /** Back to the resting place: the right edge, about a third down. */
    fun dock() {
        moveTo(width() - side() - dp(EDGE_DP), (height() * 0.36f).toInt())
    }

    // ---- open / voice: the ball is also the app's door and the chat's header ----

    /**
     * The app was launched: the ball comes up from where the icon was pressed and
     * settles at the edge. One gesture per launch, not a loop — and instant under
     * Reduce Motion.
     */
    fun popFromApp() {
        val p = params ?: return
        val f = frame ?: return
        slide?.cancel()
        val s = side()
        val dockX = width() - s - dp(EDGE_DP)
        val dockY = (height() * 0.36f).toInt()
        if (Motion.reduced()) {
            p.x = clampX(dockX)
            p.y = clampY(dockY)
            ball?.scaleX = 1f
            ball?.scaleY = 1f
            f.alpha = 1f
            update()
            return
        }
        p.x = clampX((width() - s) / 2)
        p.y = clampY(height() - s - dp(72))
        runCatching { wm.updateViewLayout(f, p) }
        ball?.apply { scaleX = 0.55f; scaleY = 0.55f }
        f.alpha = 0f
        f.animate().alpha(1f).setDuration(140L).start()
        ball?.animate()?.scaleX(1f)?.scaleY(1f)
            ?.setDuration(360L)?.setInterpolator(Motion.easeOut)?.start()
        slideWindow(dockX, dockY, 380L, PathInterpolator(0.16f, 1f, 0.3f, 1f))
    }

    /**
     * Long-press: leave the edge, stand at the top centre and grow — the header of the
     * chat that is about to open, the way Andee's card grows out of its ball.
     */
    fun morphToVoice() {
        val p = params ?: return
        val s = side()
        val tx = (width() - s) / 2
        val ty = dp(72)
        if (Motion.reduced()) {
            p.x = clampX(tx)
            p.y = clampY(ty)
            ball?.scaleX = VOICE_SCALE
            ball?.scaleY = VOICE_SCALE
            update()
            return
        }
        slideWindow(tx, ty, 280L, PathInterpolator(0.16f, 1f, 0.3f, 1f))
        ball?.animate()?.scaleX(VOICE_SCALE)?.scaleY(VOICE_SCALE)
            ?.setDuration(280L)?.setInterpolator(Motion.easeOut)?.start()
    }

    /** The chat closed without a request: go back to the edge. */
    fun morphBack() {
        val p = params ?: return
        val tx = width() - side() - dp(EDGE_DP)
        val ty = (height() * 0.36f).toInt()
        if (Motion.reduced()) {
            p.x = clampX(tx)
            p.y = clampY(ty)
            ball?.scaleX = 1f
            ball?.scaleY = 1f
            update()
            return
        }
        slideWindow(tx, ty, 190L, PathInterpolator(0.4f, 0f, 1f, 1f))
        ball?.animate()?.scaleX(1f)?.scaleY(1f)
            ?.setDuration(190L)?.setInterpolator(Motion.easeOut)?.start()
    }

    /** Bottom of the enlarged ball on screen; the chat sits under it. */
    fun visualBottom(): Int {
        val p = params ?: return 0
        val sc = ball?.scaleX ?: 1f
        return (p.y + side() / 2f + side() * sc / 2f).toInt()
    }

    private fun slideWindow(tx: Int, ty: Int, ms: Long, interp: Interpolator) {
        val p = params ?: return
        val x0 = p.x
        val y0 = p.y
        val toX = clampX(tx)
        val toY = clampY(ty)
        slide?.cancel()
        slide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = interp
            addUpdateListener { a ->
                val pp = params ?: return@addUpdateListener
                pp.x = (x0 + (toX - x0) * a.animatedFraction).toInt()
                pp.y = (y0 + (toY - y0) * a.animatedFraction).toInt()
                update()
            }
        }
        (slide as ValueAnimator).start()
    }

    /** Wears a mood for a moment, then goes back to calm. */
    fun mood(m: Mood, holdMs: Long = 2500L) {
        ball?.setMood(m)
        main.removeCallbacks(calm)
        if (holdMs > 0L) main.postDelayed(calm, holdMs)
    }

    /** Paused: there, but clearly not attending. */
    fun setPaused(paused: Boolean) {
        val f = frame ?: return
        val a = if (paused) 0.45f else 1f
        if (Motion.reduced()) {
            f.alpha = a
        } else {
            f.animate().alpha(a).setDuration(160L).setInterpolator(Motion.easeOut).start()
        }
    }

    /** After a rotation or a fold: the ball may now be off the display. Put it back inside. */
    fun keepOnScreen(newConfig: Configuration?) {
        val f = frame ?: return
        val p = params ?: return
        p.x = clampX(p.x)
        p.y = clampY(p.y)
        runCatching { wm.updateViewLayout(f, p) }
    }

    private fun clampX(x: Int): Int = x.coerceIn(-dp(12), width() - side() + dp(12))
    private fun clampY(y: Int): Int = y.coerceIn(0, (height() - side()).coerceAtLeast(0))

    private fun update() {
        val f = frame ?: return
        val p = params ?: return
        runCatching { wm.updateViewLayout(f, p) }
    }

    /** To the nearer side edge, in one short slide. */
    private fun snap() {
        val p = params ?: return
        val mid = (width() - side()) / 2
        val target = if (p.x >= mid) width() - side() - dp(EDGE_DP) else dp(EDGE_DP)
        slide?.cancel()
        if (Motion.reduced()) {
            p.x = target
            update()
            return
        }
        slide = ValueAnimator.ofInt(p.x, target).apply {
            duration = SNAP_MS
            interpolator = Motion.easeOut
            addUpdateListener { a ->
                val pp = params ?: return@addUpdateListener
                pp.x = a.animatedValue as Int
                update()
            }
            start()
        }
    }

    private fun tapped() {
        val now = SystemClock.uptimeMillis()
        if (now - lastTapAt <= DOUBLE_TAP_MS) {
            lastTapAt = 0L
            frame?.removeCallbacks(singleTap)
            onDoubleTap()
        } else {
            lastTapAt = now
            frame?.postDelayed(singleTap, DOUBLE_TAP_MS)
        }
    }

    private var lastTapAt = 0L
    private val singleTap = Runnable { onTap() }

    private var downRawX = 0f
    private var downRawY = 0f
    private var fromX = 0
    private var fromY = 0
    private var tracking = false
    private var moved = false
    private var longPressed = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val longPress = Runnable {
        longPressed = true
        onLongPress()
    }

    private fun onBall(x: Float, y: Float): Boolean {
        val r = side() / 2f
        val dx = x - r
        val dy = y - r
        return dx * dx + dy * dy <= r * r * 0.96f * 0.96f
    }

    private inner class BallFrame(context: Context) : FrameLayout(context) {
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val p = params ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!onBall(e.x, e.y)) return false
                    slide?.cancel()
                    removeCallbacks(longPress)
                    downRawX = e.rawX
                    downRawY = e.rawY
                    fromX = p.x
                    fromY = p.y
                    tracking = true
                    moved = false
                    longPressed = false
                    // Caught mid-slide: from here it is wherever the finger says.
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!tracking) return false
                    val dx = e.rawX - downRawX
                    val dy = e.rawY - downRawY
                    if (!moved && dx * dx + dy * dy > slop * slop) {
                        moved = true
                        removeCallbacks(longPress)
                    }
                    if (moved) {
                        p.x = clampX((fromX + dx).toInt())
                        p.y = clampY((fromY + dy).toInt())
                        update()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!tracking) return false
                    removeCallbacks(longPress)
                    tracking = false
                    if (moved) {
                        snap()
                    } else if (!longPressed) {
                        tapped()
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPress)
                    tracking = false
                    return true
                }
            }
            return true
        }
    }
}
