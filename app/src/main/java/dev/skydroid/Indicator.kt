package dev.skydroid

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.view.View
import android.view.animation.DecelerateInterpolator

internal enum class AgentState(val title: String) {
    IDLE(""), LISTENING("Listening"), PREPARING("Connecting"), ACTING("Acting"),
    THINKING("Thinking"), HEARING("Listening"), FINISHING("Finishing"), WAITING("Review"),
    RECORDING("Recording"), DONE("Done"), FOLLOW_UP("Listening"), WAKE("")
}

/** Touch-transparent canvas for the pointer and session controls. */
internal class Indicator(context: Context) : View(context) {
    private val pointer = Pointer(resources.displayMetrics.density)
    var bubble: ControlBubble? = null
    private var xPos = -1f
    private var yPos = 0f
    private var animation: ValueAnimator? = null
    private var pressed = false
    private val release = Runnable { pressed = false; invalidate() }
    private val clear = Runnable { xPos = -1f; invalidate() }

    fun clickAt(x: Float, y: Float) {
        animation?.cancel()
        removeCallbacks(release)
        removeCallbacks(clear)
        pressed = false
        val fromX = if (xPos < 0) width * .82f else xPos
        val fromY = if (xPos < 0) height * .78f else yPos
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedFraction
                xPos = fromX + f * (x - fromX)
                yPos = fromY + f * (y - fromY)
                if (f >= 1f) {
                    pressed = true
                    postDelayed(release, 300)
                    postDelayed(clear, 2200)
                }
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        removeCallbacks(release)
        removeCallbacks(clear)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (xPos >= 0) pointer.draw(canvas, xPos, yPos, pressed, 0f, 1f)
        bubble?.drawHint(canvas, width)
    }
}
