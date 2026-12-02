package com.yegorkapomidorka.headswap.carplay

import io.github.shaonialife.cardeck.input.TouchReports
import io.github.shaonialife.cardeck.transport.DuplexStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Сессия на фейковом хосте: запуск, busy, disconnect и математика масштаба тача. */
class CarPlaySessionTest {
    private class FakeHost : CarPlayHost {
        val calls = CopyOnWriteArrayList<String>()
        val registered = CountDownLatch(1)
        var busy: (() -> Boolean)? = null
        var onLink: ((DuplexStream, String, Boolean) -> Unit)? = null

        override val store: KeyValueStore = InMemoryKeyValueStore()

        override val mdns: MdnsRegistrar =
            object : MdnsRegistrar {
                override fun register(
                    serviceName: String,
                    type: String,
                    port: Int,
                    txt: Map<String, String>,
                    listener: MdnsRegistrar.Listener,
                ): MdnsRegistrar.Registration {
                    calls += "mdns.register $type"
                    registered.countDown()
                    return object : MdnsRegistrar.Registration {}
                }

                override fun unregister(registration: MdnsRegistrar.Registration) {
                    calls += "mdns.unregister"
                }
            }

        val phases = CopyOnWriteArrayList<CarPlayPhase>()

        override fun log(line: String) = Unit

        override fun onPhase(phase: CarPlayPhase) {
            phases += phase
        }

        override fun bluetoothMac(): String = "AA:BB:CC:DD:EE:FF"

        override fun deviceName(): String = "test"

        override fun startBluetooth(
            busy: () -> Boolean,
            onLink: (stream: DuplexStream, peer: String, inbound: Boolean) -> Unit,
        ) {
            calls += "startBluetooth"
            this.busy = busy
            this.onLink = onLink
        }

        override fun stopBluetooth() {
            calls += "stopBluetooth"
        }

        override fun currentCarNetwork(): CarNetworkLink? = null

        override fun joinCarWifi(
            config: io.github.shaonialife.cardeck.iap2.Iap2SenderSession.WifiConfiguration,
            timeoutMs: Long,
            isCancelled: () -> Boolean,
        ): CarNetworkLink? = null

        override fun releaseCarWifi() {
            calls += "releaseCarWifi"
        }

        override fun airplayBrowser(
            network: CarNetworkLink,
            accept: (AirplayService) -> Boolean,
        ): AirplayBrowser = error("не нужен")

        override fun screenSpec(
            displayWidth: Int,
            displayHeight: Int,
            displayMaxFps: Int,
        ) = ScreenSpec(displayWidth, displayHeight, displayMaxFps)

        override fun startScreen(
            spec: ScreenSpec,
            sink: ScreenSink,
        ): ScreenHandle? = null

        override fun onTouch(
            slot: Int,
            x: Int,
            y: Int,
            down: Boolean,
        ) = Unit

        override fun onMediaKey(key: io.github.shaonialife.cardeck.input.ConsumerKeys.Key) = Unit

        override fun openPcm(
            sampleRate: Int,
            channels: Int,
        ): PcmSource? = null
    }

    @Test
    fun `start поднимает BT и регистрирует ctrl через mdns`() {
        val host = FakeHost()
        val session = CarPlaySession(host)
        session.start()
        try {
            // ctrl-publish идёт в фоне
            assertTrue("ctrl не зарегистрирован", host.registered.await(5, TimeUnit.SECONDS))
            assertTrue(host.calls.contains("startBluetooth"))
            assertTrue(host.calls.contains("mdns.register _carplay-ctrl._tcp"))
            assertTrue(session.isSessionRunning())
            assertFalse(session.isStreaming)
        } finally {
            session.disconnect()
        }
    }

    @Test
    fun `busy true пока сессия активна`() {
        val host = FakeHost()
        val session = CarPlaySession(host)
        session.start()
        try {
            val busy = host.busy!!
            assertFalse(busy())
            session.sessionActive = true
            assertTrue(busy())
            session.sessionActive = false
            assertFalse(busy())
        } finally {
            session.disconnect()
        }
    }

    @Test
    fun `disconnect после start закрывает BT и Wi-Fi и не падает`() {
        val host = FakeHost()
        val session = CarPlaySession(host)
        session.start()
        host.registered.await(5, TimeUnit.SECONDS)
        session.disconnect()
        assertTrue(host.calls.contains("stopBluetooth"))
        assertTrue(host.calls.contains("releaseCarWifi"))
        assertFalse(session.isSessionRunning())
        // повторный disconnect и start после него безопасны
        session.disconnect()
        session.cancelConnecting()
    }

    @Test
    fun `start, потеря сети, отмена и disconnect шлют свои коды`() {
        val host = FakeHost()
        val session = CarPlaySession(host)
        session.start()
        session.onCarNetworkLost()
        session.cancelConnecting()
        session.disconnect()
        // cancelConnecting сначала зовёт disconnect
        assertEquals(
            listOf(
                CarPlayPhase.BT_READY, CarPlayPhase.WIFI_LOST, CarPlayPhase.DISCONNECTED, CarPlayPhase.CANCELLED,
                CarPlayPhase.DISCONNECTED,
            ),
            host.phases.toList(),
        )
    }

    @Test
    fun `масштаб тача - 1 к 1 и увеличение потока`() {
        val c = TouchReports.Contact(slot = 0, xPixels = 580, yPixels = 270, down = true)
        assertEquals(TouchPoint(580, 270), mapTouchContact(c, 1160, 540, 1160, 540))
        // x2: 1160x540 -> 2320x1080
        assertEquals(TouchPoint(1160, 540), mapTouchContact(c, 1160, 540, 2320, 1080))
        // 125%: 800x400 -> 1000x500, точка уезжает пропорционально
        val d = TouchReports.Contact(slot = 1, xPixels = 400, yPixels = 200, down = true)
        assertEquals(TouchPoint(500, 250), mapTouchContact(d, 800, 400, 1000, 500))
    }

    @Test
    fun `тач - пустой слот игнорируется, неизвестный вид даёт 1 к 1, отрицательное режется`() {
        val idle = TouchReports.Contact(slot = 1, xPixels = 0, yPixels = 0, down = false)
        assertNull(mapTouchContact(idle, 1160, 540, 1450, 674))
        // отпускание не в (0,0) проходит
        val up = TouchReports.Contact(slot = 0, xPixels = 10, yPixels = 20, down = false)
        assertEquals(TouchPoint(10, 20), mapTouchContact(up, 0, 0, 1450, 674))
        val negative = TouchReports.Contact(slot = 0, xPixels = -5, yPixels = -7, down = true)
        assertEquals(TouchPoint(0, 0), mapTouchContact(negative, 1160, 540, 1160, 540))
    }
}
