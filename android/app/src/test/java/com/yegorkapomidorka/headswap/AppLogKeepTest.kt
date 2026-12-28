package com.yegorkapomidorka.headswap

import org.junit.Assert.assertEquals
import org.junit.Test

/** Сколько новейших логов оставить в бюджете (размеры от новых к старым). */
class AppLogKeepTest {
    @Test fun allFitWhenUnderBudget() = assertEquals(3, AppLog.keepNewest(listOf(5, 5, 5), 20))

    @Test fun exactBudgetKeepsFile() = assertEquals(2, AppLog.keepNewest(listOf(10, 10, 1), 20))

    @Test fun cutsAtFirstOverflow() = assertEquals(2, AppLog.keepNewest(listOf(8, 8, 8, 1), 20))

    @Test fun hugeNewestStillKept() = assertEquals(1, AppLog.keepNewest(listOf(100, 1, 1), 20))

    @Test fun emptyKeepsNothing() = assertEquals(0, AppLog.keepNewest(emptyList(), 20))
}
