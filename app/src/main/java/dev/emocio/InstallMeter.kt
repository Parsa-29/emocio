package dev.emocio

/** Weight the signed download and verification sizes separately. Reserve the final
 * 15 points for boot and agent checks. Only a ready guest may show 100%. */
internal class InstallMeter(private val packed: List<Long>, private val expanded: List<Long>) {
    private val offsets = packed.indices.runningFold(0L) { sum, i -> sum + packed[i] + expanded[i] }
    private val rates = packed.indices.map { DownloadRate(packed.drop(it).sum()) }
    private var high = 0

    private fun mark(bytes: Long): Int {
        high = maxOf(high, (bytes * 85 / offsets.last()).toInt())
        return high
    }

    fun fetch(index: Int, count: Long) = mark(offsets[index] + count)
    fun verify(index: Int, count: Long) = mark(offsets[index] + packed[index] + count)
    fun rate(index: Int, count: Long, now: Long) = rates[index].sample(count, now)

    companion object {
        fun boot(stage: String) = when (stage) {
            "codex" -> 90
            "claude" -> 95
            "ok" -> 100
            else -> 86
        }
    }
}
