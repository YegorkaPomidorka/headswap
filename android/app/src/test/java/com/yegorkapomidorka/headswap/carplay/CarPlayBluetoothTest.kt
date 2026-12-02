package com.yegorkapomidorka.headswap.carplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayBluetoothTest {
    private val watch = BondedBt("AA:AA:AA:00:00:01", false)
    private val carA = BondedBt("AA:AA:AA:00:00:02", true)
    private val carB = BondedBt("AA:AA:AA:00:00:03", true)

    @Test fun autoPrefersDevicesWithService() {
        assertEquals(listOf(carA, carB), CarPlayBtPolicy.candidates(listOf(watch, carA, carB), null))
    }

    @Test fun autoFallsBackToAllBonded() {
        assertEquals(listOf(watch), CarPlayBtPolicy.candidates(listOf(watch), null))
    }

    @Test fun targetIsTheOnlyCandidateEvenWithoutService() {
        assertEquals(listOf(watch), CarPlayBtPolicy.candidates(listOf(watch, carA), "aa:aa:aa:00:00:01"))
    }

    @Test fun targetNotBondedGivesNothing() {
        assertTrue(CarPlayBtPolicy.candidates(listOf(carA), "AA:AA:AA:00:00:99").isEmpty())
    }

    @Test fun throttleAllowsFirstThenBlocksUntilInterval() {
        val t = LogThrottle(15_000)
        assertTrue(t.allow(1_000))
        assertFalse(t.allow(10_000))
        assertFalse(t.allow(16_000))
        assertTrue(t.allow(16_001))
    }
}
