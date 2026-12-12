package com.yegorkapomidorka.headswap.aa

import org.junit.Assert.assertEquals
import org.junit.Test

class NavMediaMixerTest {
    private fun mono(vararg s: Int) = ByteArray(s.size * 2).also { b ->
        s.forEachIndexed { i, v -> b[2 * i] = v.toByte(); b[2 * i + 1] = (v shr 8).toByte() }
    }

    private fun shorts(b: ByteArray) = IntArray(b.size / 2) { (b[2 * it].toInt() and 0xFF) or (b[2 * it + 1].toInt() shl 8) }.map { it.toShort().toInt() }

    @Test
    fun upsamplesX3LinearToStereoAcrossPackets() {
        val m = NavMediaMixer()
        m.push(mono(300))
        m.push(mono(-300))
        assertEquals(6, m.pendingFrames)
        // от 0 к 300: 100, 200, 300; от 300 к -300: 100, -100, -300; каждый кадр L = R
        assertEquals(listOf(100, 100, 200, 200, 300, 300, 100, 100, -100, -100, -300, -300), shorts(m.drain()))
        assertEquals(0, m.pendingFrames)
    }

    @Test
    fun mixDucksMusicUnderSpeechAndLeavesRestUntouched() {
        val m = NavMediaMixer()
        m.push(mono(30000))                                             // 3 кадра: 10000, 20000, 30000
        val media = ByteArray(5 * 4)
        for (i in 0 until 10) { media[2 * i] = 0x10; media[2 * i + 1] = 0x27 }   // 10000 во всех сэмплах
        m.mixInto(media)
        assertEquals(listOf(13000, 13000, 23000, 23000, 32767, 32767, 10000, 10000, 10000, 10000), shorts(media))
        assertEquals(0, m.pendingFrames)
    }

    @Test
    fun shortMusicPacketKeepsRemainingSpeech() {
        val m = NavMediaMixer()
        m.push(mono(3, 6))                                              // 6 кадров
        m.mixInto(ByteArray(2 * 4))
        assertEquals(4, m.pendingFrames)
        assertEquals(listOf(3, 3, 4, 4, 5, 5, 6, 6), shorts(m.drain()))
    }
}
