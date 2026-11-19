package com.yegorkapomidorka.headswap.launcher

/**
 * Сколько держать значок голоса на ГУ (MODULE_STATUS VR=1) после кнопки голоса со скрытой Алисой.
 * Honda 20772104 по VR=1 ставит свою BT-музыку на паузу, по VR=0 снимает с паузы. Раньше VR=0 уходил через
 * фиксированные 10 с, а панель Алисы стартует 3–12 с: музыка включалась, пока Алиса слушала маршрут (h1292, h990).
 * Теперь VR=0 - когда Алиса затихла ([QUIET_MS] без слушаю/думаю/говорю), [NO_START_MS] - если так и не начала,
 * [MAX_MS] - потолок. Чистая логика, время в мс.
 */
object VoiceHold {
    /** Тишина после ответа: уточняющий вопрос Алиса открывает через ~1,7 с после речи (лог h1292 11:24:45). */
    const val QUIET_MS = 3_000L
    /** Алиса так и не начала слушать: в логе h1292 первый микрофон через 12,5 с после кнопки. */
    const val NO_START_MS = 20_000L
    const val MAX_MS = 60_000L

    /**
     * [elapsedMs] - от кнопки голоса, [active] - Алиса уже слушала/думала/говорила, [quietMs] - сколько плашка
     * подряд в HIDDEN (0, если не в HIDDEN).
     */
    fun release(elapsedMs: Long, active: Boolean, quietMs: Long): Boolean = when {
        elapsedMs >= MAX_MS -> true
        active -> quietMs >= QUIET_MS
        else -> elapsedMs >= NO_START_MS
    }
}
