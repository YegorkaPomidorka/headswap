package com.yegorkapomidorka.headswap.link.box

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.SystemClock
import com.yegorkapomidorka.headswap.link.car.CarMac
import com.yegorkapomidorka.headswap.link.diag.WLog
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Рукопожатие прошло, адрес бокса есть, а связи с ним нет: ни прямо, ни через вход в его Wi-Fi. Экран: этап NO_LINK. */
class BoxNoLinkException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Режим бокса: телефон играет роль беспроводного Android Auto перед боксом smartBox (AK3918).
 *
 * 1) RFCOMM-клиент к боксу ([BoxHandshake.SERVICE_UUID]), прогон [BoxHandshake] → бокс уходит в AA-режим,
 *    отдаёт Wi-Fi (ssid/psk) и адрес сервера данных (ip:6733).
 * 2) Подключение к Wi-Fi бокса ([WifiNetworkSpecifier], Android 10+), привязка к этой сети.
 * 3) TCP на ip:port поверх сети бокса → сокет отдаётся в обычную сессию (бокс прозрачен нашим патчем
 *    libSdAuto, поток — CarLife как есть, тот же StreamTransport(USB_TCP), что у свистка).
 *
 * Запускать на фоновой нити. Bluetooth-устройство бокса должно быть сопряжено.
 */
