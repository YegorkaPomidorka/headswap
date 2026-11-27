package com.yegorkapomidorka.headswap.aa

/**
 * Лимит веса ключевого кадра ([IdrCap], «Для разработчиков»; h1235 Honda, h1508 Desay G6S): ГУ встаёт или сбрасывает
 * USB после IDR ≥ ~600 КБ, битрейт размер IDR не держит. IDR больше [limit] в ГУ не уходит: запрашиваем новый,
 * P-кадры без опорного IDR выбрасываем, пока не придёт IDR, который влезает. [limit] 0 = выключено.
 * Клапан: битрейт уже на полу и [valveAfter] IDR подряд выброшены - следующий большой пропускаем, иначе вечный стоп.
 */
class IdrSizeGuard(@Volatile var limit: Int, private val valveAfter: Int = VALVE_AFTER) {
    enum class Verdict { SEND, SEND_VALVE, DROP_REQUEST_IDR, DROP }

    private var waiting = false
    private var droppedIdr = 0

    /** Сколько P-кадров выброшено за последний режим ожидания; читать сразу после выхода из него. */
    var lastDroppedP = 0
        private set
    private var droppedP = 0

    /** true, если предыдущее решение вывело из режима ожидания (пришёл IDR, который влез, или сработал клапан). */
    var justRecovered = false
        private set

    fun decide(size: Int, idr: Boolean, atFloor: Boolean = false): Verdict {
        justRecovered = false
        if (idr) {
            if (limit > 0 && size > limit) {
                if (atFloor && droppedIdr >= valveAfter) {
                    recover()
                    return Verdict.SEND_VALVE
                }
                waiting = true
                droppedIdr++
                return Verdict.DROP_REQUEST_IDR
            }
            if (waiting) recover()
            droppedIdr = 0
            return Verdict.SEND
        }
        if (!waiting) return Verdict.SEND
        droppedP++
        return Verdict.DROP
    }

    private fun recover() {
        waiting = false
        justRecovered = true
        lastDroppedP = droppedP
        droppedP = 0
        droppedIdr = 0
    }

    fun reset() {
        waiting = false
        droppedP = 0
        droppedIdr = 0
        justRecovered = false
    }

    companion object {
        const val VALVE_AFTER = 3
    }
}
