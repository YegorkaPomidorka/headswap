package com.yegorkapomidorka.headswap.carplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarPlayIdentityTest {
    @Test fun parsesLowercaseWithNewline() {
        assertEquals("AC:12:34:56:78:9A", CarPlayIdentity.parseBluetoothMac("ac:12:34:56:78:9a\r\n"))
    }

    @Test fun parsesAmongNoise() {
        assertEquals("AC:12:34:56:78:9A", CarPlayIdentity.parseBluetoothMac("\nWARNING: x\nAC:12:34:56:78:9A\n$ "))
    }

    @Test fun rejectsPlaceholder() {
        assertNull(CarPlayIdentity.parseBluetoothMac("02:00:00:00:00:00\n"))
    }

    @Test fun rejectsNullAndGarbage() {
        assertNull(CarPlayIdentity.parseBluetoothMac("null\n"))
        assertNull(CarPlayIdentity.parseBluetoothMac(""))
        assertNull(CarPlayIdentity.parseBluetoothMac("AC:12:34:56:78"))
    }
}
