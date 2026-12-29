package dev.emocio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.math.roundToInt

internal fun thermalColor(status: Int?): Int = when (status) {
    0 -> 0xff56d9a8.toInt()
    1 -> 0xffffce66.toInt()
    2 -> EmocioStyle.accent
    in 3..6 -> 0xffff8579.toInt()
    else -> EmocioStyle.muted
}

internal class PerformanceHistory(
    private val root: LinearLayout, private var minutes: Int, private val select: (Int) -> Unit
) {
    private val context = root.context
    private val locale = context.resources.configuration.locales[0]
    private val Int.dp get() = (this * context.resources.displayMetrics.density).roundToInt()
    private val tabs = mutableMapOf<Int, Button>()
    private val cards = mutableListOf<Metric>()
    private var records: List<Reading> = emptyList()
    private val summary: TextView
    private val agents: TextView
    private val heat: TextView
    private var loaded = false

    private fun surface(fill: Int) = GradientDrawable().apply {
        cornerRadius = 12.dp.toFloat()
        setColor(fill)
    }

    private fun LinearLayout.group(horizontal: Boolean = false) = LinearLayout(context).also {
        it.orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        addView(it, LayoutParams(-1, -2).apply { topMargin = 12.dp })
    }

    private fun LinearLayout.line(title: String, size: Int, bright: Boolean = false) = TextView(context).also {
        it.text = title
        it.textSize = size.toFloat()
        it.typeface = EmocioStyle.font(context, if (bright) 620 else 450)
        it.setTextColor(if (bright) EmocioStyle.white else EmocioStyle.muted)
        addView(it, LayoutParams(-1, -2).apply { topMargin = 4.dp })
    }

    private fun temperature(value: Double) = context.getString(R.string.check_temperature, value / 10)
    private fun percent(value: Double) = context.getString(R.string.perf_percent, value.roundToInt())
    private fun time(ms: Long) = SimpleDateFormat("HH:mm", locale).format(Date(ms))

    init {
        root.line(context.getString(R.string.perf_title), 24, true)
        val range = root.group(true)
        for ((duration, title) in listOf(60 to R.string.perf_hour, 1440 to R.string.perf_day,
            10080 to R.string.perf_week)) {
            val button = Button(context).apply {
                setText(title)
                isAllCaps = false
                minWidth = 0
                minHeight = 48.dp
                textSize = 14f
                typeface = EmocioStyle.font(context, 600)
                setPadding(0, 4.dp, 0, 4.dp)
                setOnClickListener {
                    minutes = duration
                    select(duration)
                    paintTabs()
                    if (loaded) draw()
                }
            }
            tabs[duration] = button
            range.addView(button, LayoutParams(0, -2, 1f).apply { if (duration != 60) marginStart = 6.dp })
        }
        paintTabs()
        summary = root.line(context.getString(R.string.perf_wait), 13)
        heat = root.line("", 13)
        cards.add(Metric(R.string.perf_temperature, Reading::temperature, ::temperature))
        cards.add(Metric(R.string.perf_battery, Reading::level, ::percent))
        cards.add(Metric(R.string.home_memory, Reading::availableMiB,
            { DeviceCheck.displayBytes((it * 1048576).toLong(), locale) }))
        cards.add(Metric(R.string.perf_cpu, Reading::cpu, ::percent))
        val notes = root.group()
        notes.line(context.getString(R.string.perf_agents), 15, true)
        agents = notes.line("", 15)
        notes.line(context.getString(R.string.perf_agent_note), 13)
        notes.line(context.getString(R.string.perf_local), 13)
        PerformanceMonitor.history(context) {
            if (it == null) summary.setText(R.string.perf_error)
            else {
                records = it
                loaded = true
                val latest = PerformanceMonitor.latest
                if (latest == null) draw() else update(latest)
            }
        }
    }

    fun update(row: Reading) {
        if (!loaded) return
        records = records.filter { it.time > row.time - WEEK && it.time / MINUTE < row.time / MINUTE } + row
        draw()
    }

    private fun paintTabs() {
        for ((duration, button) in tabs) {
            button.isSelected = duration == minutes
            button.background = surface(if (button.isSelected) EmocioStyle.accent else EmocioStyle.surface)
            button.setTextColor(if (button.isSelected) EmocioStyle.ink else EmocioStyle.white)
        }
    }

    private fun draw() {
        val now = System.currentTimeMillis()
        val rows = records.window(now, minutes)
        val end = rows.lastOrNull()
        summary.text = if (end == null) context.getString(R.string.perf_missing)
            else context.getString(R.string.perf_points, rows.size, time(end.time))
        val worst = rows.mapNotNull { it.thermal }.maxOrNull()
        val label = worst?.let { context.resources.getStringArray(R.array.thermal_levels).getOrNull(it) }
        heat.text = context.getString(R.string.perf_thermal, label ?: context.getString(R.string.unknown))
        heat.setTextColor(thermalColor(worst))
        val peak = rows.mapNotNull { it.temperature }.maxOrNull()
        val hottest = rows.lastOrNull { peak != null && it.temperature == peak }
        agents.text = when (hottest?.agents) {
            0 -> context.getString(R.string.perf_agents_none)
            1 -> context.getString(R.string.home_claude)
            2 -> context.getString(R.string.home_codex)
            3 -> context.getString(R.string.perf_agents_both)
            else -> context.getString(R.string.unknown)
        }
        for (card in cards) card.bind(rows, now)
    }

    private inner class Metric(
        val title: Int, val value: (Reading) -> Int?, val format: (Double) -> String
    ) {
        val box = root.group().apply {
            background = surface(EmocioStyle.surface)
            setPadding(14.dp, 9.dp, 14.dp, 12.dp)
        }
        val heading = box.line(context.getString(title), 14, true)
        val stats = box.line("", 13)
        val plot = Trend(context).also { box.addView(it, LayoutParams(-1, 60.dp)) }
        val axis = box.group(true)
        val from = axis.line("", 11).apply { layoutParams = LayoutParams(0, -2, 1f) }
        val to = axis.line(context.getString(R.string.perf_now), 11).apply {
            layoutParams = LayoutParams(0, -2, 1f)
            gravity = Gravity.END
        }

        fun bind(rows: List<Reading>, now: Long) {
            val values = rows.mapNotNull(value)
            val start = now - minutes * MINUTE
            val last = rows.lastOrNull()?.let(value)
            heading.text = if (last == null) context.getString(title)
                else context.getString(R.string.perf_reading, context.getString(title), format(last.toDouble()))
            axis.visibility = if (values.isEmpty()) View.GONE else View.VISIBLE
            plot.visibility = axis.visibility
            if (values.isEmpty()) {
                stats.setText(R.string.perf_missing)
                return
            }
            val label = if (title == R.string.home_memory) R.string.perf_ram_range else R.string.perf_range
            val limit = if (title == R.string.home_memory) values.min() else values.max()
            stats.text = context.getString(label, format(values.average()), format(limit.toDouble()))
            if (title == R.string.perf_battery) {
                val drain = rows.drain()
                stats.append("\n" + if (drain != null) context.getString(R.string.perf_drain, drain)
                    else context.getString(R.string.perf_no_drain))
            }
            from.text = if (minutes == 60) time(start) else SimpleDateFormat("d MMM HH:mm", locale).format(Date(start))
            plot.bind(rows, value, start, now, values.min(), values.max())
        }
    }
}

