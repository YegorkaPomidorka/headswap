package com.yegorkapomidorka.headswap.link.car

import com.yegorkapomidorka.headswap.carplay.CarPlayStatus
import com.yegorkapomidorka.headswap.carplay.CarPlayStep

/**
 * Какой вариант раздела «По воздуху» показать. CHOOSE - выбор способа; SETUP - «Настройте один раз»; READY - всё задано, этап OFF;
 * STATE - карточка со ступеньками; BOX_WAIT - компактное «Жду бокс». Только CarPlay: CP_NOACT - лаунчер не активирован, CP_PICK - выбор магнитолы.
 */
enum class WlKind { CHOOSE, SETUP, READY, STATE, BOX_WAIT, CP_NOACT, CP_PICK }

enum class WlTitle { WAITING_CAR, CONNECTED, CONNECTING, HOTSPOT_OFF, NO_BOX_WIFI, CP_ERROR }

/** Цвет точки у заголовка: pri / ok / warn. */
enum class WlDot { PRI, OK, WARN }

enum class WlStep { BT_CAR, WIFI_DIRECT, JOIN_CAR_WIFI, HOTSPOT, CAR_IN_NET, BT_BOX, WIFI_BOX, CAR_LIVE, CP_WIFI, CP_PAIRING, CP_DESKTOP }

enum class WlStepState { DONE, ACTIVE, WAIT, ERROR }

enum class WlMain { NONE, PICK_CAR, PICK_BOX, FLASH_BOX, SAVE_NET, WAIT_WIFI, CONNECT_BOX, HOTSPOT_ON, OPEN_WIFI, CP_ACTIVATE, CP_WAIT, CP_RETRY }

/** Обводная кнопка под основной (кроме «Остановить»). */
enum class WlSecondary { NONE, ALREADY_FLASHED, RESTORE_STOCK }

/** Что рисовать. Рисовалка читает только это (плюс имена и тексты, которых здесь нет: устройство, SSID, CarLifeState.wireless). */
data class WlScreen(
    val kind: WlKind,
    val mode: WlMode,
    /** Строка «Машина/Сеть/Бокс запомнены · имя · Забыть». */
    val deviceRow: Boolean = false,
    val title: WlTitle? = null,
    val dot: WlDot = WlDot.PRI,
    val steps: List<Pair<WlStep, WlStepState>> = emptyList(),
    val main: WlMain = WlMain.NONE,
    val stop: Boolean = false,
    /** Бокс прошит, но не выбран: сверху строка «Бокс прошит · имя», шаги короче. */
    val flashedRow: Boolean = false,
    val secondary: WlSecondary = WlSecondary.NONE,
)

/**
 * Что экрану режима CARPLAY известно, кроме выбранного режима: [activated] - рабочий стол активирован и настоящий BT-MAC есть,
 * [chosen] - магнитола выбрана (конкретная или «автоматически»), [alive] - сервис CarPlay поднят, [status] - его шаг и ошибка.
 */
class WlCarPlay(val activated: Boolean, val chosen: Boolean, val alive: Boolean, val status: CarPlayStatus)

