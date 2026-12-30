package com.yegorkapomidorka.headswap.link.box

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BoxFlashProtoTest {
    @Test fun chunkCountMatchesFlashSh() {
        assertEquals(148, BoxFlashProto.chunks(BoxFlashProto.AK3918AN.headswap.size))      // 1515520 = ровно 148 * 10240, пустого куска нет
        assertEquals(148, BoxFlashProto.chunks(BoxFlashProto.AK3918AN.stock.size))         // последний кусок 2048 Б
        assertEquals(178, BoxFlashProto.chunks(BoxFlashProto.AX1800M.stock.size))   // 1812992 = 177 * 10240 + 760
        for (c in BoxFlashProto.CHIPS) BoxFlashProto.chunks(c.headswap.size)      // не меньше двух кусков
        assertEquals(2, BoxFlashProto.chunks(10241))
    }

    @Test fun singleChunkRefused() {
        try {
            BoxFlashProto.chunks(10240)
            fail()
        } catch (_: IllegalArgumentException) {}
    }

    @Test fun chunkNames() {
        val md5 = BoxFlashProto.AK3918AN.headswap.md5
        assertEquals("a.swu.0", BoxFlashProto.chunkName(0, 148, "a.swu", md5))
        assertEquals("a.swu.1", BoxFlashProto.chunkName(1, 148, "a.swu", md5))
        assertEquals("a.swu.1", BoxFlashProto.chunkName(146, 148, "a.swu", md5))
        assertEquals("a.swu:$md5.2", BoxFlashProto.chunkName(147, 148, "a.swu", md5))
        assertEquals("a.swu.0", BoxFlashProto.chunkName(0, 2, "a.swu", md5))
        assertEquals("a.swu:$md5.2", BoxFlashProto.chunkName(1, 2, "a.swu", md5))
    }

    @Test fun multipartBodyExact() {
        val b = BoxFlashProto.BOUNDARY
        val body = BoxFlashProto.multipart("x.swu.0", byteArrayOf(1, 2, 3))
        val expected = ("--$b\r\nContent-Disposition: form-data; name=\"chunk\"; filename=\"x.swu.0\"\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n").toByteArray() + byteArrayOf(1, 2, 3) + "\r\n--$b--\r\n".toByteArray()
        assertEquals(expected.toList(), body.toList())
        assertEquals("multipart/form-data; boundary=$b", BoxFlashProto.CONTENT_TYPE)
    }

    @Test fun multipartSliceOfBuffer() {
        val buf = ByteArray(10) { it.toByte() }
        val body = BoxFlashProto.multipart("f", buf, 2, 3).toList()
        val i = body.indexOf(2.toByte())
        assertEquals(listOf<Byte>(2, 3, 4), body.subList(i, i + 3))
    }

    @Test fun parsesVersion() {
        val v = BoxFlashProto.parseVersion("system_version: V1.2 \nprotocol_version:3\r\ncustom:Suding\nPlatform : AK3918AN\nmusor\n")
        assertEquals("V1.2", v["system_version"])
        assertEquals("AK3918AN", v["platform"])
        assertEquals(4, v.size)
        assertTrue(BoxFlashProto.isCompatible(v))
    }

    @Test fun compatibilityNeedsBoth() {
        assertFalse(BoxFlashProto.isCompatible(BoxFlashProto.parseVersion("platform:AK3918AN\ncustom:other")))
        assertFalse(BoxFlashProto.isCompatible(BoxFlashProto.parseVersion("platform:RK3066\ncustom:suding")))
        assertFalse(BoxFlashProto.isCompatible(BoxFlashProto.parseVersion("custom:suding")))
        assertFalse(BoxFlashProto.isCompatible(emptyMap()))
        assertFalse(BoxFlashProto.isCompatible(BoxFlashProto.parseVersion("platform:AX1800M\ncustom:other")))
    }

    @Test fun chipPicksItsFirmware() {
        val ax = BoxFlashProto.chipOf(BoxFlashProto.parseVersion("platform:ax1800m\ncustom:suding"))
        assertEquals(BoxFlashProto.AX1800M, ax)
        assertEquals("ax_202610081657.swu", ax!!.stock.name)
        assertEquals(BoxFlashProto.AK3918AN, BoxFlashProto.chipOf(BoxFlashProto.parseVersion("platform:AK3918AN\ncustom:Suding")))
        assertEquals(null, BoxFlashProto.chipOf(BoxFlashProto.parseVersion("platform:V821\ncustom:suding")))
        // имена прошивок разные: кэш cacheDir/boxfw общий
        val names = BoxFlashProto.CHIPS.flatMap { listOf(it.headswap.name, it.stock.name) }
        assertEquals(names.size, names.toSet().size)
    }

    @Test fun responseChecks() {
        assertTrue(BoxFlashProto.chunkOk("{\"result\":\"Success\"}"))
        assertFalse(BoxFlashProto.chunkOk("error"))
        assertTrue(BoxFlashProto.lastChunkOk("file check SUCCESS"))
        assertFalse(BoxFlashProto.lastChunkOk("success"))
        assertTrue(BoxFlashProto.submitOk("success download"))
        assertFalse(BoxFlashProto.submitOk("success"))
    }

    @Test fun md5AndUrls() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", BoxFlashProto.md5Hex(ByteArray(0)))
        assertEquals(
            "https://github.com/YegorkaPomidorka/headswap/releases/download/smartbox-fw-1/hs-aaonly7.swu",
            BoxFlashProto.AK3918AN.headswap.url,
        )
        assertEquals("http://192.168.1.101/cgi-bin/submition.cgi?filename=a.swu&", BoxFlashProto.submitUrl("a.swu"))
    }

    @Test fun hw501InfoAndProtocol() {
        val info = BoxFlashProto.parseHw501Info(
            """{"hwtype":501,"appversioncode":129,"appversionstr":"20260122129","sysversionstr":"20260318","devicename":"smartBox-B2E9"}""",
        )
        assertEquals("HW501", info["platform"])
        assertEquals("flyound", info["custom"])
        assertEquals("20260122129 / 20260318", info["system_version"])
        assertEquals(BoxFlashProto.HW501, BoxFlashProto.chipOf(info))
        assertTrue(BoxFlashProto.isCompatible(info))
        val unknown = BoxFlashProto.parseHw501Info("""{"hwtype":999,"sysversionstr":"20260318"}""")
        assertEquals(null, unknown["custom"])
        assertEquals("20260318", unknown["system_version"])
        assertEquals(null, BoxFlashProto.chipOf(unknown))

        assertEquals(137, BoxFlashProto.hw501Chunks(BoxFlashProto.HW501.headswap.size))
        assertEquals(137, BoxFlashProto.hw501Chunks(BoxFlashProto.HW501.stock.size))

        val chunkJson = BoxFlashProto.hw501ChunkJson(131, 0, byteArrayOf(0x41, 0x42, 0x43)).decodeToString()
        assertTrue(chunkJson.contains(""""pos":0"""))
        assertTrue(chunkJson.contains(""""count":1"""))
        assertTrue(chunkJson.contains(""""filesize":3"""))
        assertTrue(chunkJson.contains(""""datasize":3"""))
        assertTrue(chunkJson.contains(""""data":"QUJD""""))

        assertTrue(BoxFlashProto.hw501ChunkOk("""{"result":1,"pos":3,"count":137}""", 3))
        assertFalse(BoxFlashProto.hw501ChunkOk("""{"result":0,"pos":3}""", 3))
        assertFalse(BoxFlashProto.hw501ChunkOk("""{"result":1,"pos":2}""", 3))
        assertEquals(100, BoxFlashProto.hw501Percent("""{"percent":100,"version":131}"""))
        assertEquals(null, BoxFlashProto.hw501Percent("""{"percent":101,"version":131}"""))
        assertEquals(null, BoxFlashProto.hw501Percent("""{"percent":-1,"version":131}"""))
        assertEquals(null, BoxFlashProto.hw501Percent("{}"))
    }
}
