package com.yegorkapomidorka.headswap.aa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseHeartbeatTest {
    @Test fun autoFollowsHuList() {
        assertTrue(PauseHeartbeat.on(PauseHeartbeat.AUTO, true))
        assertFalse(PauseHeartbeat.on(PauseHeartbeat.AUTO, false))
    }

    @Test fun onAndOffIgnoreHuList() {
        for (auto in listOf(true, false)) {
            assertTrue(PauseHeartbeat.on(PauseHeartbeat.ON, auto))
            assertFalse(PauseHeartbeat.on(PauseHeartbeat.OFF, auto))
        }
    }

    @Test fun parseAndDefault() {
        assertEquals(PauseHeartbeat.AUTO, PauseHeartbeat.DEFAULT)
        for (m in PauseHeartbeat.values()) assertEquals(m, PauseHeartbeat.parse(m.name))
        assertEquals(PauseHeartbeat.DEFAULT, PauseHeartbeat.parse(null))
        assertEquals(PauseHeartbeat.DEFAULT, PauseHeartbeat.parse(""))
        assertEquals(PauseHeartbeat.DEFAULT, PauseHeartbeat.parse("junk"))
    }
}
