package com.yegorkapomidorka.headswap.carplay

/** Где сессия сейчас, для UI. IDLE - ничего не идёт. Порядок = порядок ступенек. */
enum class CarPlayStep { IDLE, BT, WIFI, PAIRING, DESKTOP, RUNNING }

/** Почему не вышло. UI подбирает русский текст по виду; сырой текст ядра остаётся только в логе `CARPLAY`. */
enum class CarPlayFault {
    BT_UNAVAILABLE, WIFI_JOIN_FAILED, WIFI_LOST, NOT_IN_CAR_WIFI, SETUP_REJECTED, SCREEN_FAILED, SCREEN_LOST, STREAM_ENDED,
    AUDIO_INCOMPATIBLE,

    // отказы старта ставит сервис приложения, ядро их не шлёт
    NEED_ACTIVATION, DESKTOP_BUSY, NO_MAC,
}

/**
 * Каждое место, где ядро или хост сообщают о ходе сессии (бывшие китайские строки `phase(...)`). Шаг или ошибка - ровно одно:
 * по ним UI не разбирает текст. Новое место - новая запись, `when` по ним без `else` не даст забыть отображение.
 */
enum class CarPlayPhase(val step: CarPlayStep? = null, val fault: CarPlayFault? = null) {
    CANCELLED(CarPlayStep.IDLE),
    DISCONNECTED(CarPlayStep.IDLE),
    BT_READY(CarPlayStep.BT),
    BT_CONNECTED(CarPlayStep.WIFI),
    WIFI_CREDENTIALS(CarPlayStep.WIFI),
    WIFI_JOINING(CarPlayStep.WIFI),
    WIFI_JOINED(CarPlayStep.WIFI),
    MDNS_RESOLVE(CarPlayStep.PAIRING),
    PAIRING(CarPlayStep.PAIRING),
    PLAIN_SESSION(CarPlayStep.PAIRING),
    PAIRED_SETUP(CarPlayStep.PAIRING),
    SCREEN_START(CarPlayStep.DESKTOP),

    /** Первый ключевой кадр реально ушёл в порт данных ГУ: единственный признак «на экране», его даёт [FirstFrameGate]. */
    STREAMING(CarPlayStep.RUNNING),

    BT_UNAVAILABLE(fault = CarPlayFault.BT_UNAVAILABLE),
    WIFI_JOIN_FAILED(fault = CarPlayFault.WIFI_JOIN_FAILED),
    WIFI_LOST(fault = CarPlayFault.WIFI_LOST),
    NOT_IN_CAR_WIFI(fault = CarPlayFault.NOT_IN_CAR_WIFI),
    SETUP_REJECTED(fault = CarPlayFault.SETUP_REJECTED),
    SCREEN_FAILED(fault = CarPlayFault.SCREEN_FAILED),
    SCREEN_LOST(fault = CarPlayFault.SCREEN_LOST),
    STREAM_ENDED(fault = CarPlayFault.STREAM_ENDED),
    AUDIO_DISABLED(fault = CarPlayFault.AUDIO_INCOMPATIBLE),
    AUDIO_PROFILE_REJECTED(fault = CarPlayFault.AUDIO_INCOMPATIBLE),
}

/** Состояние для UI: шаг и ошибка. Ошибка держится, пока не придёт следующий шаг. */
data class CarPlayStatus(val step: CarPlayStep = CarPlayStep.IDLE, val fault: CarPlayFault? = null) {
    fun after(phase: CarPlayPhase): CarPlayStatus = when {
        phase.fault != null -> copy(fault = phase.fault)
        phase.step != null -> CarPlayStatus(phase.step)
        else -> this
    }
}

/**
 * Один раз сообщает [onFirst], когда ключевой кадр действительно ушёл: счётчик отправленных кадров вырос именно на этом
 * вызове (отправитель пишет в сокет и только потом считает, при ошибке записи счётчик стоит). Конфиг (SPS/PPS) не в счёт.
 */
class FirstFrameGate(private val onFirst: () -> Unit) {
    @Volatile private var fired = false

    fun onFrame(keyFrame: Boolean, sentBefore: Long, sentAfter: Long) {
        if (fired || !keyFrame || sentAfter <= sentBefore) return
        fired = true
        onFirst()
    }
}
