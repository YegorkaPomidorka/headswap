package com.yegorkapomidorka.headswap.carplay

import org.junit.Assert.assertEquals
import org.junit.Test

class CarPlayScreenSpecTest {
    private fun spec(w: Int, h: Int, maxFps: Int = 0, prefs: Int? = null) = CarPlayScreen.screenSpecFor(w, h, maxFps, prefs)

    @Test fun largeDisplayIsFittedKeepingAspect() {
        assertEquals(ScreenSpec(1920, 1080, 30), spec(2560, 1440))
    }

    @Test fun smallDisplayStaysAsIs() {
        assertEquals(ScreenSpec(800, 480, 30), spec(800, 480))
        assertEquals(ScreenSpec(1280, 720, 30), spec(1280, 720))
    }

    @Test fun ultrawideIsScaledByWidth() {
        assertEquals(ScreenSpec(1920, 720, 30), spec(3840, 1440))
    }

    @Test fun oddSidesBecomeEven() {
        assertEquals(ScreenSpec(800, 480, 30), spec(801, 481))
    }

    @Test fun tooSmallDisplayIsScaledUp() {
        assertEquals(ScreenSpec(640, 480, 30), spec(320, 240))
    }

    @Test fun portraitIsFittedIntoPortraitLimits() {
        assertEquals(ScreenSpec(864, 1920, 30), spec(1080, 2400))
    }

    @Test fun garbageSizeFallsBackTo720p() {
        assertEquals(ScreenSpec(1280, 720, 30), spec(0, 0))
    }

    @Test fun fpsIsMinOfPrefsAndDisplayAndSixty() {
        assertEquals(30, spec(1280, 720, 0, null).fps)
        assertEquals(60, spec(1280, 720, 0, 60).fps)
        assertEquals(60, spec(1280, 720, 120, 120).fps)
        assertEquals(25, spec(1280, 720, 25, 60).fps)
        assertEquals(15, spec(1280, 720, 60, 15).fps)
        assertEquals(30, spec(1280, 720, 60, null).fps)
    }
}
