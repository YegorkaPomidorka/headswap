package com.yegorkapomidorka.headswap.dex

import com.yegorkapomidorka.headswap.dex.TaskPullback.Cand
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskPullbackTest {
    private val pkg = "ru.yandex.weatherplugin"
    private fun ids(list: List<Cand>) = list.map { it.taskId }

    @Test fun appSlotTakesOnlyPackageTaskFromDesktopDisplay() {
        val tasks = listOf(
            Cand(1, pkg, 29),                 // заставка на столе: возвращаем
            Cand(2, pkg, 0),                  // тот же пакет на телефоне: не трогаем
            Cand(3, pkg, 31),                 // уже в окне
            Cand(4, "com.mybedy.antiradar", 29), // чужой пакет на столе
            Cand(5, pkg, 40),                 // другое окно: не трогаем
            Cand(6, pkg, null),               // дисплей неизвестен
        )
        assertEquals(listOf(1), ids(TaskPullback.select(tasks, pkg, 31, 29, emptyMap())))
    }

    @Test fun aliceSourceIsAnyDisplayExceptTarget() {
        val tasks = listOf(Cand(1, pkg, 0), Cand(2, pkg, 29), Cand(3, pkg, 31), Cand(4, "x", 0))
        assertEquals(listOf(1, 2), ids(TaskPullback.select(tasks, pkg, 31, null, emptyMap())))
    }

    @Test fun movesPerTaskAreLimited() {
        val tasks = listOf(Cand(1, pkg, 29), Cand(2, pkg, 29))
        val moved = mapOf(1 to TaskPullback.MAX_MOVES, 2 to TaskPullback.MAX_MOVES - 1)
        assertEquals(listOf(2), ids(TaskPullback.select(tasks, pkg, 31, 29, moved)))
    }
}
