package dev.emocio

import org.junit.Assert.*
import org.junit.Test

class ThermalPolicyTest {
    @Test fun plateauDoesNotMaskLaterRapidRise() {
        val policy = ThermalPolicy()
        assertEquals(0, policy.sample(0, 360, 0))
        assertEquals(0, policy.sample(30_000, 360, 0))
        assertEquals(1, policy.sample(60_000, 371, 0))
    }

    @Test fun riseRequiresContinuousRecentReadings() {
        val policy = ThermalPolicy()
        policy.sample(0, 355, 0)
        policy.sample(15_000, null, 0)
        assertEquals(0, policy.sample(25_000, 375, 0))
        policy.interrupt()
        assertEquals(0, policy.sample(101_000, 378, 0))
    }

    @Test fun independentInputsAndBoundaries() {
        fun level(t: Int? = null, s: Int? = null, h: Float? = null) = ThermalPolicy().sample(0, t, s, h)
        assertEquals(0, level(379))
        assertEquals(1, level(380))
        assertEquals(2, level(400))
        assertEquals(3, level(430, 0))
        assertEquals(4, level(450))
        for (s in 0..6) assertEquals(minOf(s, 4), level(300, s))
        assertEquals(1, level(null, null, Float.NaN))
        assertEquals(0, level(null, 0, Float.NaN))
        assertEquals(2, level(320, 0, 1f))
        assertEquals(4, level(310, 5, 0f))
    }

    @Test fun risingHeatWarnsEarlyButNotAcrossAStaleGap() {
        val policy = ThermalPolicy()
        policy.sample(0, 350, 0)
        assertEquals(1, policy.sample(60_000, 370, 0))
        assertEquals(1, policy.sample(300_000, 320, 0))
        assertEquals(0, policy.sample(340_000, 320, 0))
        assertEquals(0, policy.sample(500_000, 370, 0))
    }

    @Test fun heldUntilContinuousCoolReadingsIncludingAfterRestart() {
        val policy = ThermalPolicy(4)
        assertEquals(4, policy.sample(0, 350, 0))
        assertEquals(4, policy.sample(60_000, 370, 0))
        assertEquals(4, policy.sample(120_000, null, null))
        assertEquals(4, policy.sample(180_000, 350, 0))
        assertEquals(4, policy.sample(360_000, 350, 0))
        assertEquals(4, policy.sample(420_000, 350, 0))
        assertEquals(4, policy.sample(470_000, 380, 0))
        assertEquals(4, policy.sample(500_000, 350, 0))
        assertEquals(4, policy.sample(560_000, 350, 0))
        assertEquals(0, policy.sample(620_000, 350, 0))
    }

    @Test fun noRelaxingWithMissingTriggerAndNoFlapping() {
        val policy = ThermalPolicy()
        policy.sample(0, 430, 0)
        for (i in 1..4) assertEquals(3, policy.sample(i * MINUTE, null, 0))
        assertEquals(4, policy.sample(310_000, 320, 4))
        val reduced = ThermalPolicy()
        reduced.sample(0, 395, 2)
        assertEquals(2, reduced.sample(10_000, 380, 1))
        assertEquals(2, reduced.sample(40_000, 370, 0))
        assertEquals(0, reduced.sample(100_000, 370, 0))
    }

    @Test fun leavingTheAppBreaksTheCooldown() {
        val p = ThermalPolicy(3, 1)
        p.sample(0, 330, 0)
        p.sample(60_000, 330, 0)
        p.interrupt()
        assertEquals(3, p.sample(120_000, 330, 0))
        assertEquals(3, p.sample(180_000, 330, 0))
        assertEquals(0, p.sample(240_000, 330, 0))
    }

    @Test fun modeCannotOverrideResourceOrHeatLimits() {
        val base = GuestLimits(1536, 2)
        assertEquals(1, PowerMode.ECO.limit(base, 0).cores)
        assertEquals(2, PowerMode.BALANCED.limit(base, 0).cores)
        for (mode in PowerMode.entries) {
            assertEquals(1, mode.limit(base, 1).cores)
            assertEquals(GuestLimits(1024, 1), mode.limit(GuestLimits(1024, 1), 0))
        }
    }
}
