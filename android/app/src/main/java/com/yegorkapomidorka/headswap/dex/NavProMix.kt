package com.yegorkapomidorka.headswap.dex

/**
 * Яндекс Про (ADR 0098): складывает PCM16 стерео навигационного микса и микса Про, Про с усилением [gain].
 * Оба микса loopback и идут в реальном времени (в паузах отдают тишину), поэтому выдаём общую длину;
 * отстающий больше [maxLagBytes] считаем молчащим, чтобы звук другого не застрял.
 * Перегруз мягко прижимается к краю, а не режется.
 */
internal class NavProMix(private val gain: Float, private val maxLagBytes: Int = 48_000 * 4 / 4) {
    private var nav = ByteArray(0)
    private var pro = ByteArray(0)

    /** Пик Про до усиления с последнего [takeProPeak], 0..1. */
    private var proPeak = 0

    fun push(navPcm: ByteArray?, proPcm: ByteArray?): ByteArray {
        if (navPcm != null && navPcm.isNotEmpty()) nav += navPcm
        if (proPcm != null && proPcm.isNotEmpty()) pro += proPcm
        var n = minOf(nav.size, pro.size)
        if (n == 0 && maxOf(nav.size, pro.size) > maxLagBytes) n = maxOf(nav.size, pro.size)
        n -= n % 4
        if (n == 0) return ByteArray(0)
        val out = ByteArray(n)
        var i = 0
        while (i < n) {
            val a = if (i + 1 < nav.size) sample(nav, i) else 0
            val p = if (i + 1 < pro.size) sample(pro, i) else 0
            val ap = if (p < 0) -p else p
            if (ap > proPeak) proPeak = ap
            val v = soft(a + p * gain)
            out[i] = v.toByte()
            out[i + 1] = (v shr 8).toByte()
            i += 2
        }
        nav = if (nav.size > n) nav.copyOfRange(n, nav.size) else ByteArray(0)
        pro = if (pro.size > n) pro.copyOfRange(n, pro.size) else ByteArray(0)
        return out
    }

    fun takeProPeak(): Float = (proPeak / 32768f).also { proPeak = 0 }

    private fun sample(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or (b[i + 1].toInt() shl 8)

    companion object {
        private const val KNEE = 24_000f
        private const val ROOM = 32_767f - KNEE

        /** До колена линейно, дальше асимптотически к 32767. */
        fun soft(x: Float): Int {
            val a = if (x < 0) -x else x
            val y = if (a <= KNEE) a else KNEE + ROOM * (a - KNEE) / (a - KNEE + ROOM)
            return (if (x < 0) -y else y).toInt()
        }
    }
}
