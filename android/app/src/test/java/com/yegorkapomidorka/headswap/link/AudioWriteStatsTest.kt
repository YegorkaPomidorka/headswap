package com.yegorkapomidorka.headswap.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioWriteStatsTest {
    @Test
    fun lineOncePerWindowWithMusicAndVoiceApart() {
        val s = AudioWriteStats(windowMs = 1000)
        assertNull(s.onWrite(voice = false, size = 1024, waitMs = 2, now = 5000, stale = 0, queue = 1))
        assertNull(s.onWrite(voice = true, size = 320, waitMs = 40, now = 5500, stale = 0, queue = 2))
        assertNull(s.onWrite(voice = false, size = 1024, waitMs = 7, now = 5999, stale = 0, queue = 1))
        assertEquals(
            "звук: за 1000 мс музыка 3072 Б/3 пак, ждала до 7 мс; голос 320 Б/1 пак, ждал до 40 мс; устаревших отброшено 3, очередь 4",
            s.onWrite(voice = false, size = 1024, waitMs = 1, now = 6000, stale = 3, queue = 4),
        )
        // окно начато заново: счётчики обнулены
        assertNull(s.onWrite(voice = false, size = 512, waitMs = 9, now = 6100, stale = 3, queue = 0))
        assertEquals(
            "звук: за 1200 мс музыка 1024 Б/2 пак, ждала до 9 мс; голос 0 Б/0 пак, ждал до 0 мс; устаревших отброшено 3, очередь 0",
            s.onWrite(voice = false, size = 512, waitMs = 0, now = 7200, stale = 3, queue = 0),
        )
    }
}
