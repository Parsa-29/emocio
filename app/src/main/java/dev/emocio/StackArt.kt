package dev.emocio

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import kotlin.math.min

/** Resolution-independent terminal stack drawn in a 340 by 260 viewport. */
class StackArt(context: Context) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val layer = Path().apply {
        moveTo(-80f, -6f)
        lineTo(-10f, -43f)
        quadTo(0f, -48f, 10f, -43f)
        lineTo(80f, -6f)
        quadTo(91f, 0f, 80f, 6f)
        lineTo(10f, 43f)
        quadTo(0f, 48f, -10f, 43f)
        lineTo(-80f, 6f)
        quadTo(-91f, 0f, -80f, -6f)
        close()
    }
    private val glow = RadialGradient(0f, 0f, 140f, 0x3438F3C3, 0x0038F3C3, Shader.TileMode.CLAMP)
    private val lid = LinearGradient(-45f, -42f, 22f, 44f, 0xFFACFFE0.toInt(), 0xFF39D7B5.toInt(), Shader.TileMode.CLAMP)
    private val panel = LinearGradient(-60f, -21f, 46f, 40f, 0xFF214E51.toInt(), 0xFF122937.toInt(), Shader.TileMode.CLAMP)
    private val prompt = Path().apply {
        moveTo(-22f, -8f)
        lineTo(-2f, 3f)
        lineTo(-22f, 14f)
        moveTo(-3f, 15f)
        lineTo(20f, 3f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = min(width / 340f, height / 250f)
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale, scale)
        p.style = Paint.Style.FILL
        p.shader = glow
        canvas.drawCircle(0f, 0f, 141f, p)
        p.shader = null
        for (x in -12..12) for (y in -8..8) {
            p.color = 0x004FD8CB or ((65 - (x * x + y * y) / 2).coerceAtLeast(0) shl 24)
            canvas.drawCircle(x * 14f, y * 14f, .95f, p)
        }
        for (sign in listOf(-1f, 1f)) {
            canvas.save()
            canvas.scale(sign, 1f)
            p.strokeWidth = 1f
            for (i in 0..2) {
                val y = i * 31f - 37f
                val end = y + (i - 1) * 28f
                p.color = 0x775AF4D3
                canvas.drawLine(62f, y, 104f, y, p)
                canvas.drawLine(104f, y, 134f, end, p)
                canvas.drawLine(134f, end, 149f, end, p)
                p.color = 0xFF74E6D2.toInt()
                canvas.drawCircle(149f, end, 2.3f, p)
            }
            canvas.restore()
        }
        for (level in 2 downTo 0) {
            canvas.save()
            canvas.translate(0f, -43f + level * 37f)
            p.color = if (level == 0) 0xFF17897E.toInt() else 0xFF0D1D29.toInt()
            for (i in 1..14) {
                canvas.translate(0f, 1f)
                canvas.drawPath(layer, p)
            }
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.5f
            p.color = if (level == 0) 0xFF3FDABC.toInt() else 0xFF296C6A.toInt()
            canvas.drawPath(layer, p)
            canvas.translate(0f, -14f)
            p.style = Paint.Style.FILL
            p.shader = if (level == 0) lid else panel
            canvas.drawPath(layer, p)
            p.shader = null
            p.style = Paint.Style.STROKE
            p.color = if (level == 0) 0xFFB9FFEC.toInt() else 0xFF56C2AC.toInt()
            canvas.drawPath(layer, p)
            if (level == 0) {
                p.color = 0xFF0F3639.toInt()
                p.strokeWidth = 6f
                canvas.drawPath(prompt, p)
            }
            p.style = Paint.Style.FILL
            p.color = 0xFFB2FFE5.toInt()
            for (i in 0..2) canvas.drawCircle(48f + i * 7f, 30f - i * 3.7f, 1.7f, p)
            canvas.restore()
        }
    }
}
