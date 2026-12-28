package com.yegorkapomidorka.headswap.iccoa

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IccoaAutoTest {
    @Test
    fun connectsOnlyToKnownCarWhenIdle() {
        assertTrue(IccoaAuto.wanted(knowsCar = true, permitted = true, bridgeAlive = false, now = 1_000, stoppedAt = 0))
        assertFalse(IccoaAuto.wanted(knowsCar = false, permitted = true, bridgeAlive = false, now = 1_000, stoppedAt = 0))
        assertFalse(IccoaAuto.wanted(knowsCar = true, permitted = false, bridgeAlive = false, now = 1_000, stoppedAt = 0))
        assertFalse(IccoaAuto.wanted(knowsCar = true, permitted = true, bridgeAlive = true, now = 1_000, stoppedAt = 0))
    }

    @Test
    fun stopMutesForAWhile() {
        val end = 5_000 + IccoaAuto.STOP_MUTE_MS
        assertFalse(IccoaAuto.wanted(true, true, false, now = end - 1, stoppedAt = 5_000))
        assertTrue(IccoaAuto.wanted(true, true, false, now = end, stoppedAt = 5_000))
    }
}
