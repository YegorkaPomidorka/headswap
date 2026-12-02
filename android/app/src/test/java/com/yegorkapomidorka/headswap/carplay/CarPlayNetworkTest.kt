package com.yegorkapomidorka.headswap.carplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarPlayNetworkTest {
    @Test
    fun securityTypeMapsToExactSec() {
        assertEquals("open", carPlayWifiSec(0, false))
        assertNull(carPlayWifiSec(1, true))
        assertEquals("wpa2", carPlayWifiSec(2, true))
        assertEquals("wpa2", carPlayWifiSec(3, true))
        assertEquals("wpa3", carPlayWifiSec(4, true))
        assertEquals("wpa2", carPlayWifiSec(9, true))
    }

    @Test
    fun securedNetworkWithoutPassphraseIsRejected() {
        assertNull(carPlayWifiSec(2, false))
        assertNull(carPlayWifiSec(4, false))
    }

    @Test
    fun ipv6ScopeAndPrefixStripped() {
        assertEquals("fe80::1", stripAddrSuffix("fe80::1%wlan0"))
        assertEquals("fe80::1", stripAddrSuffix("fe80::1/64"))
        assertEquals("fd00::5", stripAddrSuffix("fd00::5"))
    }

    @Test
    fun txtDecodedAsUtf8WithoutTrailingNuls() {
        assertEquals("950.7.1", txtValue("950.7.1\u0000\u0000".toByteArray()))
        assertEquals("", txtValue(null))
        assertEquals("Ключ", txtValue("Ключ".toByteArray()))
        val map = txtMap(mapOf("a" to "x".toByteArray(), "b" to null))
        assertEquals(mapOf("a" to "x", "b" to ""), map)
        assertEquals(emptyMap<String, String>(), txtMap(null))
    }
}
