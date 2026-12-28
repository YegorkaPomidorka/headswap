package com.yegorkapomidorka.headswap

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsDumpTest {
    @Test fun sortsFilesAndKeysHidesSecretsSkipsEmpty() {
        val lines = SettingsDump.lines(mapOf(
            "car_wifi" to mapOf("ssid" to "VW BT 5091", "pass" to "12345678"),
            "aa" to mapOf("videoMode" to "WIDE_976", "transcode" to true, "apps" to setOf("b", "a")),
            "empty" to emptyMap<String, Any>(),
            "headswap_activation" to mapOf("token" to ""),
        ))
        assertEquals(listOf(
            "НАСТРОЙКИ aa: apps=[a|b], transcode=true, videoMode=WIDE_976",
            "НАСТРОЙКИ car_wifi: pass=(задан), ssid=(задан)",
            "НАСТРОЙКИ headswap_activation: token=(пусто)",
        ), lines)
    }

    @Test fun longValueTruncated() {
        val line = SettingsDump.lines(mapOf("ui" to mapOf("k" to "x".repeat(200)))).single()
        assertEquals("НАСТРОЙКИ ui: k=" + "x".repeat(120) + "…(200)", line)
    }
}
