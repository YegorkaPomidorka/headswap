package com.yegorkapomidorka.headswap.carplay

import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import io.github.shaonialife.cardeck.iap2.Iap2SenderSession
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** TXT-значение: UTF-8 без хвостовых нулей (так делает cardeck); null - пустая строка. */
internal fun txtValue(bytes: ByteArray?): String = bytes?.toString(Charsets.UTF_8)?.trimEnd { it.code == 0 }.orEmpty()

internal fun txtMap(attrs: Map<String, ByteArray?>?): Map<String, String> =
    attrs.orEmpty().mapValues { txtValue(it.value) }

/**
 * Регистрация mDNS через NsdManager с привязкой к сети машины ([NsdServiceInfo.setNetwork], API 33).
 * Новый [NsdManager.RegistrationListener] на каждую регистрацию: повтор того же даёт «listener already in use».
 */
@RequiresApi(33)
class NsdMdnsRegistrar(
    context: Context,
    private val networkProvider: () -> Network?,
    private val log: (String) -> Unit = {},
) : MdnsRegistrar {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)

    private class Reg(val listener: NsdManager.RegistrationListener) : MdnsRegistrar.Registration

    override fun register(
        serviceName: String,
        type: String,
        port: Int,
        txt: Map<String, String>,
        listener: MdnsRegistrar.Listener,
    ): MdnsRegistrar.Registration {
        val network = networkProvider()
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            serviceType = type
            this.port = port
            txt.forEach { (k, v) -> setAttribute(k, v) }
            if (network != null) setNetwork(network)
        }
        if (network == null) log("NSD: сети машины нет, регистрация $type на всех сетях")
        val l = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                log("NSD: регистрация $type не удалась code=$errorCode")
                listener.onFailed(errorCode)
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                log("NSD: снятие $type не удалось code=$errorCode")
            }

            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                log("NSD: зарегистрирован ${serviceInfo.serviceName} $type :$port net=${network ?: "all"}")
                listener.onRegistered(serviceInfo.serviceName)
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                log("NSD: снят ${serviceInfo.serviceName}")
            }
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
        return Reg(l)
    }

    override fun unregister(registration: MdnsRegistrar.Registration) {
        try {
            nsd.unregisterService((registration as Reg).listener)
        } catch (e: IllegalArgumentException) {      // регистрация ещё не дошла или уже снята
            log("NSD: unregister пропущен (${e.message})")
        }
    }
}

/**
 * Поиск `_airplay._tcp` в сети машины. discoverServices с Network - API 33. Разбор: registerServiceInfoCallback (API 34+,
 * даёт все hostAddresses и обновления), на 33 - resolveService (один адрес). DiscoveryRequest не берём: он только с
 * расширением SDK (API 35 / T-ext 12).
 */
