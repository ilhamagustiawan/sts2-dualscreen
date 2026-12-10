package dev.sts2ds.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.core.content.ContextCompat
import dev.sts2ds.R

/**
 * The boot cover's and launcher's loading bar: a dark rounded track edged
 * in gold, with a glowing gold segment sweeping across it. Indeterminate
 * until a task reports progress ([setProgress]); then a gold fill eases up
 * to it and the sweep runs over the fill only. [reset] makes it
 * indeterminate again.
 *
 *   ╭──────────────────────────────────────╮
 *   │        ░▒▓████▓▒░                    │  indeterminate: sweeps, repeats
 *   ╰──────────────────────────────────────╯
 *   ╭──────────────────────────────────────╮
 *   │▓▓▓▓▓▓▓▓░▒▓█▓▒░▓▓▓▓▓                  │  progress: fill, sweep over it
 *   ╰──────────────────────────────────────╯
 */
class LoadingBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private companion object {
        const val SWEEP_MS = 1400L
        const val SEGMENT_FRACTION = 0.35f
        const val BORDER_DP = 1.5f
        const val INSET_DP = 2.5f
        const val TRACK_COLOR = 0x8C0E0B09.toInt()
        const val BORDER_ALPHA = 150
        const val FILL_ALPHA = 170
        // Share of the gap to the target closed per frame: eases, never jumps.
        const val EASE = 0.12f
        const val INDETERMINATE = -1f
    }

    private val gold = ContextCompat.getColor(context, R.color.title_gold)
    private val density = resources.displayMetrics.density

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = TRACK_COLOR }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = BORDER_DP * density
        color = gold
        alpha = BORDER_ALPHA
    }
    private val segment = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    private val outer = RectF()
    private val inner = RectF()
    private val clip = Path()
    private val filled = RectF()
    private var phase = 0f
    private var target = INDETERMINATE
    private var shown = 0f

    private val sweep = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = SWEEP_MS
        repeatCount = ValueAnimator.INFINITE
        interpolator = AccelerateDecelerateInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            if (target >= 0f) {
                shown += (target - shown) * EASE
            }
            invalidate()
        }
    }

    /** 0..1 fills the bar; it never moves back. A negative value is ignored. */
    fun setProgress(progress: Float) {
        if (progress < 0f) {
            return
        }
        target = maxOf(target, progress.coerceAtMost(1f))
    }

    /** Back to indeterminate and empty, for the next task. */
    fun reset() {
        target = INDETERMINATE
        shown = 0f
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // Track fills the view; the segment runs inside it, clear of the border.
        val half = border.strokeWidth / 2f
        outer.set(half, half, w - half, h - half)
        val inset = INSET_DP * density
        inner.set(inset, inset, w - inset, h - inset)
        clip.reset()
        clip.addRoundRect(inner, inner.height() / 2f, inner.height() / 2f, Path.Direction.CW)

        // Fades in, glows white-gold at the centre, fades out.
        val segW = inner.width() * SEGMENT_FRACTION
        val clear = Color.argb(0, Color.red(gold), Color.green(gold), Color.blue(gold))
        segment.shader = LinearGradient(
            0f, 0f, segW, 0f,
            intArrayOf(clear, gold, Color.WHITE, gold, clear),
            floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f),
            Shader.TileMode.CLAMP,
        )
        fill.shader = LinearGradient(
            inner.left, 0f, inner.right, 0f,
            Color.argb(FILL_ALPHA, Color.red(gold) / 2, Color.green(gold) / 2, Color.blue(gold) / 2),
            Color.argb(FILL_ALPHA, Color.red(gold), Color.green(gold), Color.blue(gold)),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val radius = outer.height() / 2f
        canvas.drawRoundRect(outer, radius, radius, track)

        // With progress: the fill, and the sweep kept to it.
        canvas.save()
        canvas.clipPath(clip)
        var span = inner.width()
        if (target >= 0f) {
            span = inner.width() * shown
            filled.set(inner.left, inner.top, inner.left + span, inner.bottom)
            canvas.drawRect(filled, fill)
            canvas.clipRect(filled)
        }

        // Starts fully off the left edge, ends fully off the right.
        val segW = inner.width() * SEGMENT_FRACTION
        val x = inner.left - segW + phase * (span + segW)
        canvas.translate(x, 0f)
        canvas.drawRect(0f, inner.top, segW, inner.bottom, segment)
        canvas.restore()

        canvas.drawRoundRect(outer, radius, radius, border)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isShown) {
            sweep.start()
        }
    }

    // The launcher hides the bar between tasks: no frames for an unseen bar.
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isAttachedToWindow) {
            return
        }
        if (!isShown) {
            sweep.cancel()
            return
        }
        if (!sweep.isStarted) {
            sweep.start()
        }
    }

    override fun onDetachedFromWindow() {
        sweep.cancel()
        super.onDetachedFromWindow()
    }
}
