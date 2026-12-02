package com.yegorkapomidorka.headswap.carplay

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import io.github.shaonialife.cardeck.transport.DuplexStream
import io.github.shaonialife.cardeck.transport.StreamDuplexStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Устройство из bonded: `iap2` = в uuids есть …caff (кэш системы или после SDP-пробы). */
data class BondedBt(val mac: String, val iap2: Boolean, val wearable: Boolean = false)

/** Bonded-устройство как отдал адаптер ([deviceClass] 0 - неизвестен) и как оно попадает в выбор магнитолы. */
data class BtPickRaw(val name: String?, val mac: String, val deviceClass: Int)

data class BtPick(val name: String, val mac: String)

/** Чистые части клиента: выбор кандидатов и троттлинг логов. Разбор cardeck Iap2BluetoothClient:286, :259. */
object CarPlayBtPolicy {
    /**
     * Задана цель - только bonded с этим MAC (даже без …caff: пользователь указал явно). Иначе bonded с …caff,
     * а если таких нет - все bonded (SDP-проба потом отсеет не-машины). Наушники и колонки в автоподборе не берём:
     * Sony WH-1000XM4 тоже держит …caff (проверено на телефоне Егора 02.12), а перед connect мы рвём у кандидата HFP/A2DP.
     */
    fun candidates(bonded: List<BondedBt>, targetMac: String?): List<BondedBt> {
        if (targetMac != null) return bonded.filter { it.mac.equals(targetMac, ignoreCase = true) }
        val cars = bonded.filterNot { it.wearable }
        val withService = cars.filter { it.iap2 }
        return withService.ifEmpty { cars }
    }

    /** Список для выбора магнитолы: bonded без наушников и колонок, по имени. Имени нет (нет разрешения) - показываем MAC. */
    fun pickList(devices: List<BtPickRaw>): List<BtPick> =
        devices.filterNot { isWearableAudio(it.deviceClass) }
            .map { BtPick(it.name?.takeIf(String::isNotBlank) ?: it.mac, it.mac) }
            .sortedBy { it.name.lowercase() }

    /** Класс устройства «наушники/гарнитура/колонка» (BluetoothClass.Device.AUDIO_VIDEO_*). */
    fun isWearableAudio(deviceClass: Int): Boolean = deviceClass in WEARABLE_CLASSES

    // HEADPHONES, WEARABLE_HEADSET, PORTABLE_AUDIO, LOUDSPEAKER, HIFI_AUDIO; машины - CAR_AUDIO 0x420 / HANDSFREE 0x408
    private val WEARABLE_CLASSES = setOf(0x418, 0x404, 0x41C, 0x414, 0x428)
}

