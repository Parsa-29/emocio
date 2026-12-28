package dev.emocio

/** Per-object average from the first network byte, excluding a resumed prefix. */
class DownloadRate(private val total: Long) {
    data class Estimate(val bytesPerSecond: Long, val secondsLeft: Long)
    private var first = 0L
    private var start = 0L
    private var previous = -1L

    fun sample(bytes: Long, now: Long): Estimate? {
        if (previous < 0 || bytes < previous) {
            first = bytes
            start = now
        }
        previous = bytes
        val elapsed = now - start
        if (elapsed < 1000 || bytes <= first || bytes >= total) return null
        val speed = (bytes - first) * 1000 / elapsed
        if (speed == 0L) return null
        return Estimate(speed, (total - bytes + speed - 1) / speed)
    }
}
