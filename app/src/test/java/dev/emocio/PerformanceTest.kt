package dev.emocio

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class PerformanceTest {
    @Test fun statusContainsOnlyLiveNumbersAndNoDeviceOrAccountIdentity() {
        val reading = Reading(42, 320, 91, true, 1, 1200, null, null)
        val data = reading.serverStatus(diskMiB = 4096, uptimeSec = 30)
        assertEquals("""{"time":42,"temperature":320,"level":91,"charging":true,"thermal":1,"availableMiB":1200,"cpu":null,"agents":null,"diskMiB":4096,"uptimeSec":30}""",
            data.decodeToString())
        assertTrue(data.size <= 512)
    }

    private val now = 1_800_000_000_000L
    private fun sample(time: Long, temperature: Int? = 360) =
        Reading(time, temperature, 52, false, 1, 1800, 42, 2)

    @Test fun scalesBatteryAndRejectsUnknownSensors() {
        assertEquals(33, batteryPercent(1, 3))
        assertEquals(0, batteryPercent(0, 100))
        assertNull(batteryPercent(0, 0))
        assertNull(batteryPercent(-1, 100))
        assertNull(batteryPercent(101, 100))
        assertNull(GuestLoad.parse("EMOCIO_PERF 101 1", now))
        assertNull(GuestLoad.parse("EMOCIO_PERF 0 1 secret", now))
        val guest = GuestLoad.parse("EMOCIO_PERF 42 3", now)!!
        assertEquals(42, guest.fresh(now + 20000)?.cpu)
        assertNull(guest.fresh(now + 61000))
    }

    @Test fun boundedLocalHistorySurvivesRestartAndRejectsStaleAndFutureSamples() {
        val file = Files.createTempFile("emocio-history", ".bin").toFile()
        try {
            val ring = ReadingStore(file)
            ring.record(sample(now - WEEK - MINUTE * 5))
            ring.record(sample(now - 65 * MINUTE))
            ring.record(sample(now - MINUTE, null))
            ring.record(sample(now))
            ring.record(sample(now + 1, 375))
            ring.record(sample(now + 2 * MINUTE))
            val rows = ReadingStore(file).read(now + 2)
            assertEquals(3, rows.size)
            assertEquals(375, rows.last().temperature)
            assertEquals(sample(now - MINUTE, null), rows[1])
            assertEquals(2, rows.window(now + 2, 60).size)
            assertTrue(file.length() <= 400000)
            file.writeBytes(byteArrayOf(2, 7, 1))
            assertTrue(ring.read(now).isEmpty())
        } finally { file.delete() }
    }

    @Test fun statisticsIgnoreMissingValuesAndGapsAndDoNotAssumeDrainWhileCharging() {
        val rows = listOf(sample(now - 12 * MINUTE).copy(level = 86),
            sample(now - MINUTE, null).copy(level = 55), sample(now, 380))
        assertEquals(370.0, rows.mapNotNull { it.temperature }.average(), 0.01)
        assertEquals(3, rows.drain())
        assertNull(listOf(rows[1], rows[2].copy(charging = true)).drain())
        assertNull(listOf(rows.first(), rows.last()).drain())
    }
}
