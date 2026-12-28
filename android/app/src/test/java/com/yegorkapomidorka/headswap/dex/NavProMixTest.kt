package com.yegorkapomidorka.headswap.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavProMixTest {
    private fun pcm(vararg s: Int) = ByteArray(s.size * 2).also { b ->
        s.forEachIndexed { i, v -> b[i * 2] = v.toByte(); b[i * 2 + 1] = (v shr 8).toByte() }
    }

    private fun samples(b: ByteArray) = (0 until b.size / 2).map { (b[it * 2].toInt() and 0xFF) or (b[it * 2 + 1].toInt() shl 8) }

    @Test fun `про усиливается, навигатор нет`() {
        val out = new().push(pcm(1000, -1000), pcm(1000, -2000))
        assertEquals(listOf(3000, -5000), samples(out))
    }

    @Test fun `перегруз прижимается к краю без переворота знака`() {
        val out = samples(new().push(pcm(30000, -30000), pcm(30000, -30000)))
        assertTrue(out[0] in 24001..32767)
        assertTrue(out[1] in -32767..-24001)
    }

    @Test fun `ждёт отстающий микс, но не дольше порога`() {
        val mix = NavProMix(2f, maxLagBytes = 8)
        assertEquals(0, mix.push(pcm(100, 100), null).size)
        val out = mix.push(pcm(100, 100, 100, 100), null)
        assertEquals(listOf(100, 100, 100, 100, 100, 100), samples(out))
    }

    @Test fun `пик про до усиления`() {
        val mix = new()
        mix.push(pcm(0, 0), pcm(16384, -8192))
        assertEquals(0.5f, mix.takeProPeak(), 0.001f)
        assertEquals(0f, mix.takeProPeak(), 0.001f)
    }

    private fun new() = NavProMix(2f)
}
