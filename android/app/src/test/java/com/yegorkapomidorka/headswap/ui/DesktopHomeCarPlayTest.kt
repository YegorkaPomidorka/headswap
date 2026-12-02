package com.yegorkapomidorka.headswap.ui

import com.yegorkapomidorka.headswap.R
import com.yegorkapomidorka.headswap.carplay.CarPlayFault
import com.yegorkapomidorka.headswap.carplay.CarPlayStatus
import com.yegorkapomidorka.headswap.carplay.CarPlayStep
import org.junit.Assert.assertEquals
import org.junit.Test

/** Главный экран «Свой лаунчер» в способе CarPlay: ждёт, подключается, работает, ошибка. */
class DesktopHomeCarPlayTest {
    private fun inp(
        ready: Boolean = true, running: Boolean = false, error: String? = null,
        step: CarPlayStep = CarPlayStep.IDLE, fault: CarPlayFault? = null, target: String? = "HondaHFT-2B41",
        audio: Boolean = false, video: String? = null, alive: Boolean = true,
    ) = DesktopInputs(
        ready, false, running, false, false, "Рабочий стол не запущен", error,
        desktopName = "Headswap", videoRes = "1920×1080",
        carPlay = CarPlayHome(target, CarPlayStatus(step, fault), alive, video, audio),
    )

    private fun DesktopHomeState.stage(i: Int) = stages[i].second

    @Test
    fun notActivatedKeepsTheActivationState() {
        val s = DesktopHomeLogic.compute(inp(ready = false))
        assertEquals(DesktopPhase.ACTIVATE, s.phase)
        assertEquals(listOf(DesktopButton.ACTIVATE), s.buttons)
    }

    @Test
    fun waitingForTheCarOverBluetooth() {
        for (step in listOf(CarPlayStep.IDLE, CarPlayStep.BT)) {
            val s = DesktopHomeLogic.compute(inp(step = step))
            assertEquals(DesktopPhase.WAITING, s.phase)
            assertEquals(Tone.PRI, s.tone)
            assertEquals(HeroIcon.CARPLAY, s.icon)
            assertEquals(UiText.res(R.string.home_title_ready), s.title)
            assertEquals(UiText.res(R.string.carplay_home_waiting, "HondaHFT-2B41"), s.sub)
            assertEquals(StageState.DONE to UiText.res(R.string.home_desk_st_active), s.stage(0))
            assertEquals(StageState.ACTIVE to UiText.res(R.string.carplay_stage_wait_bt), s.stage(1))
            for (i in 2..4) assertEquals(StageState.PEND, s.stage(i).first)
            assertEquals(emptyList<DesktopButton>(), s.buttons)
        }
    }

    @Test
    fun autoModeHasNoNameInTheSubtitle() {
        assertEquals(UiText.res(R.string.carplay_home_waiting_auto), DesktopHomeLogic.compute(inp(target = null)).sub)
    }

    @Test
    fun connectingShowsTheCurrentStepInRussianResources() {
        val expected = mapOf(
            CarPlayStep.WIFI to R.string.carplay_step_wifi,
            CarPlayStep.PAIRING to R.string.carplay_step_pairing,
            CarPlayStep.DESKTOP to R.string.home_desk_sub_starting,
        )
        for ((step, res) in expected) {
            val s = DesktopHomeLogic.compute(inp(step = step))
            assertEquals(UiText.res(R.string.home_title_connecting), s.title)
            assertEquals(UiText.res(res), s.sub)
            assertEquals(StageState.ACTIVE to UiText.res(R.string.home_stage_connecting), s.stage(1))
            assertEquals(listOf(DesktopButton.CARPLAY_STOP), s.buttons)
        }
    }

