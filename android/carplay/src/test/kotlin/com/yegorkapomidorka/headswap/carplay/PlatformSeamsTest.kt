package com.yegorkapomidorka.headswap.carplay

import io.github.shaonialife.cardeck.airplay.AirPlayCrypto
import io.github.shaonialife.cardeck.airplay.StreamFrameCipher
import io.github.shaonialife.cardeck.audio.AudioCodec
import io.github.shaonialife.cardeck.audio.AudioProfileMemory
import io.github.shaonialife.cardeck.audio.AudioSender
import io.github.shaonialife.cardeck.iap2.MfiLengthMemory
import io.github.shaonialife.cardeck.net.CarPlayCtrlAdvertiser
import io.github.shaonialife.cardeck.video.VideoSender
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Проверки швов: хранилище, сокеты, VideoSender и AudioSender без платформы. */
class PlatformSeamsTest {
    @Test
    fun inMemoryStoreScopesAreIndependent() {
        val root = InMemoryKeyValueStore()
        root.scope("a").putString("k", "1")
        root.scope("b").putInt("k", 2)
        assertEquals("1", root.scope("a").getString("k"))
        assertNull(root.scope("b").getString("k"))
        assertEquals(2, root.scope("b").getInt("k", 0))
        root.scope("a").clear()
        assertTrue(root.scope("a").all().isEmpty())
        assertEquals(2, root.scope("b").getInt("k", 0))
    }

    @Test
    fun mfiMemoryPersistsThroughStore() {
        val store = InMemoryKeyValueStore()
        val id = "seam test mfi ${System.nanoTime()}"
        MfiLengthMemory.recordSuccess(store, id, 32)
        MfiLengthMemory.recordSilent(store, id, 20)
        val entry = MfiLengthMemory.load(store, id)
        assertEquals(32, entry.succeeded)
        assertEquals(setOf(20), entry.silent)
        // другое хранилище не видит записей (чтение идёт только из store)
        assertTrue(MfiLengthMemory.load(InMemoryKeyValueStore(), id).isEmpty)
    }

    @Test
    fun audioMemoryPersistsAndClearsThroughStore() {
        val store = InMemoryKeyValueStore()
        val id = "seam test audio ${System.nanoTime()}"
        AudioProfileMemory.recordWorking(store, id, "media|2048")
        assertEquals("media|2048", AudioProfileMemory.load(store, id).working)
        assertTrue(AudioProfileMemory.hasAny(store))
        AudioProfileMemory.clearAll(store)
        assertFalse(AudioProfileMemory.hasAny(store))
    }

    @Test
    fun defaultBindingGivesUnconnectedSockets() {
        val tcp = NetBinding.DEFAULT.newTcpSocket()
        assertFalse(tcp.isConnected)
        tcp.close()
        val udp = NetBinding.DEFAULT.newUdpSocket()
        assertTrue(udp.isBound)
        assertTrue(udp.localPort > 0)
        udp.close()
    }

    @Test
    fun videoSenderSendsConfigFrameAndKeepAlive() {
        val key = ByteArray(32) { (it + 5).toByte() }
        val ended = CountDownLatch(1)
        val keyFrameRequests = AtomicInteger()
        ServerSocket(0).use { server ->
            val sender =
                VideoSender(
                    host = "127.0.0.1",
                    dataPort = server.localPort,
                    frameCipher = StreamFrameCipher.ChaCha(key),
                    width = 1281,
                    height = 721,
                    log = {},
                    onEnded = { ended.countDown() },
                    onKeyFrameRequest = { keyFrameRequests.incrementAndGet() },
                )
            assertTrue(sender.start())
            val client = server.accept().also { it.soTimeout = 5_000 }
            val input = DataInputStream(client.getInputStream())

            val sps = byteArrayOf(0x67, 0x42, 0x00, 0x1F, 0x11)
            val pps = byteArrayOf(0x68, 0x01, 0x02)
            val start = byteArrayOf(0, 0, 0, 1)
            sender.sendConfig(start + sps + start + pps)

            val configHeader = ByteArray(128).also { input.readFully(it) }
            assertEquals(1, configHeader[4].toInt())
            val configBody = ByteArray(le32(configHeader)).also { input.readFully(it) }
            // avcC: версия, profile/compat/level из SPS, 4-байтные длины NAL, SPS и PPS
            assertEquals(1, configBody[0].toInt())
            assertEquals(0x42, configBody[1].toInt())
            assertEquals(0xFF, configBody[4].toInt() and 0xFF)
            assertEquals(sps.size, configBody[7].toInt())
            // размеры в заголовке config: чётные width/height как f32 LE
            assertEquals(1280f, java.nio.ByteBuffer.wrap(configHeader, 16, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).float, 0f)
            assertEquals(720f, java.nio.ByteBuffer.wrap(configHeader, 20, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).float, 0f)

            val nal = byteArrayOf(0x65, 1, 2, 3, 4, 5)
            sender.sendFrame(start + nal, keyFrame = true, ptsUs = 0L)
            val frameHeader = ByteArray(128).also { input.readFully(it) }
            assertEquals(0, frameHeader[4].toInt())
            val sealed = ByteArray(le32(frameHeader)).also { input.readFully(it) }
            val plain = AirPlayCrypto.chachaOpen(key, AirPlayCrypto.nonce64(0), sealed, frameHeader)
            assertArrayEquals(byteArrayOf(0, 0, 0, nal.size.toByte()) + nal, plain)

            // keep-alive раз в секунду приходит без участия кадров
            var sawKeepAlive = false
            val deadline = System.currentTimeMillis() + 4_000
            while (!sawKeepAlive && System.currentTimeMillis() < deadline) {
                val header = ByteArray(128).also { input.readFully(it) }
                if (header[4].toInt() == 2) {
                    sawKeepAlive = true
                } else {
                    input.readFully(ByteArray(le32(header)))
                }
            }
            assertTrue("keep-alive кадр не пришёл", sawKeepAlive)

            assertTrue(sender.requestKeyFrame())
            assertEquals(1, keyFrameRequests.get())

            sender.stop()
            assertTrue("onEnded не вызван", ended.await(3, TimeUnit.SECONDS))
            assertFalse(sender.requestKeyFrame())
            client.close()
        }
    }

