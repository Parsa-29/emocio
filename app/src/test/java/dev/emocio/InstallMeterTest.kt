package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class InstallMeterTest {
    @Test fun spansMultipleFilesAndResetsNeitherAtVerificationNorOnRetry() {
        val m = InstallMeter(listOf(100L, 900L), listOf(1000L, 1000L))
        val values = listOf(m.fetch(0, 50), m.fetch(0, 100), m.verify(0, 500),
            m.verify(0, 1000), m.fetch(1, 0), m.fetch(1, 500), m.fetch(1, 0),
            m.fetch(1, 900), m.verify(1, 0), m.verify(1, 1000))
        assertEquals(values.sorted(), values)
        assertTrue(values.distinct().size >= 6)
        assertEquals(85, values.last())
        assertEquals(95, InstallMeter.boot("claude"))
        assertEquals(100, InstallMeter.boot("ok"))
    }
    @Test fun cachedFilesAndWideByteCounts() {
        val n = 2147483648L
        val m = InstallMeter(listOf(n,n), listOf(n,n))
        assertEquals(42, m.verify(0,n))
        assertTrue(m.fetch(1,n/2) in 43..84)
        assertEquals(85, m.verify(1,n))
    }
    @Test fun estimatesRemainingNetworkAcrossObjectsWithoutPricingResumedBytes() {
        val m = InstallMeter(listOf(100L,900L), listOf(100L,900L))
        assertNull(m.rate(0, 50, 1000))
        assertEquals(DownloadRate.Estimate(10,94),m.rate(0, 60, 2000))
        assertNull(m.rate(1, 100, 3000))
        assertEquals(DownloadRate.Estimate(20,39),m.rate(1, 120, 4000))
    }
}
