package com.yegorkapomidorka.headswap.aa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantMusicHoldTest {
    private val h = AssistantMusicHold(tailMs = 1_500, noSpeechMs = 8_000, maxMs = 60_000)

    @Test fun `no pause when audio goes through Headswap or music is not playing`() {
        assertFalse(h.micOpened(btAudio = false, playing = true, now = 0))
        assertFalse(h.micOpened(btAudio = true, playing = false, now = 0))
        assertFalse(h.navStarted(btAudio = false, playing = true, now = 0))
        assertNull(h.resumeInMs(0))
    }

    @Test fun `log 30_11 - resume after the answer ends, not when it starts`() {
        assertTrue(h.micOpened(true, true, 1_000))
        assertEquals(60_000L, h.resumeInMs(1_000))          // микрофон открыт: только потолок
        h.micClosed(2_500)
        assertEquals(8_000L, h.resumeInMs(2_500))           // речи ещё не было
        h.speech(true, 2_800)
        assertEquals(58_200L, h.resumeInMs(2_800))
        h.speech(false, 5_000)
        assertEquals(1_000L, h.resumeInMs(5_500))
        assertEquals(0L, h.resumeInMs(6_500))
        assertFalse(h.held)
    }

    @Test fun `follow-up question keeps the pause and waits for its own answer`() {
        h.micOpened(true, true, 0)
        h.micClosed(1_000); h.speech(true, 1_200); h.speech(false, 3_000)
        assertFalse(h.micOpened(true, false, 3_500))         // уже держим, повторно не паузим
        assertTrue(h.held)
        h.micClosed(5_000)
        assertEquals(8_000L, h.resumeInMs(5_000))           // ответа на второй вопрос ещё не было
    }

    @Test fun `nav prompt in VR mode holds until the phrase ends`() {
        assertTrue(h.navStarted(true, true, 0))
        assertFalse(h.navStarted(true, true, 100))           // вторая фраза внутри удержания
        assertEquals(60_000L, h.resumeInMs(0))
        h.speech(false, 3_000)
        assertEquals(0L, h.resumeInMs(4_500))
    }

    @Test fun `player back by focus is paused once, user play releases`() {
        h.micOpened(true, true, 1_000)
        assertTrue(h.playerStarted(lastUserInputMs = 500))
        assertFalse(h.playerStarted(lastUserInputMs = 500))  // второй раз не боремся
        assertFalse(h.held)

        h.micOpened(true, true, 10_000)
        assertFalse(h.playerStarted(lastUserInputMs = 11_000))
        assertFalse(h.held)
    }
}
