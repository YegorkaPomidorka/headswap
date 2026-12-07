package com.yegorkapomidorka.headswap.aa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoHoldTest {
    private val a = ByteArray(1)
    private val b = ByteArray(2)
    private val c = ByteArray(3)

    @Test
    fun withoutDelayFramesGoStraight() {
        val h = VideoHold()
        assertFalse(h.hold(a, now = 0))
        assertNull(h.due(0))
    }

    @Test
    fun heldFramesLeaveInOrderAfterDelay() {
        val h = VideoHold()
        h.delayMs = 1000
        assertTrue(h.hold(a, 100))
        assertTrue(h.hold(b, 133))
        assertNull(h.due(1099))
        assertSame(a, h.due(1100))
        assertNull(h.due(1100))
        assertSame(b, h.due(1133))
        assertEquals(0, h.size)
    }

    @Test
    fun frameBehindHeldOnesIsHeldEvenWithoutDelay() {
        // задержку убрали слайдером, а линия ещё не пуста: порядок кадров важнее
        val h = VideoHold()
        h.delayMs = 1000
        h.hold(a, 0)
        h.delayMs = 0
        assertTrue(h.hold(b, 10))
        assertSame(a, h.due(10))
        assertSame(b, h.due(10))
        assertFalse(h.hold(c, 20))
    }

    @Test
    fun dropClearsLineAndDelay() {
        val h = VideoHold()
        h.delayMs = 1000
        h.hold(a, 0)
        h.hold(b, 33)
        assertEquals(2, h.drop())
        assertEquals(0L, h.delayMs)
        assertNull(h.due(5000))
        assertFalse(h.hold(c, 50))
        assertEquals(0, h.drop())
    }

    @Test
    fun targetNeedsPlayingVideoAndQuietScreen() {
        assertEquals(0L, VideoHold.target(configMs = 0, playing = true, lastTouchAt = 0, now = 10_000))
        assertEquals(0L, VideoHold.target(1000, playing = false, lastTouchAt = 0, now = 10_000))
        assertEquals(0L, VideoHold.target(1000, true, lastTouchAt = 8000, now = 10_000))
        assertEquals(1000L, VideoHold.target(1000, true, lastTouchAt = 7500, now = 10_000))
        assertEquals("тача ещё не было", 1000L, VideoHold.target(1000, true, lastTouchAt = Long.MIN_VALUE / 4, now = 10_000))
    }
}
