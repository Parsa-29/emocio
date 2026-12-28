package dev.emocio

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build

internal object EmocioStyle {
    const val black = Color.BLACK
    const val ink = Color.BLACK
    val white = 0xfffafafa.toInt()
    val muted = 0xffa4a4aa.toInt()
    val surface = 0xff121213.toInt()
    val edge = 0xff29292b.toInt()
    val accent = 0xffff820c.toInt()

    fun font(context: Context, weight: Int = 450): Typeface {
        val regular = context.resources.getFont(R.font.inter)
        return if (Build.VERSION.SDK_INT >= 28) Typeface.create(regular, weight, false)
        else if (weight >= 600) Typeface.create(regular, Typeface.BOLD) else regular
    }
}
