package com.yegorkapomidorka.headswap

import com.yegorkapomidorka.headswap.Handshake.StallAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandshakeStallTest {
    private val retry = Handshake.STALL_RETRY_MS
    private val close = Handshake.STALL_CLOSE_MS

    @Test
    fun silentHuGetsRetryThenClose() {
        assertEquals(StallAction.NONE, Handshake.stallStep(0, huSpoke = false, retried = false))
        assertEquals(StallAction.NONE, Handshake.stallStep(retry - 1, huSpoke = false, retried = false))
        assertEquals(StallAction.RETRY, Handshake.stallStep(retry, huSpoke = false, retried = false))
        assertEquals(StallAction.NONE, Handshake.stallStep(close - 1, huSpoke = false, retried = true))
        assertEquals(StallAction.CLOSE, Handshake.stallStep(close, huSpoke = false, retried = true))
    }

    @Test
    fun closeEvenIfRetryCheckWasLate() {
        // cl-sched опоздал с первой проверкой: закрываем, повтор уже ни к чему
        assertEquals(StallAction.CLOSE, Handshake.stallStep(close + 500, huSpoke = false, retried = false))
    }

    @Test
    fun huThatSpokeIsLeftAlone() {
        for (t in longArrayOf(0, retry, close, close * 10)) {
            assertEquals(StallAction.NONE, Handshake.stallStep(t, huSpoke = true, retried = false))
            assertEquals(StallAction.NONE, Handshake.stallStep(t, huSpoke = true, retried = true))
        }
    }

    @Test
    fun retryWindowIsBeforeClose() {
        assertTrue(retry in 1 until close)
    }

    private val ask = Handshake.FOREGROUND_ASK_AT_MS

    @Test
    fun backgroundCarlifeIsAskedTwiceThenLeftAlone() {
        assertFalse(Handshake.foregroundAskStep(ask[0] - 1, videoRequested = false, asked = 0))
        assertTrue(Handshake.foregroundAskStep(ask[0], videoRequested = false, asked = 0))
        assertFalse(Handshake.foregroundAskStep(ask[1] - 1, videoRequested = false, asked = 1))
        assertTrue(Handshake.foregroundAskStep(ask[1], videoRequested = false, asked = 1))
        assertFalse(Handshake.foregroundAskStep(ask[1] * 10, videoRequested = false, asked = ask.size))
    }

    @Test
    fun carlifeThatAskedForVideoIsNotDisturbed() {
        for (t in longArrayOf(0, ask[0], ask[1], ask[1] * 10)) {
            assertFalse(Handshake.foregroundAskStep(t, videoRequested = true, asked = 0))
        }
    }

    @Test
    fun foregroundAsksComeBeforeStallClose() {
        // запрос на передний план должен успеть до того, как сторож закроет сессию
        assertTrue(ask.all { it in 1 until close })
        assertTrue(ask.toList() == ask.sorted())
    }
}
