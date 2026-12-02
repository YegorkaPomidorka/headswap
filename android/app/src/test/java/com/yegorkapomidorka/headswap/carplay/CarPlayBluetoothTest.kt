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

    @Test fun autoSkipsHeadphonesEvenWithIap2() {
        val sony = BondedBt("AC:80:0A:00:00:01", iap2 = true, wearable = true)
        val honda = BondedBt("E0:2D:F0:00:00:01", iap2 = false)
        assertEquals(listOf(honda), CarPlayBtPolicy.candidates(listOf(sony, honda), null))
        assertEquals(listOf(sony), CarPlayBtPolicy.candidates(listOf(sony, honda), "AC:80:0A:00:00:01"))
        assertTrue(CarPlayBtPolicy.isWearableAudio(0x418))
        assertFalse(CarPlayBtPolicy.isWearableAudio(0x420))
    }

    @Test fun throttleAllowsFirstThenBlocksUntilInterval() {
        val t = LogThrottle(15_000)
        assertTrue(t.allow(1_000))
        assertFalse(t.allow(10_000))
        assertFalse(t.allow(16_000))
        assertTrue(t.allow(16_001))
    }

    @Test fun pickListDropsHeadphonesAndSortsByName() {
        val raw = listOf(
            BtPickRaw("Sony WH-1000XM4", "AA:AA:AA:00:00:01", 0x418),
            BtPickRaw("MMI 3315", "AA:AA:AA:00:00:02", 0x420),
            BtPickRaw("HondaHFT-2B41", "AA:AA:AA:00:00:03", 0x408),
            BtPickRaw(null, "AA:AA:AA:00:00:04", 0),
        )
        assertEquals(
            listOf(BtPick("AA:AA:AA:00:00:04", "AA:AA:AA:00:00:04"), BtPick("HondaHFT-2B41", "AA:AA:AA:00:00:03"), BtPick("MMI 3315", "AA:AA:AA:00:00:02")),
            CarPlayBtPolicy.pickList(raw),
        )
    }
}
