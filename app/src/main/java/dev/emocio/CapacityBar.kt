package dev.emocio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** Bars and labels describe the same free fraction. Hide the bar if capacity is unknown. */
internal class CapacityBar(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var fraction = 0f

    fun bind(free: Long?, total: Long?) {
        if (free == null || total == null || total <= 0) {
            visibility = INVISIBLE
            return
        }
        visibility = VISIBLE
        fraction = (free.toFloat() / total).coerceIn(0f, 1f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val step = width / 28f
        for (i in 0 until 28) {
            paint.color = if (i < (fraction * 28 + .5f).toInt()) EmocioStyle.accent else 0xff38383a.toInt()
            canvas.drawRoundRect(i * step, 0f, (i + .62f) * step, height.toFloat(), 2f, 2f, paint)
        }
    }
}