    @Test
    fun runningOnlyOnTheRunningStep() {
        val s = DesktopHomeLogic.compute(inp(step = CarPlayStep.RUNNING, video = "1280×720"))
        assertEquals(DesktopPhase.WORKING, s.phase)
        assertEquals(Tone.OK, s.tone)
        assertEquals(UiText.res(R.string.home_title_ok), s.title)
        assertEquals(UiText.res(R.string.home_desk_sub_ok, "Headswap"), s.sub)
        assertEquals(StageState.DONE to UiText.res(R.string.carplay_stage_wifi), s.stage(1))
        assertEquals(StageState.DONE to UiText.raw("Headswap"), s.stage(2))
        assertEquals(StageState.DONE to UiText.raw("⁦1280×720⁩"), s.stage(3))
        assertEquals(StageState.PAUSE to UiText.res(R.string.home_stage_off), s.stage(4))      // звук по умолчанию выключен
        assertEquals(listOf(DesktopButton.CARPLAY_STOP), s.buttons)
        assertEquals(StageState.DONE to UiText.raw("Wi-Fi"), DesktopHomeLogic.compute(inp(step = CarPlayStep.RUNNING, audio = true)).stage(4))
        // без согласованного размера - размер видео из настроек
        assertEquals(UiText.raw("⁦1920×1080⁩"), DesktopHomeLogic.compute(inp(step = CarPlayStep.RUNNING)).stage(3).second)
        // шаг DESKTOP ещё не «на экране»
        assertEquals(DesktopPhase.WAITING, DesktopHomeLogic.compute(inp(step = CarPlayStep.DESKTOP)).phase)
    }

    @Test
    fun faultShowsReasonAndRetry() {
        val s = DesktopHomeLogic.compute(inp(step = CarPlayStep.PAIRING, fault = CarPlayFault.SETUP_REJECTED))
        assertEquals(DesktopPhase.ERROR, s.phase)
        assertEquals(Tone.ERR, s.tone)
        assertEquals(UiText.res(R.string.carplay_err_title), s.title)
        assertEquals(UiText.res(R.string.carplay_err_setup_rejected), s.sub)
        assertEquals(StageState.ERR to UiText.res(R.string.home_desk_st_error), s.stage(1))
        assertEquals(listOf(DesktopButton.CARPLAY_RETRY), s.buttons)
        // отказ старта сервиса доходит так же
        assertEquals(UiText.res(R.string.carplay_desktop_busy), DesktopHomeLogic.compute(inp(fault = CarPlayFault.DESKTOP_BUSY)).sub)
    }

    @Test
    fun staleStepOfAStoppedServiceIsWaiting() {
        // «Остановить» нажали, а поздняя фаза старой сессии успела записать шаг: сервиса нет - значит ждём
        for (step in listOf(CarPlayStep.WIFI, CarPlayStep.PAIRING, CarPlayStep.DESKTOP, CarPlayStep.RUNNING)) {
            val s = DesktopHomeLogic.compute(inp(step = step, alive = false))
            assertEquals(UiText.res(R.string.home_title_ready), s.title)
            assertEquals(emptyList<DesktopButton>(), s.buttons)
        }
        // ошибка при остановленном сервисе остаётся ошибкой (отказ старта)
        assertEquals(DesktopPhase.ERROR, DesktopHomeLogic.compute(inp(alive = false, fault = CarPlayFault.NO_MAC)).phase)
    }

    @Test
    fun cableSessionBeatsCarPlay() {
        val s = DesktopHomeLogic.compute(inp(running = true, step = CarPlayStep.RUNNING))
        assertEquals(UiText.res(R.string.home_desk_sub_starting), s.sub)
        assertEquals(listOf(DesktopButton.STOP), s.buttons)
    }

    @Test
    fun everyFaultAndStepHasAText() {
        for (f in CarPlayFault.entries) assert(com.yegorkapomidorka.headswap.carplay.CarPlayText.fault(f) != 0)
        for (st in CarPlayStep.entries) assert(com.yegorkapomidorka.headswap.carplay.CarPlayText.step(st) != 0)
    }
}
