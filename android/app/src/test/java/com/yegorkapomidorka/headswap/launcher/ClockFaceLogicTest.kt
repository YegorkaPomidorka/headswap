package com.yegorkapomidorka.headswap.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockFaceLogicTest {
    @Test fun unknownOrMissingFaceIsNeon() {
        assertEquals(ClockFaceId.NEON, ClockFaceId.restore(null))
        assertEquals(ClockFaceId.NEON, ClockFaceId.restore("RAIN"))
        for (f in ClockFaceId.entries) assertEquals(f, ClockFaceId.restore(f.name))
    }

    /** Во всех плитках картинка без пустых полос, а цифры внутри плитки: большая, малая, лента, портрет. */
    @Test fun imageCoversTileAndDigitsStayInside() {
        for ((w, h) in listOf(1120f to 672f, 480f to 300f, 1280f to 300f, 600f to 760f, 400f to 900f)) {
            for (f in ClockFaceId.entries - ClockFaceId.PLAIN) {
                val l = ClockFaceLayout.of(f, w, h)
                val at = "$f ${w}x$h $l"
                assertTrue(at, l.imgTop <= .01f && l.imgTop + l.imgH >= h - .01f)
                assertTrue(at, l.imgLeft <= .01f && l.imgLeft + l.imgW >= w - .01f)
                // высота цифр ~0,72 кегля
                assertTrue(at, l.centerY - l.maxFont * .36f >= 0f && l.centerY + l.maxFont * .36f <= h)
            }
        }
    }

    @Test fun amPmOnlyIn12h() {
        assertEquals("PM", StatusInfo(pm = true).amPm(true))
        assertEquals("AM", StatusInfo(pm = false).amPm(true))
        assertEquals("", StatusInfo(pm = true).amPm(false))
    }
}
