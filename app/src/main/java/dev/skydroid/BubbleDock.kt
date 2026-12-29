package dev.skydroid

/** Save only the user's edge and relative height, never a particular screen's pixel coordinates. */
internal data class BubbleDock(val right: Boolean = true, val heightFraction: Float = 0.84f)

internal data class BubblePoint(val x: Int, val y: Int)

internal class BubbleBounds(
    width: Int, height: Int, val size: Int, gap: Int,
    leftInset: Int, topInset: Int, rightInset: Int, bottomInset: Int,
) {
    private val left = (leftInset + gap).coerceIn(0, (width - size).coerceAtLeast(0))
    private val right = (width - rightInset - gap - size).coerceAtLeast(left)
    private val top = (topInset + gap).coerceIn(0, (height - size).coerceAtLeast(0))
    private val bottom = (height - bottomInset - gap - size).coerceAtLeast(top)
    fun clamp(x: Int, y: Int) = BubblePoint(x.coerceIn(left, right), y.coerceIn(top, bottom))
    fun dock(at: BubblePoint) = BubbleDock(
        at.x >= (left + right) / 2,
        (at.y - top).toFloat().div((bottom - top).coerceAtLeast(1)).coerceIn(0f, 1f),
    )
    fun position(dock: BubbleDock) = clamp(
        if (dock.right) right else left,
        top + kotlin.math.round((bottom - top) * dock.heightFraction).toInt(),
    )

    /** Move clear of a pending gesture. This transient placement is never saved. */
    fun avoiding(at: BubblePoint, x: Float, y: Float, margin: Int): BubblePoint {
        if (x < 0 || y < 0 || x < at.x - margin || x > at.x + size + margin ||
            y < at.y - margin || y > at.y + size + margin) return at
        val away = size + margin * 2
        val nextY = if (at.y + away <= bottom) at.y + away else at.y - away
        if (nextY >= top) return BubblePoint(at.x, nextY)
        return BubblePoint(if (at.x - left < right - at.x) right else left, at.y)
    }
}
