package com.yegorkapomidorka.headswap

import com.yegorkapomidorka.headswap.Handshake.StallAction
import org.junit.Assert.assertEquals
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
}
