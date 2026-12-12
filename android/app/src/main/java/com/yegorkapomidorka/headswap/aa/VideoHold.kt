package com.yegorkapomidorka.headswap.aa

/**
 * Линия задержки видеокадров. ГУ играет звук со своим буфером (на Vezel около 1 с), поэтому, пока на экране играет видео,
 * кадры придерживаются на [delayMs] и картинка совпадает со звуком. По касанию придержанное выбрасывается: тач живой.
 * Чистая логика без нитей и часов; не потокобезопасна, замок держит вызывающий (монитор ядра в onEncoderFrame).
 * Отдельной нити выпуска нет: кадры энкодера идут и на статичном экране (повтор кадра каждые 100 мс).
 */
class VideoHold {
    private class Frame(val data: ByteArray, val at: Long)

    private val q = ArrayDeque<Frame>()

    /** Текущая задержка; 0 и пустая линия = кадры идут мимо. */
    var delayMs = 0L

    val size: Int get() = q.size

    /** true = кадр взят в линию; false = отправлять сразу. */
    fun hold(data: ByteArray, now: Long): Boolean {
        if (delayMs <= 0 && q.isEmpty()) return false
        q.addLast(Frame(data, now))
        return true
    }

    /** Кадр, которому пора уходить, или null. */
    fun due(now: Long): ByteArray? {
        val f = q.firstOrNull() ?: return null
        if (now - f.at < delayMs) return null
        q.removeFirst()
        return f.data
    }

    /** Картинка нужна сейчас: снять задержку и выбросить придержанное. Если кадры были, вызывающий ждёт ключевой. */
    fun drop(): Int {
        delayMs = 0
        val n = q.size
        q.clear()
        return n
    }

    companion object {
        /** Сколько экран не трогают, прежде чем придерживать снова. */
        const val QUIET_MS = 2500L

        /** Придерживаем, только если задержка настроена, на экране играет видео и экран не трогают. */
        fun target(configMs: Int, playing: Boolean, lastTouchAt: Long, now: Long): Long =
            if (configMs > 0 && playing && now - lastTouchAt >= QUIET_MS) configMs.toLong() else 0L
    }
}
