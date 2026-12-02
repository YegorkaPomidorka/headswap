package com.yegorkapomidorka.headswap.carplay

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayTouchTest {
    private val touch = CarPlayTouch(800, 480)

    private fun CarPlayTouch.Event.check(action: Int, index: Int, ids: IntArray, xs: FloatArray, ys: FloatArray) {
        assertEquals(action, this.action)
        assertEquals(index, actionIndex)
        assertArrayEquals(ids, this.ids)
        assertArrayEquals(xs, this.xs, 0f)
        assertArrayEquals(ys, this.ys, 0f)
    }

    @Test fun oneFingerDownMoveUp() {
        touch.update(0, 10, 20, true).single().check(CarPlayTouch.DOWN, 0, intArrayOf(0), floatArrayOf(10f), floatArrayOf(20f))
        touch.update(0, 30, 40, true).single().check(CarPlayTouch.MOVE, 0, intArrayOf(0), floatArrayOf(30f), floatArrayOf(40f))
        touch.update(0, 30, 40, false).single().check(CarPlayTouch.UP, 0, intArrayOf(0), floatArrayOf(30f), floatArrayOf(40f))
    }

    @Test fun twoFingersKeepSlotOrder() {
        touch.update(0, 1, 2, true)
        touch.update(1, 3, 4, true).single()
            .check(CarPlayTouch.POINTER_DOWN, 1, intArrayOf(0, 1), floatArrayOf(1f, 3f), floatArrayOf(2f, 4f))
        // движение второго пальца несёт оба контакта
        touch.update(1, 5, 6, true).single().check(CarPlayTouch.MOVE, 0, intArrayOf(0, 1), floatArrayOf(1f, 5f), floatArrayOf(2f, 6f))
        touch.update(1, 5, 6, false).single()
            .check(CarPlayTouch.POINTER_UP, 1, intArrayOf(0, 1), floatArrayOf(1f, 5f), floatArrayOf(2f, 6f))
        touch.update(0, 1, 2, false).single().check(CarPlayTouch.UP, 0, intArrayOf(0), floatArrayOf(1f), floatArrayOf(2f))
    }

    @Test fun releasingFirstFingerLeavesSecond() {
        touch.update(0, 1, 2, true)
        touch.update(1, 3, 4, true)
        touch.update(0, 1, 2, false).single()
            .check(CarPlayTouch.POINTER_UP, 0, intArrayOf(0, 1), floatArrayOf(1f, 3f), floatArrayOf(2f, 4f))
        touch.update(1, 7, 8, true).single().check(CarPlayTouch.MOVE, 0, intArrayOf(1), floatArrayOf(7f), floatArrayOf(8f))
        touch.update(1, 7, 8, false).single().check(CarPlayTouch.UP, 0, intArrayOf(1), floatArrayOf(7f), floatArrayOf(8f))
    }

    @Test fun secondSlotFirstThenFirstSlotInsertsAtFront() {
        touch.update(1, 3, 4, true).single().check(CarPlayTouch.DOWN, 0, intArrayOf(1), floatArrayOf(3f), floatArrayOf(4f))
        touch.update(0, 1, 2, true).single()
            .check(CarPlayTouch.POINTER_DOWN, 0, intArrayOf(0, 1), floatArrayOf(1f, 3f), floatArrayOf(2f, 4f))
    }

    @Test fun repeatedDownIsMoveAndSamePointIsDropped() {
        touch.update(0, 5, 5, true)
        assertEquals(CarPlayTouch.MOVE, touch.update(0, 6, 5, true).single().action)
        assertTrue(touch.update(0, 6, 5, true).isEmpty())
    }

    @Test fun unknownUpAndBadSlotAreIgnored() {
        assertTrue(touch.update(0, 5, 5, false).isEmpty())
        assertTrue(touch.update(1, 5, 5, false).isEmpty())
        assertTrue(touch.update(2, 5, 5, true).isEmpty())
        assertTrue(touch.update(-1, 5, 5, true).isEmpty())
        // после игнорируемых событий первый настоящий DOWN чистый
        assertEquals(CarPlayTouch.DOWN, touch.update(0, 5, 5, true).single().action)
    }

    @Test fun coordinatesAreClamped() {
        touch.update(0, -10, 9999, true).single().check(CarPlayTouch.DOWN, 0, intArrayOf(0), floatArrayOf(0f), floatArrayOf(479f))
        touch.update(0, 9999, -1, true).single().check(CarPlayTouch.MOVE, 0, intArrayOf(0), floatArrayOf(799f), floatArrayOf(0f))
    }
}
