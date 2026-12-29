package dev.skydroid

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.*

/**
 * SkyDroid's sound loop. A small procedural texture follows a closed, deforming polar mesh.
 * The texture is shared between the welcome screen and the conversation. No camera,
 * remote image, audio capture or animation library is involved in drawing this view.
 */
class VoiceLoop @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var live = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var amplitude = 0f
        set(value) { field = value.coerceIn(0f, 1f); if (live) invalidate() }

    private val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val aura = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 1f, intArrayOf(0x221a76dc, 0x211268c9, 0x002977d9),
            floatArrayOf(0f, .64f, 1f), Shader.TileMode.CLAMP)
    }
    private val vertices = FloatArray((N + 1) * (M + 1) * 2)
    private var energy = 0f
    private var voice = 0f
    private var clock = 0f
    private var previous = 0L
    private var visible = false

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visible = isVisible
        if (visible) { previous = 0L; invalidate() }
    }

    override fun onDraw(canvas: Canvas) {
        val animate = ValueAnimator.areAnimatorsEnabled()
        val now = SystemClock.uptimeMillis()
        val dt = if (previous == 0L) 0f else (now - previous).coerceIn(0L, 80L) / 1000f
        previous = now
        energy += ((if (live) amplitude else 0f) - energy) * min(1f, dt * 11)
        voice += ((if (live) 1f else 0f) - voice) * min(1f, dt * 6)
        if (animate) clock += dt * (.55f + voice * .83f + energy * 1.65f)
        val t = if (animate) clock else .15f
        val r = min(height * .48f, width * .355f)
        val cx = width * .5f
        val cy = height * .5f
        canvas.save()
        canvas.translate(cx, cy + r * .08f)
        canvas.scale(r * 1.29f, r * 1.04f)
        canvas.drawCircle(0f, 0f, 1f, aura)
        canvas.restore()
        val scale = if (animate) 1f + .04f * voice + .07f * energy else 1f
        for (i in 0..N) {
            val u = i * TAU / N
            val x = cos(u)
            val y = sin(u)
            val burst = if (animate) energy * .06f * sin(5f * u + t * 1.7f) else 0f
            val outer = .878f + .069f * sin(3f * u - t) + .025f * cos(4f * u + t * .64f) +
                .045f * sin(2f * u - t * .54f) + burst
            val inner = .419f + .06f * cos(3f * u - .87f * t + 1.2f) -
                .052f * cos(2f * u + .83f * t) - burst * .67f
            val drift = .044f * sin(2f * u - t + 1f) + .022f * cos(3f * u + .48f * t)
            val curl = .19f * sin(2f * u + t * .65f + 2.45f)
            for (j in 0..M) {
                val v = j.toFloat() / M
                val p = (j * (N + 1) + i) * 2
                val radius = inner + v * (outer - inner)
                val slide = v * (1f - v) * curl + (1f - v) * drift
                vertices[p] = cx + r * scale * 1.1f * (radius * x - slide * y + .062f * (1f - v))
                vertices[p + 1] = cy + r * scale * .95f * (radius * y + slide * x - .055f * (1f - v))
            }
        }
        canvas.drawBitmapMesh(ribbon, N, M, vertices, 0, null, 0, brush)
        if (animate && visible) postInvalidateDelayed(if (live) 24L else 46L)
    }

    companion object {
        private const val N = 168
        private const val M = 14
        private const val TAU = 6.2831853f
        private fun rgb(a: Int, b: Int, q: Float): Int {
            val t = (q.coerceIn(0f, 1f) * 256).toInt()
            fun interpolate(x: Int, y: Int) = ((256 - t) * x + t * y) shr 8
            return Color.rgb(interpolate(Color.red(a), Color.red(b)),
                interpolate(Color.green(a), Color.green(b)), interpolate(Color.blue(a), Color.blue(b)))
        }

        // Silk-like strands, a shaded inner wall and a narrow highlight across the folds.
        private val ribbon by lazy {
            val w = 768
            val h = 176
            val pixels = IntArray(w * h)
            val hues = intArrayOf(0x167af9, 0x0b61d3, 0x063985, 0x1073ea, 0x53b6ff, 0xa8d9ff,
                0x547b9f, 0x305573, 0x217ce9, 0x0650b2, 0x1682fe, 0x69b5ff)
            for (x in 0 until w) {
                val angle = x * TAU / (w - 1)
                val tilt = cos(2 * angle + .4f)
                val light = .55f + .45f * sin(3 * angle + .2f)
                for (y in 0 until h) {
                    val v = y.toFloat() / (h - 1)
                    val k = (x / (w - 1f) * hues.size + (v - .5f) * 2f + .6f * tilt + hues.size)
                    val p = k.toInt()
                    var color = rgb(hues[p % hues.size], hues[(p + 1) % hues.size], k - p)
                    val wave = v + .19f * tilt + .06f * sin(4 * angle + v * 3)
                    val shadow = .39f * (1f - v) * (1f - v) + .17f * max(0f, -tilt) +
                        .16f * cos(2 * angle + 4 * v)
                    color = rgb(color, 0x082651, shadow)
                    val shine = (.24f + light * .55f) * exp(-36f * (wave - .74f).pow(2))
                    val edge = .56f * exp(-105f * v) + .56f * exp(-84f * (1f - v))
                    val thread = .19f * (.5f + .5f * sin(31f * TAU * v + 1.35f * sin(2 * angle)))
                    pixels[y * w + x] = rgb(color, Color.WHITE, shine + edge + thread)
                }
            }
            Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        }
    }
}
