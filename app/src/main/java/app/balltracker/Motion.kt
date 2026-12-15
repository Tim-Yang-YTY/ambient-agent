package app.balltracker

import android.animation.ValueAnimator
import android.view.View
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator

/**
 * One place for timing, easing and the accessibility answer.
 *
 * Apple's `motion.md` asks for motion that is purposeful, brief and cancellable, and
 * `accessibility.md` asks that Reduce Motion drop automatic and repetitive movement —
 * the ball still goes where it must, it just gets there without travelling. When the
 * system animator scale is 0, [reduced] is true and every helper here is instant.
 */
internal object Motion {
    /** False when the person turned animations off (animator scale 0 / Reduce Motion). */
    fun reduced(): Boolean = !ValueAnimator.areAnimatorsEnabled()

    /** Standard entrances: fast out, gentle settle. */
    val easeOut: Interpolator by lazy { PathInterpolator(0.2f, 0f, 0f, 1f) }

    /** Breathing loops: symmetric, no mechanical linearity. */
    val easeInOut: Interpolator by lazy { PathInterpolator(0.4f, 0f, 0.2f, 1f) }

    fun ms(base: Long): Long = if (reduced()) 0L else base

    /** Fade plus a short rise, the entrance used by every floating card. */
    fun appear(view: View, dy: Int) {
        if (reduced()) {
            view.alpha = 1f
            view.translationY = 0f
            return
        }
        view.alpha = 0f
        view.translationY = dy.toFloat()
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(200L)
            .setInterpolator(easeOut)
            .start()
    }
}
