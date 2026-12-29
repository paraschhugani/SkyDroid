package dev.skydroid

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.*
import android.view.animation.DecelerateInterpolator
import kotlin.math.*

/** The entire touch target is the blue disc. Only the short-lived hint uses the passive canvas. */
internal class ControlBubble(
    context: Context,
    private val move: (BubblePoint) -> Unit,
    private val redrawHint: () -> Unit,
    private val outside: () -> Unit = {},
    private val shortcut: () -> Unit = {},
    private val ignoreTouch: () -> Boolean = { false },
) : View(context) {
    private val density = resources.displayMetrics.density
    private fun px(dp: Float) = dp * density
    val diameter = px(56f).roundToInt()
    private val saved = context.getSharedPreferences("skydroid_bubble", Context.MODE_PRIVATE)
    private var dock = BubbleDock().let { initial ->
        BubbleDock(saved.getBoolean("right", initial.right), saved.getFloat("height", initial.heightFraction))
    }
    private lateinit var limits: BubbleBounds
    private var at = BubblePoint(0, 0)
    private var live = false
    private var listeningSeen = false
    private var strings = context
    var state = AgentState.IDLE
        private set
    private var title = ""
    private var hint = ""
    private var hintUntil = 0L
    private var lastHint = 0L
    private val hideHint = Runnable { redrawHint() }
    private var slide: ValueAnimator? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var origin = at
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var cancelled = false
    private var held = false
    private val hold = Runnable {
        if (isPressed && !dragging && !cancelled) held = performLongClick()
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val font = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, 650, false)
        textSize = px(14f)
        color = 0xff10253f.toInt()
    }
    private val caption = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = px(11.5f)
        typeface = Typeface.create(Typeface.SANS_SERIF, 500, false)
        color = 0xff52677e.toInt()
    }
    private val surface = RadialGradient(-8f, -15f, 42f, intArrayOf(
        0xff61c3ff.toInt(), 0xff1078f5.toInt(), 0xff0753cd.toInt(), 0xff063b97.toInt()
    ), floatArrayOf(0f,.45f,.78f,1f), Shader.TileMode.CLAMP)
    private val edge = LinearGradient(-16f,-22f,14f,25f,0xffffffff.toInt(),0xff8fc4ff.toInt(), Shader.TileMode.CLAMP)
    private val tick = Path().apply { moveTo(-9f,0f); lineTo(-3f,6f); lineTo(9f,-7f) }
    private val hintRect = RectF()
    private val loc = IntArray(2)
    private var level = 0f
    var target = 0f

    fun begin(skydroid: Boolean, localized: Context, width: Int, height: Int) {
        live = skydroid
        listeningSeen = false
        strings = localized
        state = AgentState.IDLE
        title = ""
        hint = if (live) localized.getString(R.string.skydroid_bubble_stop) else ""
        lastHint = 0L
        hintUntil = 0L
        level = 0f
        target = 0f
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = if (live) localized.getString(R.string.btn_stop_session) else "SkyDroid"
        resize(width, height)
    }

    fun resize(width: Int, height: Int, imeBottom: Int = 0) {
        slide?.cancel()
        val insets = context.getSystemService(WindowManager::class.java)
            .maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        limits = BubbleBounds(width, height, diameter, px(8f).roundToInt(),
            insets.left, insets.top, insets.right, max(insets.bottom, imeBottom))
        place(limits.position(dock))
    }

    private fun place(point: BubblePoint) {
        at = point
        move(point)
        if (hintUntil > 0) redrawHint()
    }

    fun avoid(x: Float, y: Float) {
        if (dragging) return
        val next = limits.avoiding(at, x, y, px(16f).roundToInt())
        if (next != at) {
            slide?.cancel()
            dismissHint()
            place(next)
        }
    }

    private fun settle(save: Boolean) {
        if (save) {
            dock = limits.dock(at)
            saved.edit().putBoolean("right", dock.right).putFloat("height", dock.heightFraction).apply()
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        val end = limits.position(dock)
        val start = at
        if (!ValueAnimator.areAnimatorsEnabled() || start == end) return place(end)
        slide = ValueAnimator.ofFloat(0f,1f).apply {
            duration = 190
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                val f = it.animatedFraction
                place(BubblePoint((start.x + (end.x-start.x)*f).roundToInt(),
                    (start.y + (end.y-start.y)*f).roundToInt()))
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        slide?.cancel()
        removeCallbacks(hold)
        removeCallbacks(hideHint)
        isPressed = false
        dragging = false
        super.onDetachedFromWindow()
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> { outside(); return false }
            MotionEvent.ACTION_DOWN -> {
                if (ignoreTouch()) return false
                slide?.cancel()
                origin = at
                downX = e.rawX; downY = e.rawY
                dragging = false; cancelled = false; held = false
                isPressed = true
                invalidate()
                if (isLongClickable) postDelayed(hold, 950)
            }
            MotionEvent.ACTION_POINTER_DOWN -> { cancelled = true; removeCallbacks(hold) }
            MotionEvent.ACTION_MOVE -> if (!held && !cancelled) {
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (!dragging && hypot(dx,dy) > slop) {
                    dragging = true
                    removeCallbacks(hold)
                    dismissHint()
                }
                if (dragging) {
                    val x = if (live) origin.x + dx.roundToInt() else origin.x
                    place(limits.clamp(x, origin.y + dy.roundToInt()))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                isPressed = false
                invalidate()
                val cancel = cancelled || e.actionMasked == MotionEvent.ACTION_CANCEL
                val swipe = !live && downX - e.rawX > max(px(34f), abs(e.rawY - downY)*1.4f)
                when {
                    cancel -> if (dragging) settle(false)
                    held -> Unit
                    swipe -> { settle(false); shortcut() }
                    dragging -> {
                        val x = if (live) origin.x + (e.rawX - downX).roundToInt() else origin.x
                        place(limits.clamp(x, origin.y + (e.rawY - downY).roundToInt()))
                        settle(true)
                    }
                    else -> performClick()
                }
                dragging = false
            }
        }
        return true
    }

    fun show(next: AgentState, detail: String?) {
        val now = SystemClock.uptimeMillis()
        val previous = title
        val firstListening = !listeningSeen && next == AgentState.LISTENING
        if (firstListening) listeningSeen = true
        state = next
        val label = next.title
        title = if (!live && !detail.isNullOrBlank() && next == AgentState.ACTING) "$label · $detail" else label
        stateDescription = title
        invalidate()
        if (title.isEmpty()) { dismissHint(); return }
        if (dragging || title == previous) return
        // Avoid flashing explanatory text on every speech or cursor event.
        if (firstListening || lastHint == 0L || now - lastHint > 6000 || next == AgentState.WAITING) {
            lastHint = now
            hintUntil = now + if (firstListening || previous.isEmpty()) 3200 else 1850
            removeCallbacks(hideHint)
            postDelayed(hideHint, (hintUntil - now - 180).coerceAtLeast(0))
        }
        redrawHint()
    }

    private fun dismissHint() {
        hintUntil = 0L
        removeCallbacks(hideHint)
        redrawHint()
    }

    fun drawHint(canvas: Canvas, screenWidth: Int) {
        if (hintUntil == 0L || !isShown || dragging) return
        val leftMs = hintUntil - SystemClock.uptimeMillis()
        if (leftMs <= 0) { hintUntil = 0L; return }
        getLocationOnScreen(loc)
        val onRight = loc[0]+width/2 >= screenWidth/2
        val anchor = if (onRight) loc[0] - px(5f) else loc[0]+width + px(5f)
        val available = (if (onRight) anchor else screenWidth-anchor) - px(8f)
        if (available < px(82f)) return
        val label = TextUtils.ellipsize(title,font,available-px(28f),TextUtils.TruncateAt.END).toString()
        val w = (max(font.measureText(label),caption.measureText(hint))+px(28f)).coerceAtMost(available)
        val h = px(if (live) 49f else 36f)
        val x = if (onRight) anchor-w else anchor
        val y = loc[1]+height/2f-h/2
        val opacity = (leftMs/180f).coerceIn(0f,1f)
        val save = canvas.saveLayerAlpha(x-px(10f), y-px(8f), x+w+px(10f), y+h+px(12f), (opacity*255).toInt())
        hintRect.set(x,y,x+w,y+h)
        paint.color = 0xfff5f9ff.toInt()
        paint.setShadowLayer(px(6f),0f,px(2f),0x39112d50)
        canvas.drawRoundRect(hintRect,px(15f),px(15f),paint)
        paint.clearShadowLayer()
        stroke.strokeWidth = px(.85f)
        stroke.color = 0xffc8ddf3.toInt()
        canvas.drawRoundRect(hintRect,px(15f),px(15f),stroke)
        font.textAlign = Paint.Align.CENTER
        caption.textAlign = Paint.Align.CENTER
        canvas.drawText(label,x+w/2,y+px(if (live) 20f else 23f),font)
        if (live) canvas.drawText(hint,x+w/2,y+px(36f),caption)
        canvas.restoreToCount(save)
        if (leftMs <= 180) postOnAnimation { redrawHint() }
    }

    override fun onDraw(canvas: Canvas) {
        val motion = ValueAnimator.areAnimatorsEnabled()
        val time = if (motion) SystemClock.uptimeMillis()/1000.0 else 0.0
        canvas.save()
        canvas.translate(width/2f,height/2f)
        val scale = density * if (isPressed && !dragging) .91f else 1f
        canvas.scale(scale,scale)
        paint.shader = edge
        canvas.drawCircle(0f,0f,25f,paint)
        paint.shader = surface
        canvas.drawCircle(0f,0f,23.4f,paint)
        paint.shader = null
        stroke.strokeWidth = 1.05f
        stroke.color = 0x70eaf7ff
        canvas.drawCircle(0f,0f,20.3f,stroke)
        paint.color = Color.WHITE
        stroke.color = Color.WHITE
        stroke.strokeWidth = 2.7f
        level += (target - level)*.25f
        when (state) {
            AgentState.LISTENING, AgentState.HEARING, AgentState.FOLLOW_UP, AgentState.ACTING -> {
                for (i in -2..2) {
                    val phase = (1 + sin(time*5.4 + i*1.4).toFloat()) / 2
                    val bar = (10f-abs(i)*3.7f) * (.74f+.36f*phase+.3f*level)
                    val x = i*5f
                    canvas.drawRoundRect(x-1.65f,-bar,x+1.65f,bar,1.65f,1.65f,paint)
                }
            }
            AgentState.THINKING, AgentState.PREPARING, AgentState.FINISHING -> {
                for (i in -1..1) {
                    val pulse = sin(time*5-i*1.6).toFloat()
                    canvas.drawCircle(i*8f,-pulse*2f,2.75f+.5f*pulse,paint)
                }
            }
            AgentState.DONE -> canvas.drawPath(tick,stroke)
            AgentState.WAITING -> {
                canvas.drawLine(0f,-8f,0f,2f,stroke)
                canvas.drawCircle(0f,8f,1.8f,paint)
            }
            AgentState.IDLE, AgentState.WAKE -> for (i in listOf(-4f,4f))
                canvas.drawRoundRect(i-2f,-7f,i+2f,7f,2f,2f,paint)
            AgentState.RECORDING -> canvas.drawCircle(0f,0f,7f,paint)
        }
        if (live) {
            // SkyDroid's satellite doubles as the stop symbol. One tap anywhere ends the call.
            paint.color = Color.WHITE
            canvas.drawCircle(17.5f,-17.5f,10f,paint)
            paint.color = 0xff142f50.toInt()
            canvas.drawCircle(17.5f,-17.5f,8.4f,paint)
            paint.color = Color.WHITE
            canvas.drawRoundRect(14.1f,-20.9f,20.9f,-14.1f,1.15f,1.15f,paint)
        }
        canvas.restore()
        if (motion && isShown && state in ANIMATED) postInvalidateDelayed(40)
    }

    private companion object {
        val ANIMATED = setOf(AgentState.LISTENING,AgentState.FOLLOW_UP,AgentState.HEARING,AgentState.ACTING,
            AgentState.PREPARING,AgentState.FINISHING,AgentState.THINKING)
    }
}
