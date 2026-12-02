package com.yegorkapomidorka.headswap.carplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlayStatusTest {
    @Test
    fun `у каждого кода ровно одно - шаг или ошибка`() {
        for (p in CarPlayPhase.entries) assertTrue("$p", (p.step != null) != (p.fault != null))
    }

    @Test
    fun `каждая ошибка, кроме отказов сервиса, приходит из какого-то кода`() {
        val fromCore = CarPlayPhase.entries.mapNotNull { it.fault }.toSet()
        val serviceOnly = setOf(CarPlayFault.NEED_ACTIVATION, CarPlayFault.DESKTOP_BUSY, CarPlayFault.NO_MAC)
        assertEquals(CarPlayFault.entries.toSet() - serviceOnly, fromCore)
    }

    @Test
    fun `шаги идут вперёд, ошибка держится до следующего шага`() {
        var s = CarPlayStatus()
        s = s.after(CarPlayPhase.BT_READY)
        assertEquals(CarPlayStep.BT, s.step)
        s = s.after(CarPlayPhase.WIFI_JOINING).after(CarPlayPhase.WIFI_JOINED)
        assertEquals(CarPlayStep.WIFI, s.step)
        s = s.after(CarPlayPhase.PAIRING)
        assertEquals(CarPlayStep.PAIRING, s.step)
        s = s.after(CarPlayPhase.SCREEN_START)
        assertEquals(CarPlayStep.DESKTOP, s.step)
        s = s.after(CarPlayPhase.STREAMING)
        assertEquals(CarPlayStep.RUNNING, s.step)
        assertNull(s.fault)
        s = s.after(CarPlayPhase.STREAM_ENDED)
        assertEquals(CarPlayFault.STREAM_ENDED, s.fault)
        // аудио-код после конца стрима подменяет причину, но ошибка остаётся
        assertEquals(CarPlayFault.AUDIO_INCOMPATIBLE, s.after(CarPlayPhase.AUDIO_DISABLED).fault)
        // новая попытка машины снимает ошибку
        assertNull(s.after(CarPlayPhase.BT_CONNECTED).fault)
    }

    @Test
    fun `IDLE сбрасывает всё`() {
        val s = CarPlayStatus(CarPlayStep.PAIRING, CarPlayFault.WIFI_LOST)
        assertEquals(CarPlayStatus(), s.after(CarPlayPhase.DISCONNECTED))
        assertEquals(CarPlayStatus(), s.after(CarPlayPhase.CANCELLED))
    }

    @Test
    fun `RUNNING - только по первому ключевому кадру, который реально ушёл`() {
        var fired = 0
        val gate = FirstFrameGate { fired++ }
        gate.onFrame(keyFrame = true, sentBefore = 0, sentAfter = 0)   // запись не прошла (ошибка сокета)
        gate.onFrame(keyFrame = false, sentBefore = 0, sentAfter = 1)  // не ключевой
        assertEquals(0, fired)
        gate.onFrame(keyFrame = true, sentBefore = 1, sentAfter = 2)
        gate.onFrame(keyFrame = true, sentBefore = 2, sentAfter = 3)
        assertEquals(1, fired)
    }
}