@RequiresApi(33)
class NsdAirplayBrowser(
    context: Context,
    private val network: Network,
    private val accept: (AirplayService) -> Boolean,
    private val log: (String) -> Unit,
) : AirplayBrowser {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
    private var executor: ScheduledExecutorService? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val infoCallbacks = ConcurrentHashMap<String, NsdManager.ServiceInfoCallback>()

    @Volatile private var resolved: AirplayService? = null

    @Synchronized
    override fun start() {
        if (discovery != null) return
        val ex = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "carplay-nsd").apply { isDaemon = true } }
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = log("NSD: поиск не стартовал code=$errorCode")

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = log("NSD: стоп поиска code=$errorCode")

            override fun onDiscoveryStarted(serviceType: String) = log("NSD: ищем $serviceType")

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                log("NSD: найден ${serviceInfo.serviceName}")
                resolve(serviceInfo, 3)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                log("NSD: пропал ${serviceInfo.serviceName}")
                infoCallbacks.remove(serviceInfo.serviceName)?.let { runCatching { nsd.unregisterServiceInfoCallback(it) } }
            }
        }
        executor = ex
        discovery = l
        nsd.discoverServices(AIRPLAY_TYPE, NsdManager.PROTOCOL_DNS_SD, network, ex, l)
    }

    @Synchronized
    override fun stop() {
        val l = discovery ?: return
        discovery = null
        runCatching { nsd.stopServiceDiscovery(l) }
        infoCallbacks.values.forEach { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        infoCallbacks.clear()
        executor?.shutdown()
        executor = null
    }

    override fun resetCache() {
        resolved = null
    }

    override fun awaitEndpoint(timeoutMs: Long): AirplayService? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (resolved == null && SystemClock.uptimeMillis() < deadline) {
            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        return resolved
    }

    private fun resolve(found: NsdServiceInfo, attempts: Int) {
        val ex = executor ?: return
        if (Build.VERSION.SDK_INT >= 34) {
            watch(found, ex)
            return
        }
        @Suppress("DEPRECATION")
        nsd.resolveService(found, ex, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && attempts > 1) {
                    ex.schedule({ resolve(serviceInfo, attempts - 1) }, 200, TimeUnit.MILLISECONDS)
                } else {
                    log("NSD: разбор ${serviceInfo.serviceName} code=$errorCode")
                }
            }

            @Suppress("DEPRECATION")
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) = handle(serviceInfo, listOfNotNull(serviceInfo.host))
        })
    }

    @RequiresApi(34)
    private fun watch(found: NsdServiceInfo, ex: ScheduledExecutorService) {
        val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = log("NSD: разбор ${found.serviceName} code=$errorCode")

            override fun onServiceUpdated(serviceInfo: NsdServiceInfo) = handle(serviceInfo, serviceInfo.hostAddresses)

            override fun onServiceLost() = Unit

            override fun onServiceInfoCallbackUnregistered() = Unit
        }
        infoCallbacks.put(found.serviceName, cb)?.let { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        nsd.registerServiceInfoCallback(found, ex, cb)
    }

    private fun handle(info: NsdServiceInfo, addrs: List<java.net.InetAddress>) {
        val svc = AirplayService(
            name = info.serviceName,
            hosts = addrs.mapNotNull { it.hostAddress },
            port = info.port,
            txt = txtMap(info.attributes),
        )
        if (svc.hosts.isEmpty()) return
        val ok = accept(svc)
        log("NSD: ${svc.name} -> ${svc.hosts}:${svc.port}${if (ok) "" else " (чужой, пропускаем)"} txt=${svc.txt}")
        if (ok) resolved = svc
    }

    companion object {
        const val AIRPLAY_TYPE = "_airplay._tcp"
    }
}

/**
 * Debug-проба без машины: войти в точку доступа (WPA2) как в CarPlay, зарегистрировать `_carplay-ctrl._tcp` и 30 с
 * искать `_airplay._tcp` в той же сети. Отвечает на вопрос, работает ли mDNS через NsdManager в сети из specifier.
 * Своя нить, возвращается сразу; весь результат - в [log].
 */
object CarPlayNetProbe {
    private const val JOIN_MS = 60_000L
    private const val WATCH_MS = 30_000L

    @RequiresApi(33)
    fun run(context: Context, ssid: String, pass: String, log: (String) -> Unit) {
        Thread({
            val net = CarPlayNetwork(context, log)
            var browser: NsdAirplayBrowser? = null
            var reg: MdnsRegistrar.Registration? = null
            val registrar = NsdMdnsRegistrar(context, { net.currentLink()?.network }, log)
            val server = ServerSocket(0)
            try {
                val link = net.joinBlocking(Iap2SenderSession.WifiConfiguration(ssid, pass, 0, 2), JOIN_MS) { false }
                if (link == null) {
                    log("probe: в сеть войти не удалось")
                    return@Thread
                }
                log("probe: в сети, gw=${link.gateway()} v4=${link.localIpv4()} v6=${link.localIpv6()}")
                reg = registrar.register(
                    "sender", "_carplay-ctrl._tcp", server.localPort,
                    mapOf("id" to "00:11:22:33:44:55", "srcvers" to "950.7.1"),
                    object : MdnsRegistrar.Listener {
                        override fun onRegistered(serviceName: String) = log("probe: ctrl зарегистрирован как $serviceName :${server.localPort}")

                        override fun onFailed(errorCode: Int) = log("probe: ctrl регистрация code=$errorCode")
                    },
                )
                Thread({
                    try {
                        while (true) server.accept().use { log("probe: входящее от ${it.remoteSocketAddress}") }
                    } catch (_: Exception) {      // server закрыт
                    }
                }, "carplay-probe-accept").apply { isDaemon = true }.start()
                browser = NsdAirplayBrowser(context, link.network, { true }, log).also { it.start() }
                Thread.sleep(WATCH_MS)
            } catch (e: Exception) {
                log("probe: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                browser?.stop()
                reg?.let { registrar.unregister(it) }
                runCatching { server.close() }
                net.release()
                log("probe: готово")
            }
        }, "carplay-net-probe").start()
    }
}