/** Чистая логика экрана «По воздуху», без android.*: проверяется JVM-тестами. */
object WlScreenLogic {
    /**
     * [choosing] - человек нажал «Сменить». [deviceSet] - машина (P2P) или бокс (BOX) выбраны, [netSet] - сеть машины задана,
     * [btNear] - Bluetooth запомненной машины на связи (бокс не смотрим: звуковых профилей у него нет), [hotspotUp] - точка доступа телефона включена,
     * [flashed] - бокс прошит нашей прошивкой (`WlModePrefs.flashed()`); смотрим только в режиме BOX, пока бокс не выбран.
     */
    fun screen(
        mode: WlMode,
        choosing: Boolean,
        stage: WlStage,
        deviceSet: Boolean,
        netSet: Boolean,
        btNear: Boolean,
        hotspotUp: Boolean,
        flashed: Boolean = false,
        carPlay: WlCarPlay? = null,
    ): WlScreen {
        if (mode == WlMode.NONE || choosing) return WlScreen(WlKind.CHOOSE, mode)
        if (mode == WlMode.CARPLAY) return carPlayScreen(carPlay ?: WlCarPlay(false, false, false, CarPlayStatus()))
        val off = stage == WlStage.OFF
        val up = stage == WlStage.UP
        // звено между телефоном и машиной: группа Wi-Fi Direct, сеть машины
        val link = when (stage) {
            WlStage.LINK, WlStage.UP -> WlStepState.DONE
            WlStage.WAIT -> WlStepState.ACTIVE
            else -> WlStepState.WAIT
        }
        val live = if (up) WlStepState.DONE else WlStepState.WAIT
        val waiting = if (up) WlTitle.CONNECTED else WlTitle.WAITING_CAR
        val dot = if (up) WlDot.OK else WlDot.PRI
        fun state(title: WlTitle, steps: List<Pair<WlStep, WlStepState>>, d: WlDot = dot, main: WlMain = WlMain.NONE) =
            WlScreen(WlKind.STATE, mode, deviceRow = mode != WlMode.HOTSPOT, title = title, dot = d, steps = steps, main = main, stop = true)
        return when (mode) {
            WlMode.P2P -> when {
                !deviceSet -> WlScreen(WlKind.SETUP, mode, main = WlMain.PICK_CAR)
                off -> WlScreen(WlKind.READY, mode, deviceRow = true, main = WlMain.WAIT_WIFI)
                else -> state(waiting, listOf(
                    WlStep.BT_CAR to if (btNear) WlStepState.DONE else WlStepState.WAIT,
                    WlStep.WIFI_DIRECT to link,
                    WlStep.CAR_LIVE to live,
                ))
            }
            WlMode.CAR_WIFI -> when {
                !netSet -> WlScreen(WlKind.SETUP, mode, main = WlMain.SAVE_NET)
                off -> WlScreen(WlKind.READY, mode, deviceRow = true, main = WlMain.WAIT_WIFI)
                else -> state(waiting, listOf(WlStep.JOIN_CAR_WIFI to link, WlStep.CAR_LIVE to live))
            }
            WlMode.HOTSPOT -> when {
                off -> WlScreen(WlKind.SETUP, mode, main = WlMain.WAIT_WIFI)
                hotspotUp || up -> state(waiting, listOf(
                    WlStep.HOTSPOT to WlStepState.DONE,
                    WlStep.CAR_IN_NET to if (up) WlStepState.DONE else WlStepState.ACTIVE,
                    WlStep.CAR_LIVE to live,
                ))
                else -> state(WlTitle.HOTSPOT_OFF, listOf(
                    WlStep.HOTSPOT to WlStepState.ERROR,
                    WlStep.CAR_IN_NET to WlStepState.WAIT,
                    WlStep.CAR_LIVE to WlStepState.WAIT,
                ), WlDot.WARN, WlMain.HOTSPOT_ON)
            }
            else -> when {      // BOX
                !deviceSet && !flashed -> WlScreen(WlKind.SETUP, mode, main = WlMain.FLASH_BOX, secondary = WlSecondary.ALREADY_FLASHED)
                !deviceSet -> WlScreen(WlKind.SETUP, mode, main = WlMain.PICK_BOX, flashedRow = true, secondary = WlSecondary.RESTORE_STOCK)
                stage == WlStage.OFF || stage == WlStage.WAIT -> WlScreen(
                    WlKind.BOX_WAIT, mode, deviceRow = true,
                    main = if (off) WlMain.CONNECT_BOX else WlMain.NONE, stop = !off,
                )
                stage == WlStage.NO_LINK -> state(WlTitle.NO_BOX_WIFI, listOf(
                    WlStep.BT_BOX to WlStepState.DONE,
                    WlStep.WIFI_BOX to WlStepState.ERROR,
                    WlStep.CAR_LIVE to WlStepState.WAIT,
                ), WlDot.WARN, WlMain.OPEN_WIFI)
                else -> state(if (up) WlTitle.CONNECTED else WlTitle.CONNECTING, listOf(
                    WlStep.BT_BOX to WlStepState.DONE,
                    WlStep.WIFI_BOX to WlStepState.DONE,
                    WlStep.CAR_LIVE to if (up) WlStepState.DONE else WlStepState.ACTIVE,
                ))
            }
        }
    }

    /** CarPlay: нет активации - выбор магнитолы - «Ждать машину» - карточка шагов (она же с ошибкой и кнопкой «Повторить»). */
    private fun carPlayScreen(cp: WlCarPlay): WlScreen {
        val mode = WlMode.CARPLAY
        val st = cp.status
        return when {
            !cp.activated -> WlScreen(WlKind.CP_NOACT, mode, main = WlMain.CP_ACTIVATE)
            !cp.chosen -> WlScreen(WlKind.CP_PICK, mode)
            st.fault == null && !cp.alive -> WlScreen(WlKind.READY, mode, deviceRow = true, main = WlMain.CP_WAIT)
            else -> {
                val failed = st.fault != null
                val order = listOf(CarPlayStep.BT, CarPlayStep.WIFI, CarPlayStep.PAIRING, CarPlayStep.DESKTOP)
                // IDLE при живом сервисе = ждём Bluetooth; RUNNING = все четыре готовы
                val at = if (st.step == CarPlayStep.RUNNING) order.size else maxOf(order.indexOf(st.step), 0)
                val steps = listOf(WlStep.BT_CAR, WlStep.CP_WIFI, WlStep.CP_PAIRING, WlStep.CP_DESKTOP).mapIndexed { i, step ->
                    step to when {
                        i < at -> WlStepState.DONE
                        i == at -> if (failed) WlStepState.ERROR else WlStepState.ACTIVE
                        else -> WlStepState.WAIT
                    }
                }
                val title = when {
                    failed -> WlTitle.CP_ERROR
                    st.step == CarPlayStep.RUNNING -> WlTitle.CONNECTED
                    at == 0 -> WlTitle.WAITING_CAR
                    else -> WlTitle.CONNECTING
                }
                val dot = if (failed) WlDot.WARN else if (st.step == CarPlayStep.RUNNING) WlDot.OK else WlDot.PRI
                WlScreen(
                    WlKind.STATE, mode, deviceRow = true, title = title, dot = dot, steps = steps,
                    main = if (failed) WlMain.CP_RETRY else WlMain.NONE, stop = cp.alive,
                )
            }
        }
    }

    /** Нужен ли ответ [CarBtState.check] для этого экрана: иначе Bluetooth не опрашиваем. */
    fun needsBt(mode: WlMode, deviceSet: Boolean, stage: WlStage): Boolean = deviceSet && when (mode) {
        WlMode.P2P -> stage != WlStage.OFF
        else -> false
    }
}
