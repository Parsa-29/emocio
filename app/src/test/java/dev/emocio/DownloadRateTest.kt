package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class DownloadRateTest {
    @Test fun ignoresCachedBytesAndResetsWhenTransferRestarts() {
        val rate = DownloadRate(9000)
        assertNull(rate.sample(4000, 0))
        assertNull(rate.sample(4200, 200))
        assertEquals(DownloadRate.Estimate(1000, 4), rate.sample(5000, 1000))
        assertNull(rate.sample(10, 1100))
        assertNull(rate.sample(10, 2100))
        assertNull(rate.sample(9000, 3100))
    }
}