/** Сопряжённые устройства для выбора магнитолы. Без BLUETOOTH_CONNECT (31+) пусто. */
@SuppressLint("MissingPermission")
fun bondedForPick(context: Context): List<BtPick> {
    if (Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return emptyList()
    return try {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        CarPlayBtPolicy.pickList(adapter.bondedDevices.orEmpty().map { BtPickRaw(it.name, it.address, it.bluetoothClass?.deviceClass ?: 0) })
    } catch (e: SecurityException) {
        emptyList()
    }
}

/** Пропускает не чаще раза в [intervalMs]; время передаёт вызывающий (SystemClock.uptimeMillis). */
class LogThrottle(private val intervalMs: Long) {
    private var last: Long? = null

    fun allow(nowMs: Long): Boolean {
        val l = last
        if (l != null && nowMs - l <= intervalMs) return false
        last = nowMs
        return true
    }
}

/**
 * Клиент RFCOMM к ГУ (iPhone-роль): телефон сам подключается к сервису …caff, который ГУ держит в SDP.
 * Сервер …cafe тут не нужен (его слушает только тестовый стенд). Цель - MAC из [target]; пусто - автоподбор.
 * Все BT-вызовы идут с демон-нити; [onLink] блокирующий и возвращается, когда iAP2-сессия кончилась.
 */
class CarPlayBluetooth(
    private val context: Context,
    private val log: (String) -> Unit,
    private val target: () -> String?,
) {
    private val currentSocket = AtomicReference<BluetoothSocket?>(null)

    /**
     * Поколение нити: start() и stop() его увеличивают. Нить, застрявшая в connect(), после stop() закрытием
     * сокета выходит по несовпадению поколения: зомби-нити рвали ГУ (cardeck, 2026-10-11).
     */
    private val generation = AtomicLong(0)
    private var thread: Thread? = null

    @Volatile private var running = false

    /** Есть ли у устройства сервис …caff: SDP дорогой, помним до stop(). */
    private val iap2Cache = ConcurrentHashMap<String, Boolean>()
    private val skipped = java.util.Collections.synchronizedSet(HashSet<String>())

    fun hasPermission(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    @Synchronized
    fun start(busy: () -> Boolean, onLink: (DuplexStream, String, Boolean) -> Unit): Boolean {
        if (running) return true
        if (!hasPermission()) {
            log("BT: нет разрешения BLUETOOTH_CONNECT, клиент не запущен")
            return false
        }
        val adapter = runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull()
        if (adapter == null || !adapter.isEnabled) {
            log("BT: Bluetooth недоступен или выключен, клиент не запущен")
            return false
        }
        iap2Cache.clear()
        skipped.clear()
        running = true
        val gen = generation.incrementAndGet()
        log("BT: клиент запущен, цель " + (target()?.let { "задана" } ?: "не задана (автоподбор)"))
        thread = Thread({ loop(gen, adapter, busy, onLink) }, "carplay-bt-client").apply {
            isDaemon = true
            start()
        }
        return true
    }

    @Synchronized
    fun stop() {
        running = false
        generation.incrementAndGet()
        currentSocket.getAndSet(null)?.let { runCatching { it.close() } }
        thread?.interrupt()
        thread = null
    }

    private fun alive(gen: Long) = running && generation.get() == gen

    @SuppressLint("MissingPermission")
    private fun loop(gen: Long, adapter: BluetoothAdapter, busy: () -> Boolean, onLink: (DuplexStream, String, Boolean) -> Unit) {
        val failThrottle = LogThrottle(FAILURE_LOG_THROTTLE_MS)
        val missingThrottle = LogThrottle(FAILURE_LOG_THROTTLE_MS)
        while (alive(gen)) {
            if (busy()) {
                sleep(BUSY_POLL_MS)
                continue
            }
            val bonded = runCatching { adapter.bondedDevices?.toList().orEmpty() }.getOrDefault(emptyList())
            val byMac = bonded.associateBy { it.address.uppercase() }
            val targetMac = target()
            val picked = CarPlayBtPolicy.candidates(
                bonded.map { d ->
                    val wearable = CarPlayBtPolicy.isWearableAudio(runCatching { d.bluetoothClass?.deviceClass }.getOrNull() ?: 0)
                    // наушники не трогаем даже SDP-пробой
                    BondedBt(d.address, !wearable && hasIap2(d), wearable)
                },
                targetMac,
            )
            if (picked.isEmpty()) {
                if (missingThrottle.allow(SystemClock.uptimeMillis())) {
                    log(if (targetMac != null) "BT: цель не в списке сопряжённых, сопрягите её в настройках Bluetooth"
                    else "BT: нет сопряжённых устройств, сопрягите ГУ в настройках Bluetooth")
                }
                sleep(NO_CANDIDATES_MS)
                continue
            }
            var socket: BluetoothSocket? = null
            var peer = ""
            for (b in picked) {
                if (!alive(gen)) return
                val device = byMac[b.mac.uppercase()] ?: continue
                val name = runCatching { device.name }.getOrNull() ?: device.address
                runCatching { adapter.cancelDiscovery() }
                // Автоподбор: наушники и часы без …caff не трогаем, их аудио не рвём.
                if (targetMac == null && !awaitIap2(device)) {
                    if (skipped.add(device.address)) log("BT: пропускаю «$name»: нет сервиса iAP2")
                    continue
                }
                // ГУ не открывает окно iAP2, пока HFP/A2DP подняты (Audi MIB3, cardeck BtProfiles).
                val dropped = CarPlayBtProfiles.disconnect(context, device)
                if (dropped.isNotEmpty() && failThrottle.allow(SystemClock.uptimeMillis())) {
                    log("BT: у «$name» были подняты профили ${dropped.joinToString("/")}, отключила")
                }
                val s = tryConnect(device)
                if (s != null) {
                    socket = s
                    peer = name
                    break
                }
                if (failThrottle.allow(SystemClock.uptimeMillis())) {
                    log("BT: не удалось подключиться к «$name» (ГУ не готова), повтор через 3 с")
                }
            }
            if (socket == null) {
                sleep(RETRY_MS)
                continue
            }
            if (!alive(gen)) {
                currentSocket.getAndSet(null)?.let { runCatching { it.close() } }
                return
            }
            log("BT: RFCOMM к «$peer» установлен")
            val s = socket
            val stream = StreamDuplexStream(s.inputStream, s.outputStream) { runCatching { s.close() } }
            try {
                onLink(stream, peer, false)
            } catch (e: Exception) {
                log("BT: сессия с «$peer» упала: ${e.message}")
            } finally {
                currentSocket.compareAndSet(s, null)
                runCatching { s.close() }
            }
            sleep(RETRY_MS)
        }
    }

    @SuppressLint("MissingPermission")
    private fun hasIap2(device: BluetoothDevice): Boolean =
        iap2Cache[device.address] ?: runCatching { device.uuids?.any { it.uuid == ACCESSORY_UUID } == true }.getOrDefault(false)

    /** uuids из кэша системы; нет - fetchUuidsWithSdp и ACTION_UUID до 2,5 с. Итог кэшируем до stop(). */
    @SuppressLint("MissingPermission")
    private fun awaitIap2(device: BluetoothDevice): Boolean {
        iap2Cache[device.address]?.let { return it }
        fun cachedHas() = runCatching { device.uuids?.any { it.uuid == ACCESSORY_UUID } == true }.getOrDefault(false)
        if (cachedHas()) return true.also { iap2Cache[device.address] = true }
        val latch = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                @Suppress("DEPRECATION")
                val hit = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                if (hit?.address == device.address) latch.countDown()
            }
        }
        val started = runCatching {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothDevice.ACTION_UUID), ContextCompat.RECEIVER_EXPORTED)
            device.fetchUuidsWithSdp()
        }.getOrDefault(false)
        if (started) {
            try {
                latch.await(SDP_PROBE_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        runCatching { context.unregisterReceiver(receiver) }
        return cachedHas().also { iap2Cache[device.address] = it }
    }

    /** Сокет заносим в [currentSocket] до connect(): stop() закрытием прерывает блокирующий connect. */
    @SuppressLint("MissingPermission")
    private fun tryConnect(device: BluetoothDevice): BluetoothSocket? {
        val socket = try {
            device.createRfcommSocketToServiceRecord(ACCESSORY_UUID)
        } catch (_: IOException) {
            return null
        }
        currentSocket.set(socket)
        return try {
            socket.connect()
            socket
        } catch (_: IOException) {
            currentSocket.compareAndSet(socket, null)
            runCatching { socket.close() }
            null
        }
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }

    companion object {
        /** Сервис ГУ (аксессуар); у телефона-iPhone …cafe, он здесь не нужен. */
        val ACCESSORY_UUID: UUID = UUID.fromString("00000000-deca-fade-deca-deafdecacaff")
        private const val RETRY_MS = 3_000L
        private const val BUSY_POLL_MS = 2_000L
        private const val NO_CANDIDATES_MS = 9_000L
        private const val FAILURE_LOG_THROTTLE_MS = 15_000L
        private const val SDP_PROBE_MS = 2_500L
    }
}

/**
 * Отключение HFP/A2DP/LE Audio у устройства. `disconnect(BluetoothDevice)` у профилей - @SystemApi, зовём рефлексией
 * (хватает BLUETOOTH_CONNECT). Только с фоновой нити: колбэк getProfileProxy идёт через главный Looper.
 * Всё в runCatching: сбой не должен ронять подключение.
 */
internal object CarPlayBtProfiles {
    private val profiles = listOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP, BluetoothProfile.LE_AUDIO)
    private val proxies = HashMap<Int, BluetoothProfile>()

    private fun name(p: Int) = when (p) {
        BluetoothProfile.HEADSET -> "HFP"
        BluetoothProfile.A2DP -> "A2DP"
        BluetoothProfile.LE_AUDIO -> "LE_AUDIO"
        else -> "profile$p"
    }

    private fun connected(context: Context, mac: String): List<Pair<Int, BluetoothProfile>> =
        profiles.mapNotNull { id ->
            val p = proxy(context, id) ?: return@mapNotNull null
            val on = runCatching { p.connectedDevices.any { it.address.equals(mac, ignoreCase = true) } }.getOrDefault(false)
            if (on) id to p else null
        }

    /** Имена профилей, бывших в сети (пусто - ничего не делали). */
    @SuppressLint("MissingPermission")
    fun disconnect(context: Context, device: BluetoothDevice): List<String> = runCatching {
        val mac = device.address
        val before = connected(context, mac)
        if (before.isEmpty()) return@runCatching emptyList()
        for ((_, p) in before) {
            runCatching { p.javaClass.getMethod("disconnect", BluetoothDevice::class.java).invoke(p, device) }
        }
        if (!awaitOff(context, mac, 1_500L)) {
            runCatching { BluetoothDevice::class.java.getMethod("disconnect").invoke(device) }
            awaitOff(context, mac, 500L)
        }
        before.map { name(it.first) }
    }.getOrDefault(emptyList())

    private fun awaitOff(context: Context, mac: String, timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (connected(context, mac).isEmpty()) return true
            try {
                Thread.sleep(120)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return connected(context, mac).isEmpty()
    }

    private fun proxy(context: Context, profile: Int): BluetoothProfile? {
        synchronized(proxies) { proxies[profile]?.let { return it } }
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return null
        val latch = CountDownLatch(1)
        val ref = AtomicReference<BluetoothProfile?>(null)
        val asked = runCatching {
            adapter.getProfileProxy(context.applicationContext, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(id: Int, service: BluetoothProfile) {
                    ref.set(service)
                    latch.countDown()
                }

                override fun onServiceDisconnected(id: Int) {
                    synchronized(proxies) { proxies.remove(id) }
                    latch.countDown()
                }
            }, profile)
        }.getOrDefault(false)
        if (!asked || !latch.await(1_200, TimeUnit.MILLISECONDS)) return null
        return ref.get()?.also { synchronized(proxies) { proxies[profile] = it } }
    }
}
