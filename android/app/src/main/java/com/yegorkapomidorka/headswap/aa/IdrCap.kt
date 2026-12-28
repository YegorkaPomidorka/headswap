package com.yegorkapomidorka.headswap.aa

/**
 * Настройка «Лимит веса ключевого кадра» (раздел для разработчиков, ADR 0086):
 * для ГУ, которые встают от тяжёлых IDR (Desay G6S h1508, Honda h1235). Работает только там, где кодируем мы
 * (Desktop, перекодирование): IDR больше лимита в ГУ не уходит ([IdrSizeGuard]), IDR больше [cutBytes] режет потолок
 * битрейта, энкодеру ставится минимальный QP I-кадра [I_QP_MIN]. В прямом проброске AA ничего не делает.
 */
enum class IdrCap(val kb: Int) {
    OFF(0), K600(600), K450(450), K300(300), K150(150);

    val bytes: Int get() = kb * 1024

    /** С какого размера IDR заранее режем битрейт: 3/4 лимита. */
    val cutBytes: Int get() = bytes / 4 * 3

    companion object {
        val DEFAULT = OFF
        const val I_QP_MIN = 28
        const val MIN_BPS = 1_500_000

        fun parse(key: String?): IdrCap = values().firstOrNull { it.name == key } ?: DEFAULT
    }
}