/** Draw at actual sample times. Leave empty intervals blank, including periods of device sleep. */
private class Trend(context: Context) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1.6f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
    }
    private var points = FloatArray(0)

    fun bind(rows: List<Reading>, value: (Reading) -> Int?, start: Long, end: Long, low: Int, high: Int) {
        points = FloatArray(rows.size * 2)
        rows.forEachIndexed { i, row ->
            val v = value(row)
            points[2 * i] = (row.time - start).toFloat() / (end - start)
            points[2 * i + 1] = when {
                v == null -> Float.NaN
                low == high -> 0.5f
                else -> (high - v).toFloat() / (high - low)
            }
        }
        maxGap = 2f * MINUTE / (end - start)
        invalidate()
    }

    private var maxGap = 0f

    override fun onDraw(canvas: Canvas) {
        val pad = pen.strokeWidth * 2
        pen.color = EmocioStyle.edge
        for (n in 0..2) {
            val y = pad + (height - 2 * pad) * n / 2
            canvas.drawLine(0f, y, width.toFloat(), y, pen)
        }
        pen.color = EmocioStyle.accent
        var lastX = 0f
        var lastY = Float.NaN
        for (i in points.indices step 2) {
            val x = pad + points[i] * (width - 2 * pad)
            val y = pad + points[i + 1] * (height - 2 * pad)
            if (y.isFinite()) {
                if (lastY.isFinite() && points[i] - points[i - 2] <= maxGap)
                    canvas.drawLine(lastX, lastY, x, y, pen)
                else canvas.drawCircle(x, y, pen.strokeWidth, pen)
            }
            lastX = x
            lastY = y
        }
    }
}
