package com.yegorkapomidorka.headswap.dex

/** Выбор задач, которые [PhoneAssistant] возвращает на дочерний дисплей окна (Алиса, слот app: ADR 0026, 0084). */
internal object TaskPullback {
    const val MAX_MOVES = 3

    class Cand(val taskId: Int, val topPkg: String?, val display: Int?, val cls: String? = null)

    /**
     * Задачи [pkg] (верхняя activity) не на [target]; [from] != null - только с этого дисплея (слот app: с дисплея стола,
     * телефон и чужие окна не трогаем), null - откуда угодно (Алиса). Не больше [MAX_MOVES] переносов на задачу
     * ([moved]: taskId -> сколько уже было).
     */
    fun select(tasks: List<Cand>, pkg: String, target: Int, from: Int?, moved: Map<Int, Int>): List<Cand> = tasks.filter { t ->
        val d = t.display
        t.topPkg == pkg && (moved[t.taskId] ?: 0) < MAX_MOVES && d != null && d != target && (from == null || d == from)
    }
}
