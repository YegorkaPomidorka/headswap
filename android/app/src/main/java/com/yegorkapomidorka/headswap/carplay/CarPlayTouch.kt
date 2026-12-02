package com.yegorkapomidorka.headswap.carplay

/**
 * Слоты касаний CarPlay (0..1) -> события для IDexUserService.injectTouchPoints. Контакты в событии идут по порядку
 * слотов (слот 0 первым), id = номер слота. Не потокобезопасен: вызывающий держит один замок на update и постановку в очередь.
 */
class CarPlayTouch(private val width: Int, private val height: Int) {
    /** action как у MotionEvent: DOWN 0, UP 1, MOVE 2, POINTER_DOWN 5, POINTER_UP 6. */
    class Event(val action: Int, val actionIndex: Int, val ids: IntArray, val xs: FloatArray, val ys: FloatArray)

    private val x = FloatArray(SLOTS)
    private val y = FloatArray(SLOTS)
    private val down = BooleanArray(SLOTS)

    fun update(slot: Int, px: Int, py: Int, isDown: Boolean): List<Event> {
        if (slot !in 0 until SLOTS) return emptyList()
        val cx = px.coerceIn(0, width - 1).toFloat()
        val cy = py.coerceIn(0, height - 1).toFloat()
        val wasDown = down[slot]
        if (!isDown && !wasDown) return emptyList()
        if (isDown && wasDown) {
            if (x[slot] == cx && y[slot] == cy) return emptyList()
            x[slot] = cx; y[slot] = cy
            return listOf(event(MOVE, 0))
        }
        x[slot] = cx; y[slot] = cy
        if (isDown) {
            down[slot] = true
            return listOf(if (count() == 1) event(DOWN, 0) else event(POINTER_DOWN, indexOf(slot)))
        }
        val result = if (count() == 1) event(UP, 0) else event(POINTER_UP, indexOf(slot))
        down[slot] = false
        return listOf(result)
    }

    private fun count() = down.count { it }

    private fun indexOf(slot: Int) = (0 until slot).count { down[it] }

    private fun event(action: Int, index: Int): Event {
        val slots = (0 until SLOTS).filter { down[it] }
        return Event(action, index, slots.toIntArray(), FloatArray(slots.size) { x[slots[it]] }, FloatArray(slots.size) { y[slots[it]] })
    }

    companion object {
        const val SLOTS = 2
        const val DOWN = 0
        const val UP = 1
        const val MOVE = 2
        const val POINTER_DOWN = 5
        const val POINTER_UP = 6
    }
}
