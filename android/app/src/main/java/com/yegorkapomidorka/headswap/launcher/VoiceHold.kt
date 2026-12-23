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

    /**
     * Когда снимать VR=1 с ГУ. [shortHold] - Honda 20772104 со звуком по BT: пока VR=1, ГУ глушит BT, а Алиса говорит
     * по нему же, поэтому VR=0 сразу, как Алиса начала; музыку, которую ГУ включит по VR=0, держит [MusicGuard].
     * Иначе как до h1292 - через [LEGACY_VR_MS].
     */
    fun releaseVr(elapsedMs: Long, active: Boolean, quietMs: Long, shortHold: Boolean): Boolean =
        if (shortHold) active || elapsedMs >= SHORT_VR_MS || release(elapsedMs, active, quietMs) else elapsedMs >= LEGACY_VR_MS

    /** Остальные ГУ и телефоны: значок голоса на 10 с, как до h1292. */
    const val LEGACY_VR_MS = 10_000L

    /**
     * Honda со звуком по BT: VR=1 только чтобы ГУ не показало тост, VR=0 почти сразу. ГУ на VR=0 даёт AVRCP play через
     * 1-2 с - пусть он придёт и встанет на паузу до того, как Алиса возьмёт фокус, иначе музыка его отнимет (h1292 test5).
     */
    const val SHORT_VR_MS = 500L

    /** Повторное нажатие, пока Алиса ещё не начала и [NO_START_MS] не вышло: перезапуск только сбил бы ей старт (h1292). */
    fun ignoreRepeat(elapsedMs: Long, active: Boolean): Boolean = !active && elapsedMs < NO_START_MS
}
