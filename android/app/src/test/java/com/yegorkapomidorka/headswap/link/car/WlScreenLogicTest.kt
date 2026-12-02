package com.yegorkapomidorka.headswap.link.car

import com.yegorkapomidorka.headswap.carplay.CarPlayFault
import com.yegorkapomidorka.headswap.carplay.CarPlayStatus
import com.yegorkapomidorka.headswap.carplay.CarPlayStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WlScreenLogicTest {
    private fun screen(
        mode: WlMode, stage: WlStage = WlStage.OFF, choosing: Boolean = false, device: Boolean = false,
        net: Boolean = false, bt: Boolean = false, hotspot: Boolean = false, flashed: Boolean = false,
    ) = WlScreenLogic.screen(mode, choosing, stage, device, net, bt, hotspot, flashed)

    @Test
    fun chooseWhenNoModeOrChanging() {
        assertEquals(WlKind.CHOOSE, screen(WlMode.NONE).kind)
        assertEquals(WlKind.CHOOSE, screen(WlMode.P2P, choosing = true, device = true).kind)
    }

    @Test
    fun p2pFlow() {
        assertEquals(WlMain.PICK_CAR, screen(WlMode.P2P).main)
        val ready = screen(WlMode.P2P, device = true)
        assertEquals(WlKind.READY, ready.kind)
        assertEquals(WlMain.WAIT_WIFI, ready.main)
        val wait = screen(WlMode.P2P, WlStage.WAIT, device = true, bt = true)
        assertEquals(WlTitle.WAITING_CAR, wait.title)
        assertEquals(
            listOf(WlStep.BT_CAR to WlStepState.DONE, WlStep.WIFI_DIRECT to WlStepState.ACTIVE, WlStep.CAR_LIVE to WlStepState.WAIT),
            wait.steps,
        )
        assertTrue(wait.stop)
        val up = screen(WlMode.P2P, WlStage.UP, device = true)
        assertEquals(WlTitle.CONNECTED, up.title)
        assertEquals(WlDot.OK, up.dot)
        assertEquals(WlStepState.WAIT, up.steps[0].second)      // BT не отвечал: ступенька ждёт, сессия от этого не страдает
        assertEquals(WlStepState.DONE, up.steps[2].second)
    }

    @Test
    fun carWifiNeedsNetThenWaits() {
        assertEquals(WlMain.SAVE_NET, screen(WlMode.CAR_WIFI).main)
        assertEquals(WlKind.READY, screen(WlMode.CAR_WIFI, net = true).kind)
        val link = screen(WlMode.CAR_WIFI, WlStage.LINK, net = true)
        assertEquals(listOf(WlStep.JOIN_CAR_WIFI to WlStepState.DONE, WlStep.CAR_LIVE to WlStepState.WAIT), link.steps)
        assertTrue(link.deviceRow)
    }

    @Test
    fun hotspotShowsOffUntilSessionUp() {
        assertEquals(WlKind.SETUP, screen(WlMode.HOTSPOT).kind)
        assertEquals(WlMain.WAIT_WIFI, screen(WlMode.HOTSPOT).main)
        val off = screen(WlMode.HOTSPOT, WlStage.WAIT)
        assertEquals(WlTitle.HOTSPOT_OFF, off.title)
        assertEquals(WlDot.WARN, off.dot)
        assertEquals(WlStepState.ERROR, off.steps[0].second)
        assertEquals(WlMain.HOTSPOT_ON, off.main)
        assertTrue(off.stop)
        val on = screen(WlMode.HOTSPOT, WlStage.WAIT, hotspot = true)
        assertEquals(WlTitle.WAITING_CAR, on.title)
        assertEquals(WlStepState.ACTIVE, on.steps[1].second)
        assertFalse(on.deviceRow)
        // сессия идёт - точка по определению включена, даже если определить не вышло
        assertEquals(WlTitle.CONNECTED, screen(WlMode.HOTSPOT, WlStage.UP).title)
    }

    @Test
    fun boxFlow() {
        assertEquals(WlMain.PICK_BOX, screen(WlMode.BOX, flashed = true).main)
        val idle = screen(WlMode.BOX, device = true)
        assertEquals(WlKind.BOX_WAIT, idle.kind)
        assertFalse(idle.stop)
        assertEquals(WlMain.CONNECT_BOX, idle.main)      // без оглядки на Bluetooth: у бокса нет звуковых профилей
        assertEquals(WlMain.CONNECT_BOX, screen(WlMode.BOX, device = true, bt = true).main)
        val wait = screen(WlMode.BOX, WlStage.WAIT, device = true, bt = true)
        assertEquals(WlMain.NONE, wait.main)
        assertTrue(wait.stop)
        val link = screen(WlMode.BOX, WlStage.LINK, device = true)
        assertEquals(WlTitle.CONNECTING, link.title)
        assertEquals(WlStepState.ACTIVE, link.steps[2].second)
        assertEquals(WlTitle.CONNECTED, screen(WlMode.BOX, WlStage.UP, device = true).title)
        val stuck = screen(WlMode.BOX, WlStage.NO_LINK, device = true)
        assertEquals(WlTitle.NO_BOX_WIFI, stuck.title)
        assertEquals(WlStepState.ERROR, stuck.steps[1].second)
        assertEquals(WlMain.OPEN_WIFI, stuck.main)
        assertTrue(stuck.stop)
    }

    @Test
    fun boxRowsAbc() {
        // А: не прошит, бокс не выбран
        val a = screen(WlMode.BOX)
        assertEquals(WlKind.SETUP, a.kind)
        assertEquals(WlMain.FLASH_BOX, a.main)
        assertEquals(WlSecondary.ALREADY_FLASHED, a.secondary)
        assertFalse(a.flashedRow)
        // Б: прошит, не выбран
        val b = screen(WlMode.BOX, flashed = true)
        assertEquals(WlKind.SETUP, b.kind)
        assertEquals(WlMain.PICK_BOX, b.main)
        assertEquals(WlSecondary.RESTORE_STOCK, b.secondary)
        assertTrue(b.flashedRow)
        // В: выбран, как раньше, без обводной кнопки и строки «прошит»
        for (f in listOf(false, true)) {
            val c = screen(WlMode.BOX, device = true, flashed = f)
            assertEquals(WlKind.BOX_WAIT, c.kind)
            assertEquals(WlSecondary.NONE, c.secondary)
            assertFalse(c.flashedRow)
        }
        // прошитость важна только в режиме BOX
        assertEquals(WlSecondary.NONE, screen(WlMode.P2P, flashed = true).secondary)
        assertEquals(WlMain.PICK_CAR, screen(WlMode.P2P, flashed = true).main)
    }

    @Test
    fun btAskedOnlyWhereShown() {
        assertTrue(WlScreenLogic.needsBt(WlMode.P2P, true, WlStage.WAIT))
        assertFalse(WlScreenLogic.needsBt(WlMode.P2P, true, WlStage.OFF))
        assertFalse(WlScreenLogic.needsBt(WlMode.BOX, true, WlStage.OFF))
        assertFalse(WlScreenLogic.needsBt(WlMode.BOX, true, WlStage.WAIT))
        assertFalse(WlScreenLogic.needsBt(WlMode.HOTSPOT, true, WlStage.WAIT))
    }

    private fun cp(
        activated: Boolean = true, chosen: Boolean = true, alive: Boolean = false,
        step: CarPlayStep = CarPlayStep.IDLE, fault: CarPlayFault? = null,
    ) = WlScreenLogic.screen(
        WlMode.CARPLAY, false, WlStage.OFF, false, false, false, false,
        carPlay = WlCarPlay(activated, chosen, alive, CarPlayStatus(step, fault)),
    )

    @Test
    fun carPlayNeedsActivationThenMagnitolaThenWaits() {
        val noAct = cp(activated = false, chosen = false)
        assertEquals(WlKind.CP_NOACT, noAct.kind)
        assertEquals(WlMain.CP_ACTIVATE, noAct.main)
        val pick = cp(chosen = false)
        assertEquals(WlKind.CP_PICK, pick.kind)
        assertFalse(pick.deviceRow)
        val ready = cp()
        assertEquals(WlKind.READY, ready.kind)
        assertEquals(WlMain.CP_WAIT, ready.main)
        assertTrue(ready.deviceRow)
        assertFalse(ready.stop)
    }

    @Test
    fun carPlayModeIsNeverACarLifeScreen() {
        // без данных о CarPlay (старые вызовы) режим не превращается в бокс/Wi-Fi Direct
        val s = WlScreenLogic.screen(WlMode.CARPLAY, false, WlStage.OFF, true, true, true, true, true)
        assertEquals(WlKind.CP_NOACT, s.kind)
        assertEquals(WlMain.CP_ACTIVATE, s.main)
        // выбор способа тоже работает в CARPLAY
        assertEquals(WlKind.CHOOSE, WlScreenLogic.screen(WlMode.CARPLAY, true, WlStage.OFF, false, false, false, false).kind)
        assertFalse(WlScreenLogic.needsBt(WlMode.CARPLAY, true, WlStage.WAIT))
    }

    @Test
    fun carPlayStepsFollowServiceStep() {
        val bt = cp(alive = true, step = CarPlayStep.BT)
        assertEquals(WlTitle.WAITING_CAR, bt.title)
        assertEquals(
            listOf(WlStep.BT_CAR to WlStepState.ACTIVE, WlStep.CP_WIFI to WlStepState.WAIT, WlStep.CP_PAIRING to WlStepState.WAIT, WlStep.CP_DESKTOP to WlStepState.WAIT),
            bt.steps,
        )
        assertTrue(bt.stop)
        val pairing = cp(alive = true, step = CarPlayStep.PAIRING)
        assertEquals(WlTitle.CONNECTING, pairing.title)
        assertEquals(
            listOf(WlStepState.DONE, WlStepState.DONE, WlStepState.ACTIVE, WlStepState.WAIT),
            pairing.steps.map { it.second },
        )
        val on = cp(alive = true, step = CarPlayStep.RUNNING)
        assertEquals(WlTitle.CONNECTED, on.title)
        assertEquals(WlDot.OK, on.dot)
        assertTrue(on.steps.all { it.second == WlStepState.DONE })
    }

    @Test
    fun carPlayFaultMarksFailedStepAndOffersRetry() {
        val failed = cp(alive = true, step = CarPlayStep.WIFI, fault = CarPlayFault.WIFI_JOIN_FAILED)
        assertEquals(WlTitle.CP_ERROR, failed.title)
        assertEquals(WlDot.WARN, failed.dot)
        assertEquals(WlStepState.ERROR, failed.steps[1].second)
        assertEquals(WlMain.CP_RETRY, failed.main)
        assertTrue(failed.stop)
        // отказ старта: сервиса нет, остановить нечего, повторить можно
        val refused = cp(alive = false, fault = CarPlayFault.DESKTOP_BUSY)
        assertEquals(WlKind.STATE, refused.kind)
        assertEquals(WlMain.CP_RETRY, refused.main)
        assertFalse(refused.stop)
        assertEquals(WlStepState.ERROR, refused.steps[0].second)
    }
}
