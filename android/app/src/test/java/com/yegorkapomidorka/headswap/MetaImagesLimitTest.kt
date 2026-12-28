package com.yegorkapomidorka.headswap

import com.yegorkapomidorka.headswap.aa.AaBridgeCore
import com.yegorkapomidorka.headswap.aa.NaviIconCap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetaImagesLimitTest {
    /** Как JPEG 256x256: размер растёт с качеством, q90 ≈ 27 КБ, q50 ≈ 15 КБ. */
    private fun fakeJpeg(q: Int) = ByteArray(q * 300)

    @Test fun limitOffIsUnchanged() {
        assertEquals(30720, MetaImages.artLimit(art16k = false, mazda20622111 = false))
        assertEquals(MetaImages.MAX_BYTES, MetaImages.artLimit(false, false))
    }

    @Test fun limitOnIs16k() {
        assertEquals(16384, MetaImages.artLimit(art16k = true, mazda20622111 = false))
    }

    @Test fun mazdaStaysStricter() {
        assertEquals(AaBridgeCore.MAZDA_20622111_ART_BYTES, MetaImages.artLimit(false, true))
        assertEquals(AaBridgeCore.MAZDA_20622111_ART_BYTES, MetaImages.artLimit(true, true))
    }

    @Test fun offKeepsQ90Cover() {
        val out = MetaImages.fitQuality(MetaImages.artLimit(false, false), ::fakeJpeg)!!
        assertEquals(27000, out.size)
    }

    @Test fun onFitsUnder16k() {
        val out = MetaImages.fitQuality(MetaImages.artLimit(true, false), ::fakeJpeg)!!
        assertTrue(out.size <= 16384)
        assertEquals(15000, out.size) // q50: самое лучшее качество, что влезло
    }

    @Test fun nullWhenNothingFits() {
        assertNull(MetaImages.fitQuality(100) { ByteArray(200) })
    }

    /** Как PNG стрелки кольца (h1824): 128x128 = 5340 Б, вес падает со стороной. */
    private fun fakePng(side: Int) = ByteArray(5340 * side / 128)

    @Test fun iconWithoutLimitStaysFullSize() {
        assertEquals(5340, MetaImages.fitSide(Int.MAX_VALUE, intArrayOf(128, 96, 80, 64, 48), ::fakePng).size)
    }

    @Test fun iconShrinksToFirstSideUnderLimit() {
        val limit = NaviIconCap.bytes(NaviIconCap.AUTO, toyotaDesay = true)
        assertEquals(3072, limit)
        assertEquals(5340 * 64 / 128, MetaImages.fitSide(limit, intArrayOf(128, 96, 80, 64, 48), ::fakePng).size)
    }

    @Test fun iconSmallestWhenNothingFits() {
        assertEquals(5340 * 48 / 128, MetaImages.fitSide(100, intArrayOf(128, 96, 80, 64, 48), ::fakePng).size)
    }

    @Test fun iconCapAutoOnlyToyotaDesay() {
        assertEquals(0, NaviIconCap.bytes(NaviIconCap.AUTO, toyotaDesay = false))
        assertEquals(0, NaviIconCap.bytes(NaviIconCap.OFF, toyotaDesay = true))
        assertEquals(2048, NaviIconCap.bytes(NaviIconCap.K2, toyotaDesay = false))
        assertEquals(NaviIconCap.AUTO, NaviIconCap.parse("нет такого"))
    }
}
