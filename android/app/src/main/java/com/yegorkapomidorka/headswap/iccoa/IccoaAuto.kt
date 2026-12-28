package com.yegorkapomidorka.headswap.iccoa

/** Автоподключение к знакомой машине при открытии приложения (ADR 0109). Без Android: проверяется тестами. */
object IccoaAuto {
    /** «Стоп» пользователя держится столько: иначе следующее открытие приложения сразу подключило бы машину обратно. */
    const val STOP_MUTE_MS = 10 * 60_000L

    /** Когда нажали «Стоп» (elapsedRealtime); 0 — не нажимали или потом подключились кнопкой. */
    @Volatile var stoppedAt = 0L

    /** [knowsCar] — есть ключ хоть одной машины, [bridgeAlive] — сервис уже работает: идущее подключение не трогаем. */
    fun wanted(knowsCar: Boolean, permitted: Boolean, bridgeAlive: Boolean, now: Long, stoppedAt: Long = this.stoppedAt): Boolean =
        knowsCar && permitted && !bridgeAlive && (stoppedAt == 0L || now - stoppedAt >= STOP_MUTE_MS)
}