class BoxConnector(
    private val ctx: Context,
    /** MAC бокса из [com.yegorkapomidorka.headswap.link.car.CarProfile] (режим BOX); null - ищем по [btNameMatch]. */
    private val mac: String? = null,
    /** Фильтр имени сопряжённого BT-устройства бокса. */
    private val btNameMatch: (String?) -> Boolean = { it != null && (it.contains("Dongle", true) || it.contains("smartBox", true)) },
) {
    @Volatile private var cancelled = false
    @Volatile private var boundProcess = false
    private var cm: ConnectivityManager? = null
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private val wifiLocks = mutableListOf<WifiManager.WifiLock>()

    fun cancel() { cancelled = true }

    /** Телефон — Wi-Fi-клиент бокса; в энергосбережении точка копит ему пакеты до маяка (~100 мс),
     *  а Vezel принимает ответ на HU_PROTOCOL_VERSION только в окне ~100 мс. Держим радио бодрым. */
    @Suppress("DEPRECATION")
    private fun holdWifiAwake() {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        val modes = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(WifiManager.WIFI_MODE_FULL_LOW_LATENCY)
            add(WifiManager.WIFI_MODE_FULL_HIGH_PERF)
        }
        for (m in modes) try {
            wifiLocks += wm.createWifiLock(m, "headswap:box$m").apply { setReferenceCounted(false); acquire() }
        } catch (e: Exception) { WLog.ev(WLog.P2P, "box-wifilock-fail", "mode" to m, "err" to e.message) }
        WLog.ev(WLog.P2P, "box-wifilock", "n" to wifiLocks.size)
    }

    /**
     * Выполнить всё и вернуть подключённый сокет к серверу данных бокса. Бросает при любой неудаче;
     * [BoxNoLinkException] - рукопожатие прошло с адресом, а ни прямой TCP, ни вход в Wi-Fi бокса не удались.
     */
    @SuppressLint("MissingPermission")
    fun connect(): Socket {
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter
            ?: error("Bluetooth недоступен")
        val dev = adapter.bondedDevices?.firstOrNull { if (mac != null) CarMac.same(it.address, mac) else btNameMatch(it.name) }
            ?: error("бокс не найден среди сопряжённых BT (включи и спарь)")
        holdWifiAwake()
        WLog.ev(WLog.BT, "box-bt", "dev" to WLog.maskMac(dev.address), "name" to dev.name)
        waitHfp(adapter, dev)
        if (cancelled) error("отменено")

        val uuid = UUID.fromString(BoxHandshake.SERVICE_UUID)
        // кэш SDP: объявляет ли бокс службу рукопожатия вообще (AX1800M, h1787)
        val known = dev.uuids?.map { it.uuid.toString() }.orEmpty()
        WLog.ev(WLog.BT, "box-sdp", "n" to known.size, "aaw" to known.any { it.equals(BoxHandshake.SERVICE_UUID, true) },
            "list" to known.joinToString(",") { it.take(8) })
        var outcome: BoxHandshake.Outcome? = null
        var last: Exception? = null
        // secure, затем insecure: часть боксов держит канал без шифрования, тогда secure падает сразу
        for (secure in listOf(true, false)) {
            if (cancelled) error("отменено")
            val rfcomm: BluetoothSocket =
                if (secure) dev.createRfcommSocketToServiceRecord(uuid) else dev.createInsecureRfcommSocketToServiceRecord(uuid)
            val t0 = System.currentTimeMillis()
            var stage = "connect"
            val frames = StringBuilder()
            try {
                // cancelDiscovery() намеренно не зовём: он требует BLUETOOTH_SCAN, а мы коннектимся к
                // сопряжённому устройству и сами скан не ведём — для connect() хватает BLUETOOTH_CONNECT.
                rfcomm.connect()
                WLog.ev(WLog.BT, "box-rfcomm-open", "secure" to secure, "ms" to System.currentTimeMillis() - t0)
                stage = "handshake"
                val o = BoxHandshake.run(rfcomm.inputStream, rfcomm.outputStream, randomId()) { type, len -> frames.append(type).append(':').append(len).append(' ') }
                WLog.ev(WLog.BT, "box-handshake", "ip" to o.wifi.ip, "port" to o.wifi.port, "ssid" to o.creds.ssid)
                outcome = o
            } catch (e: Exception) {
                last = e
                WLog.ev(WLog.BT, "box-rfcomm-fail", "secure" to secure, "stage" to stage, "ms" to System.currentTimeMillis() - t0,
                    "frames" to frames.toString().trim(), "err" to e.javaClass.simpleName, "msg" to e.message)
            } finally {
                try { rfcomm.close() } catch (_: Exception) {}   // рукопожатие сделано, RFCOMM больше не нужен
            }
            if (outcome != null) break
        }
        if (outcome == null) {
            // обновить кэш SDP к следующей попытке; во время connect() не зовём - мешает ему
            try { dev.fetchUuidsWithSdp() } catch (_: Exception) {}
            throw last ?: IllegalStateException("рукопожатие не вышло")
        }
        if (cancelled) error("отменено")
        // рукопожатие «прошло» с пустыми полями (в логе: ip="" port=0): без адреса идти некуда
        if (outcome.wifi.ip.isBlank() || outcome.wifi.port <= 0) error("бокс не выдал адрес")

        // 1) Одна прямая попытка: проходит, только когда Wi-Fi бокса у телефона основная сеть (мобильные данные
        //    выключены). С сотовой сокет уходит в неё, даже если телефон сидит в Wi-Fi бокса (лог 28.11) - не ждём.
        val direct = Socket()
        try {
            direct.tcpNoDelay = true
            capSendBuffer(direct)
            direct.connect(InetSocketAddress(outcome.wifi.ip, outcome.wifi.port), DIRECT_MS)
            WLog.ev(WLog.TCP, "box-connected", "ip" to outcome.wifi.ip, "port" to outcome.wifi.port, "via" to "direct")
            return direct
        } catch (e: Exception) {
            try { direct.close() } catch (_: Exception) {}
            WLog.ev(WLog.TCP, "box-direct-fail", "err" to e.message)
        }
        if (cancelled) error("отменено")

        // 2) Основной путь: сами входим в Wi-Fi бокса запросом сети.
        val net = joinWifi(outcome.creds.ssid, outcome.creds.psk)
        val sock = Socket()
        try {
            if (!boundProcess) { sock.bind(null); net.bindSocket(sock) }
            sock.tcpNoDelay = true
            capSendBuffer(sock)
            sock.connect(InetSocketAddress(outcome.wifi.ip, outcome.wifi.port), CONNECT_MS)
            WLog.ev(WLog.TCP, "box-connected", "ip" to outcome.wifi.ip, "port" to outcome.wifi.port, "via" to "specifier", "proc" to boundProcess)
            return sock
        } catch (e: Exception) {
            try { sock.close() } catch (_: Exception) {}
            throw BoxNoLinkException(e.message ?: e.javaClass.simpleName, e)
        }
    }

    /**
     * Ждём, пока бокс сам поднимет с телефоном HFP. Его BT-стек принимает AA RFCOMM только при поднятом HFP
     * («hfp no connectted,disconnect aa»), а HFP поднимает бокс по своему таймеру автоподключения. Наш RFCOMM
     * раньше него создаёт ACL первым, бокс таймер снимает, и рукопожатие отбивается по кругу (Vezel 13.12).
     * Не дождались за [HFP_WAIT_MS] или профиль недоступен - идём как раньше.
     */
    @SuppressLint("MissingPermission")
    private fun waitHfp(adapter: BluetoothAdapter, dev: BluetoothDevice) {
        val got = CountDownLatch(1)
        val ref = AtomicReference<BluetoothProfile>()
        val l = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { ref.set(proxy); got.countDown() }
            override fun onServiceDisconnected(profile: Int) {}
        }
        if (!adapter.getProfileProxy(ctx, l, BluetoothProfile.HEADSET) || !got.await(2, TimeUnit.SECONDS)) {
            WLog.ev(WLog.BT, "box-hfp", "up" to "нет профиля")
            return
        }
        val hfp = ref.get() ?: return
        try {
            val t0 = SystemClock.elapsedRealtime()
            fun up() = hfp.getConnectionState(dev) == BluetoothProfile.STATE_CONNECTED
            while (!cancelled && !up() && SystemClock.elapsedRealtime() - t0 < HFP_WAIT_MS) Thread.sleep(250)
            WLog.ev(WLog.BT, "box-hfp", "up" to up(), "ms" to SystemClock.elapsedRealtime() - t0)
        } finally {
            adapter.closeProfileProxy(BluetoothProfile.HEADSET, hfp)
        }
    }

    /** Подключиться к Wi-Fi бокса через WifiNetworkSpecifier; вернуть привязанную Network. */
    private fun joinWifi(ssid: String, psk: String): Network {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) { "режим бокса: нужен Android 10+" }
        val spec = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(psk).build()
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)  // AP бокса без интернета
            .setNetworkSpecifier(spec).build()
        val c = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm = c
        val latch = CountDownLatch(1)
        var result: Network? = null  // публикуется через latch (await/countDown — барьер)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // привязку процесса пробуем прямо в колбэке — из другой нити Android 16 отвечает false
                boundProcess = try { c.bindProcessToNetwork(network) } catch (e: Exception) { false }
                WLog.ev(WLog.P2P, "box-bind", "proc" to boundProcess)
                result = network; latch.countDown()
            }
            override fun onUnavailable() { latch.countDown() }
        }
        netCb = cb
        c.requestNetwork(req, cb)
        val net = if (latch.await(WIFI_JOIN_S, TimeUnit.SECONDS)) result else null
        if (net == null) {
            release()
            throw BoxNoLinkException("Wi-Fi бокса '$ssid' не подключился за ${WIFI_JOIN_S}с")
        }
        WLog.ev(WLog.P2P, "box-wifi", "ssid" to ssid)
        return net
    }

    /** Отпустить сеть бокса (после закрытия сессии): вернуть маршрут процесса и снять запрос сети. */
    fun release() {
        if (boundProcess) try { cm?.bindProcessToNetwork(null) } catch (_: Exception) {}
        boundProcess = false
        netCb?.let { try { cm?.unregisterNetworkCallback(it) } catch (_: Exception) {} }
        netCb = null
        wifiLocks.forEach { try { if (it.isHeld) it.release() } catch (_: Exception) {} }
        wifiLocks.clear()
    }

    private fun randomId(): String =
        (1..8).map { "0123456789abcdef"[(Math.random() * 16).toInt()] }.joinToString("")

    /**
     * Фиксируем буфер отправки сокета бокса ~64 КБ (ядро удвоит). Иначе Android раздувает SO_SNDBUF до
     * мегабайтов (tcp_wmem max 16 МБ): при затыке Wi-Fi output.write не блокируется, звук копится в буфере
     * ядра на секунды и отстаёт от видео. С малым SNDBUF автотюнинг выключается, write блокируется быстро,
     * и устаревший звук отбрасывается в StreamTransport. Только сокет бокса; задать до connect.
     */
    private fun capSendBuffer(sock: Socket) {
        sock.sendBufferSize = BOX_SNDBUF
        WLog.ev(WLog.TCP, "box-sndbuf", "want" to BOX_SNDBUF, "got" to sock.sendBufferSize)
    }

    companion object {
        private const val BOX_SNDBUF = 64 * 1024
        private const val CONNECT_MS = 4000
        private const val DIRECT_MS = 1500   // проверка «Wi-Fi бокса уже основная сеть»: в своей подсети ответ мгновенный
        private const val WIFI_JOIN_S = 25L
        private const val HFP_WAIT_MS = 15_000L   // бокс зовёт телефон сам в пределах ~6 с после обрыва ACL (лог 13.12)
    }
}
