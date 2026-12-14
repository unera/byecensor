package ru.uvw.byecensor

import ru.uvw.byecensor.logic.tr

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * A dark sliding switch: a track and a knob that travels from one end to the other.
 *
 * Drawn rather than borrowed from the platform: the stock switch follows the system theme, and on
 * a phone in light mode it arrives white in the middle of a black screen. Two colours, one
 * animation, no dependency on a theme this app does not otherwise use.
 *
 * The knob position is animated through [progress] (0 = off, 1 = on), so a tap and a restored value
 * both run through the same path and nothing snaps.
 */
class Toggle(
    context: Context,
    checked: Boolean = false,
    private val onChange: (Boolean) -> Unit,
) : View(context) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var animation: ValueAnimator? = null

    /** 0 when off, 1 when on: the one number the drawing depends on. */
    private var progress: Float = if (checked) 1f else 0f
    var isChecked: Boolean = checked
        private set

    init {
        knob.color = Color.parseColor("#e8e8e8")
        track.color = if (checked) Color.parseColor("#2a6bd4") else Color.parseColor("#262626")
        isClickable = true
        contentDescription = if (checked) tr("режим vpn включён") else tr("режим vpn выключен")
    }

    /** Programmatic change, without telling the listener: used to undo a refused switch. */
    fun setChecked(checked: Boolean) {
        if (checked == isChecked) return
        isChecked = checked
        animateTo(if (checked) 1f else 0f)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 68 × 36 dp: a switch is a thing pressed with a thumb, not a decoration beside the text
        setMeasuredDimension(dp(68), dp(36))
    }

    override fun onDraw(canvas: Canvas) {
        val height = height.toFloat()
        val radius = height / 2f
        // the track fades from dark grey to the accent as the knob travels, so the state reads
        // even at a glance and in either direction
        track.color = blend(
            Color.parseColor("#262626"), Color.parseColor("#2a6bd4"), progress,
        )
        rect.set(0f, 0f, width.toFloat(), height)
        canvas.drawRoundRect(rect, radius, radius, track)

        val padding = dp(4).toFloat()
        val knobRadius = radius - padding
        val from = radius
        val to = width - radius
        canvas.drawCircle(from + (to - from) * progress, radius, knobRadius, knob)
    }

    override fun performClick(): Boolean {
        super.performClick()
        isChecked = !isChecked
        contentDescription = if (isChecked) tr("режим vpn включён") else tr("режим vpn выключен")
        animateTo(if (isChecked) 1f else 0f)
        onChange(isChecked)
        return true
    }

    private fun animateTo(target: Float) {
        animation?.cancel()
        animation = ValueAnimator.ofFloat(progress, target).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun blend(from: Int, to: Int, ratio: Float): Int {
        val inverse = 1f - ratio
        return Color.rgb(
            (Color.red(from) * inverse + Color.red(to) * ratio).toInt(),
            (Color.green(from) * inverse + Color.green(to) * ratio).toInt(),
            (Color.blue(from) * inverse + Color.blue(to) * ratio).toInt(),
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
