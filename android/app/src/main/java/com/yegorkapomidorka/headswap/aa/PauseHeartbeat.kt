package com.yegorkapomidorka.headswap.aa

import com.yegorkapomidorka.headswap.R

/**
 * Настройка «Heartbeat на паузе видео» (раздел для разработчиков): что слать, пока видео на паузе (VIDEO_ENCODER_PAUSE).
 * Авто = VIDEO_HEARTBEAT раз в 100 мс только для ГУ из списка (VW CNS3 и др., h1668), иначе пустой VIDEO_DATA раз в 2 с.
 * Всегда = heartbeat для любой ГУ, Выключен = только старый пустой VIDEO_DATA. Сессия читает значение на каждом тике паузы.
 */
enum class PauseHeartbeat(val titleRes: Int) {
    AUTO(R.string.pause_heartbeat_auto),
    ON(R.string.pause_heartbeat_on),
    OFF(R.string.pause_heartbeat_off);

    companion object {
        val DEFAULT = AUTO

        /** По имени из prefs; неизвестное/пустое = по умолчанию. */
        fun parse(key: String?): PauseHeartbeat = values().firstOrNull { it.name == key } ?: DEFAULT

        /** Слать ли heartbeat: [auto] — решение по списку ГУ, нужно только в режиме Авто. */
        fun on(mode: PauseHeartbeat, auto: Boolean): Boolean = when (mode) {
            ON -> true
            OFF -> false
            AUTO -> auto
        }
    }
}
