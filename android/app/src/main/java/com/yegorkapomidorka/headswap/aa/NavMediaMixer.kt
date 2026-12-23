package com.yegorkapomidorka.headswap.aa

/**
 * Подсказки навигатора в MEDIA для ГУ, что молчит на TTS (AaBridge.huNavInMedia, ADR 0090): речь AA (16 кГц моно) поднимается до 48 кГц стерео
 * и либо подмешивается в идущую музыку ([mixInto], музыка под голосом приглушается до [DUCK]), либо отдаётся отдельно
 * как MEDIA ([drain]), когда музыки нет. Подъём ×3 линейный: для речи до 8 кГц хватает, состояние между пакетами живёт.
 * PCM 16 бит LE. Не потокобезопасен: зовётся под замком AaBridge.
 */
class NavMediaMixer {
    private var buf = ShortArray(0)   // ожидающая речь, 48 кГц стерео (L, R подряд)
    private var len = 0               // занято сэмплов (кадров × 2)
    private var last = 0              // последний входной сэмпл: интерполяция через границу пакетов

    /** Кадров речи (48 кГц) ждёт микширования. */
    val pendingFrames: Int get() = len / 2

    fun push(pcm16kMono: ByteArray) {
        val n = pcm16kMono.size / 2
        if (n == 0) return
        ensure(len + n * 6)
        var o = len
        for (i in 0 until n) {
            val s = (pcm16kMono[2 * i].toInt() and 0xFF) or (pcm16kMono[2 * i + 1].toInt() shl 8)
            for (k in 1..3) {
                val v = (last + (s - last) * k / 3).toShort()
                buf[o++] = v
                buf[o++] = v
            }
            last = s
        }
        len = o
    }

    /** Подмешать ожидающую речь в начало [media] (48 кГц стерео) на месте; музыку под речью приглушить. */
    fun mixInto(media: ByteArray) {
        val frames = minOf(media.size / 4, pendingFrames)
        for (i in 0 until frames * 2) {
            val p = i * 2
            val m = ((media[p].toInt() and 0xFF) or (media[p + 1].toInt() shl 8)).toShort().toInt()
            val v = (m * DUCK + buf[i]).toInt().coerceIn(-32768, 32767)
            media[p] = v.toByte()
            media[p + 1] = (v shr 8).toByte()
        }
        consume(frames * 2)
    }

    /** Вся ожидающая речь как отдельный PCM 48 кГц стерео (музыки нет). */
    fun drain(): ByteArray {
        val out = ByteArray(len * 2)
        for (i in 0 until len) {
            out[2 * i] = buf[i].toByte()
            out[2 * i + 1] = (buf[i].toInt() shr 8).toByte()
        }
        len = 0
        return out
    }

    fun clear() {
        len = 0
        last = 0
    }

    private fun consume(n: Int) {
        System.arraycopy(buf, n, buf, 0, len - n)
        len -= n
    }

    private fun ensure(cap: Int) {
        if (buf.size < cap) buf = buf.copyOf(maxOf(cap, buf.size * 2))
    }

    companion object {
        /** Громкость музыки под подсказкой (как приглушение ГУ под навигатор). */
        const val DUCK = 0.3f
    }
}