    @Test
    fun audioSenderPullsPcmFromSourceAndSendsRtp() {
        val key = ByteArray(32) { (it * 3 + 1).toByte() }
        val events = ArrayList<String>()
        val source =
            object : PcmSource {
                override fun start() {
                    synchronized(events) { events += "source.start" }
                }

                override fun read(
                    buffer: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int {
                    Thread.sleep(2)
                    return length
                }

                override fun stop() {
                    synchronized(events) { events += "source.stop" }
                }
            }
        DatagramSocket(0).use { receiver ->
            receiver.soTimeout = 3_000
            val sender =
                AudioSender(
                    host = "127.0.0.1",
                    dataPort = receiver.localPort,
                    streamKey = key,
                    log = {},
                    muteMedia = { synchronized(events) { events += "mute" } },
                    restoreMedia = { synchronized(events) { events += "restore" } },
                )
            assertTrue(sender.start(source))
            val packets =
                (0 until 3).map {
                    val buffer = ByteArray(4096)
                    DatagramPacket(buffer, buffer.size).also { p -> receiver.receive(p) }
                }
            sender.stop()
            sender.stop()
            val first = packets[0]
            assertEquals(12 + AudioSender.PACKET_BYTES + 16 + 8, first.length)
            assertEquals(0x80 or 100, first.data[1].toInt() and 0xFF) // marker + PT 100
            assertEquals(100, packets[1].data[1].toInt() and 0xFF)
            assertEquals(1, packets[1].data[3].toInt())
            synchronized(events) {
                assertEquals(1, events.count { it == "mute" })
                assertEquals(1, events.count { it == "restore" })
                assertEquals(1, events.count { it == "source.stop" })
            }
        }
    }

    @Test
    fun audioSenderRefusesAacWithoutEncoder() {
        val sender =
            AudioSender(
                host = "127.0.0.1",
                dataPort = 9,
                streamKey = ByteArray(32),
                log = {},
                codec = AudioCodec.AAC_LC,
                streamType = 102L,
            )
        val source =
            object : PcmSource {
                override fun start() = Unit

                override fun read(
                    buffer: ByteArray,
                    offset: Int,
                    length: Int,
                ) = -1

                override fun stop() = Unit
            }
        assertFalse(sender.start(source))
        assertFalse(sender.isRunning)
    }

    @Test
    fun ctrlAdvertiserRegistersTxtAndAnswersInvite() {
        class Registered(
            val name: String,
            val type: String,
            val port: Int,
            val txt: Map<String, String>,
        ) : MdnsRegistrar.Registration

        val registered = ArrayList<Registered>()
        var unregistered = 0
        val registrar =
            object : MdnsRegistrar {
                override fun register(
                    serviceName: String,
                    type: String,
                    port: Int,
                    txt: Map<String, String>,
                    listener: MdnsRegistrar.Listener,
                ): MdnsRegistrar.Registration {
                    listener.onRegistered(serviceName)
                    return Registered(serviceName, type, port, txt).also { registered += it }
                }

                override fun unregister(registration: MdnsRegistrar.Registration) {
                    unregistered++
                }
            }
        val advertiser = CarPlayCtrlAdvertiser(registrar, { "10:C1:97:1A:C7:44" }, {})
        assertTrue(advertiser.start())
        val entry = registered.single()
        assertEquals("sender", entry.name)
        assertEquals("_carplay-ctrl._tcp", entry.type)
        assertEquals(advertiser.port, entry.port)
        assertEquals(mapOf("id" to "10:C1:97:1A:C7:44", "srcvers" to "950.7.1"), entry.txt)
        assertFalse(advertiser.macPlaceholder)

        java.net.Socket("127.0.0.1", advertiser.port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().write(
                "GET /ctrl-int/1/connect HTTP/1.1\r\nAirPlay-Receiver-Device-ID: 0x1\r\n\r\n".toByteArray(),
            )
            socket.getOutputStream().flush()
            val statusLine = socket.getInputStream().bufferedReader().readLine()
            assertEquals("HTTP/1.1 200 OK", statusLine)
        }
        assertEquals(1, advertiser.inviteCount)
        advertiser.stop()
        assertEquals(1, unregistered)
    }

    private fun le32(header: ByteArray): Int =
        (header[0].toInt() and 0xFF) or
            ((header[1].toInt() and 0xFF) shl 8) or
            ((header[2].toInt() and 0xFF) shl 16) or
            ((header[3].toInt() and 0xFF) shl 24)
}
