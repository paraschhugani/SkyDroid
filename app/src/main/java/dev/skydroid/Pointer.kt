package dev.skydroid

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.roundToInt

/** Both states share one silhouette and a hotspot on the rounded tip. */
internal class Pointer(density: Float) {
    private val size = density * 29f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 36f // One dp of contrast outside the black edge on dark screens.
    }

    // Reference shape in a 524 × 524 viewport, with 52-unit radii at the three corners.
    private val body = Path().apply {
        arcTo(1f, 1f, 105f, 105f, 155.5f, 139f, true)
        arcTo(420f, 192f, 524f, 296f, -65.5f, 141.5f, false)
        lineTo(332f, 332f)
        arcTo(192f, 420f, 296f, 524f, 14f, 141.5f, false)
        close()
    }
    private val center = Path().apply {
        moveTo(75f, 75f)
        lineTo(439f, 241f)
        lineTo(311f, 273f)
        cubicTo(292f, 278f, 278f, 292f, 273f, 311f)
        lineTo(241f, 439f)
        close()
    }

    fun draw(canvas: Canvas, x: Float, y: Float, pressed: Boolean, tilt: Float, alpha: Float) {
        val scale = size / 524f * if (pressed) .94f else 1f
        val opacity = (255f * alpha).roundToInt().coerceIn(0, 255)
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(if (x + size * 1.15f > canvas.width) -scale else scale,
            if (y + size * 1.15f > canvas.height) -scale else scale)
        canvas.rotate(tilt)
        canvas.translate(-16f, -16f)
        paint.color = Color.WHITE
        paint.alpha = opacity
        paint.style = Paint.Style.STROKE
        canvas.drawPath(body, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.alpha = opacity
        canvas.drawPath(body, paint)
        if (!pressed) {
            paint.color = Color.WHITE
            paint.alpha = opacity
            canvas.drawPath(center, paint)
        }
        canvas.restore()
    }
}
