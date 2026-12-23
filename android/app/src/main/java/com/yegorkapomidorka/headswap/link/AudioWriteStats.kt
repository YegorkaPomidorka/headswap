package com.yegorkapomidorka.headswap.link

/**
 * Посекундная сводка записи звука в транспорт: сколько байт музыки и голоса ушло за окно и сколько пакет ждал в очереди.
 * Байты против длины окна показывают, идёт ли звук быстрее реального времени (48 кГц стерео = 192000 Б/с).
 * Зовётся только из нити писателя.
 */
class AudioWriteStats(private val windowMs: Long = 1000) {
    private val bytes = LongArray(2)
    private val packets = IntArray(2)
    private val maxWait = LongArray(2)
    private var windowAt = -1L

    /** [voice] = канал TTS, иначе музыка. Возвращает строку лога, когда окно закрылось, иначе null. */
    fun onWrite(voice: Boolean, size: Int, waitMs: Long, now: Long, stale: Int, queue: Int): String? {
        if (windowAt < 0) windowAt = now
        val i = if (voice) 1 else 0
        bytes[i] += size
        packets[i]++
        if (waitMs > maxWait[i]) maxWait[i] = waitMs
        if (now - windowAt < windowMs) return null
        val line = "звук: за ${now - windowAt} мс музыка ${bytes[0]} Б/${packets[0]} пак, ждала до ${maxWait[0]} мс; " +
            "голос ${bytes[1]} Б/${packets[1]} пак, ждал до ${maxWait[1]} мс; устаревших отброшено $stale, очередь $queue"
        bytes.fill(0)
        packets.fill(0)
        maxWait.fill(0)
        windowAt = now
        return line
    }
}
