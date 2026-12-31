package dev.emocio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.roundToInt

internal const val MINUTE = 60_000L
private const val SLOTS = 7 * 24 * 60
internal const val WEEK = MINUTE * SLOTS

internal fun batteryPercent(level: Int, scale: Int): Int? =
    if (scale > 0 && level in 0..scale) (100.0 * level / scale).roundToInt() else null

internal data class GuestLoad(val cpu: Int, val agents: Int, val elapsed: Long) {
    val busy get() = cpu >= 10 || (agents != 0 && cpu > 0)
    fun fresh(now: Long) = takeIf { now - elapsed in 0..60_000L }

    companion object {
        private val packet = Regex("EMOCIO_PERF ([0-9]{1,3}) ([0-3])")
        fun parse(line: String, elapsed: Long): GuestLoad? {
            val (cpu, agents) = packet.matchEntire(line)?.destructured ?: return null
            return GuestLoad(cpu.toInt(), agents.toInt(), elapsed).takeIf { it.cpu <= 100 }
        }
    }
}

// Temperature in tenths of a degree Celsius. Only numbers and flags are persisted.
internal data class Reading(
    val time: Long, val temperature: Int?, val level: Int?, val charging: Boolean?,
    val thermal: Int?, val availableMiB: Int?, val cpu: Int?, val agents: Int?
)

/** Numeric and boolean fields only. Account metadata and shell output never enter a status packet. */
internal fun Reading.serverStatus(diskMiB: Long?, uptimeSec: Long, protection: Int? = null): ByteArray {
    val extra = protection?.let { ""","protection":$it""" }.orEmpty()
    return """{"time":$time,"temperature":$temperature,"level":$level,"charging":$charging,"thermal":$thermal,"availableMiB":$availableMiB,"cpu":$cpu,"agents":$agents,"diskMiB":$diskMiB,"uptimeSec":$uptimeSec$extra}""".toByteArray()
}

internal fun List<Reading>.window(now: Long, minutes: Int) =
    filter { now - it.time in 0 until minutes * MINUTE }

// Sum observed drops during discharging only. Never count gaps as usage.
internal fun List<Reading>.drain(): Int? {
    var drop: Int? = null
    zipWithNext { a, b ->
        if (a.charging == false && b.charging == false && a.level != null && b.level != null &&
            b.time - a.time in 1..2 * MINUTE) {
            drop = (drop ?: 0) + (a.level - b.level).coerceAtLeast(0)
        }
    }
    return drop
}

// One 36-byte slot per minute. A new sample in the same minute replaces the old one.
// Single worker owns this file. A zero timestamp marks an unused or incomplete slot.
internal class ReadingStore(private val file: File) {
    private val size = 36
    private fun offset(time: Long) = time / MINUTE % SLOTS * size

    fun record(row: Reading) {
        val pos = offset(row.time)
        val payload = ByteBuffer.allocate(size)
        payload.putLong(0)
        fun put(value: Int?) { payload.putInt(value ?: Int.MIN_VALUE) }
        put(row.temperature)
        put(row.level)
        put(row.charging?.let { if (it) 1 else 0 })
        put(row.thermal)
        put(row.availableMiB)
        put(row.cpu)
        put(row.agents)
        RandomAccessFile(file, "rw").use {
            it.seek(pos)
            it.write(payload.array())
            it.seek(pos)
            it.writeLong(row.time)
        }
    }

    fun read(now: Long): List<Reading> {
        if (!file.isFile) return emptyList()
        val rows = mutableListOf<Reading>()
        RandomAccessFile(file, "rw").use { f ->
            val data = ByteBuffer.allocate(minOf(f.length(), SLOTS * size.toLong()).toInt())
            f.readFully(data.array())
            while (data.remaining() >= size) {
                val pos = data.position()
                val stamp = data.long
                if (stamp <= 0 || offset(stamp) != pos.toLong() || now - stamp !in 0 until WEEK) {
                    if (stamp > 0 && stamp <= now - WEEK) {
                        f.seek(pos.toLong())
                        f.write(ByteArray(size))
                    }
                    data.position(pos + size)
                    continue
                }
                fun get(range: IntRange) = data.int.takeIf { it in range }
                rows.add(Reading(stamp, get(-1000..1500), get(0..100), get(0..1)?.let { it == 1 },
                    get(0..6), get(0..Int.MAX_VALUE), get(0..100), get(0..3)))
            }
        }
        return rows.sortedBy { it.time }
    }
}
