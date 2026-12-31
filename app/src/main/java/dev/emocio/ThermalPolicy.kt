package dev.emocio

internal enum class PowerMode {
    ECO, BALANCED, PERFORMANCE;

    fun limit(base: GuestLimits, level: Int): GuestLimits = when {
        level > 0 || this == ECO -> GuestLimits(minOf(1024, base.ramMiB), 1)
        this == BALANCED -> GuestLimits(minOf(1024, base.ramMiB), minOf(2, base.cores))
        else -> base
    }
}

/** Product thresholds, not device safety ratings. Time is elapsed realtime, temperature is tenths °C. */
internal class ThermalPolicy(initial: Int = 0, sources: Int = 0) {
    var level = initial
        private set
    var required = sources
        private set
    private var coolSince: Long? = null
    private var last = -1L
    private val recent = ArrayDeque<Pair<Long, Int>>()

    fun interrupt() {
        coolSince = null
        recent.clear()
    }

    fun sample(now: Long, temperature: Int?, status: Int?, headroom: Float? = null): Int {
        val t = temperature?.takeIf { it in -1000..1500 }
        val s = status?.takeIf { it in 0..6 }
        val h = headroom?.takeIf { it.isFinite() && it >= 0 }
        if (t == null || now < last) recent.clear()
        while (recent.isNotEmpty() && now - recent.first().first > 75_000) recent.removeFirst()
        val rising = t != null && t >= 360 && recent.any { (time, value) ->
            val age = now - time
            age >= 20_000 && (t - value) * MINUTE >= 20 * age
        }
        // Keep at most one low reading per second, even during bursts of callbacks.
        if (t != null) {
            val previous = recent.lastOrNull()
            if (previous == null || now / 1000 != previous.first / 1000) recent.addLast(now to t)
            else if (t < previous.second) recent[recent.lastIndex] = now to t
        }

        val heat = when {
            t == null -> 0
            t >= 450 -> 4
            t >= 430 -> 3
            t >= 400 -> 2
            t >= 380 || rising -> 1
            else -> 0
        }
        val forecast = when {
            h == null -> 0
            h >= 0.95f -> 2
            h >= 0.80f -> 1
            else -> 0
        }
        val risk = maxOf(heat, minOf(4, s ?: 0), forecast, if (s == null && t == null) 1 else 0)
        if (heat >= 3) required = required or 1
        if (s != null && s >= 3) required = required or 2
        val valid = (s != null || t != null) && (required and 1 == 0 || t != null) &&
            (required and 2 == 0 || s != null)
        // Never count sleep, a process restart or a gap in observation as cooling time.
        if (now - last !in 0..75_000) coolSince = null
        last = now
        if (risk >= level || !valid || (level >= 3 && risk != 0) ||
            (level >= 2 && (t ?: 0) > 375) || (level == 1 && (t ?: 0) > 370)) {
            level = maxOf(level, risk)
            coolSince = null
        } else {
            val since = coolSince ?: now.also { coolSince = it }
            val wait = when (level) { 1 -> 30_000L; 2 -> MINUTE; else -> 2 * MINUTE }
            if (now - since >= wait) {
                level = risk
                required = 0
                coolSince = null
            }
        }
        return level
    }
}
