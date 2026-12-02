package com.yegorkapomidorka.headswap.carplay

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.yegorkapomidorka.headswap.link.car.CarNetwork
import io.github.shaonialife.cardeck.iap2.Iap2SenderSession
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory

/**
 * Защита из iAP2 0x5703 → ровно та защита, с которой просим сеть у [CarNetwork]: 0 открытая, 2/3/неизвестная WPA2
 * (3 = WPA3 transition, WPA2-PSK принимает), 4 WPA3-only. null - не поддерживаем: WEP (WifiNetworkSpecifier его не умеет)
 * или нет пароля у защищённой сети.
 */
internal fun carPlayWifiSec(securityType: Int, hasPass: Boolean): String? = when (securityType) {
    0 -> "open"
    1 -> null
    4 -> if (hasPass) "wpa3" else null
    else -> if (hasPass) "wpa2" else null
}

/** IPv6 из LinkAddress/InetAddress без `%scope` и `/prefix`. */
internal fun stripAddrSuffix(addr: String): String = addr.substringBefore('%').substringBefore('/')

/** Сеть машины как Network: сокеты к ГУ через неё, интернет остаётся на основной сети (bindProcessToNetwork не зовём). */
class AndroidCarNetworkLink(
    val network: Network,
    private val cm: ConnectivityManager,
    override val ssid: String?,
) : CarNetworkLink {
    override val id: Any = network

    /** createSocket() без адреса даёт несвязанный сокет, уже привязанный к сети (Network.NetworkBoundSocketFactory). */
    override val socketFactory: SocketFactory = network.socketFactory

    override fun bindUdp(socket: DatagramSocket) = network.bindSocket(socket)

    private fun props(): LinkProperties? = try {
        cm.getLinkProperties(network)
    } catch (_: Exception) {
        null
    }

    /** Шлюз по умолчанию = ГУ; IPv4 в приоритете, иначе IPv6 без scope. */
    override fun gateway(): String? {
        val gws = props()?.routes?.filter { it.isDefaultRoute }?.mapNotNull { it.gateway } ?: return null
        val gw = gws.firstOrNull { it is Inet4Address } ?: gws.firstOrNull() ?: return null
        return gw.hostAddress?.let(::stripAddrSuffix)
    }

    override fun localIpv4(): String? =
        props()?.linkAddresses?.firstNotNullOfOrNull { (it.address as? Inet4Address)?.hostAddress }

    override fun localIpv6(): List<String> =
        props()?.linkAddresses?.mapNotNull { (it.address as? Inet6Address)?.hostAddress?.let(::stripAddrSuffix) }.orEmpty()
}

/**
 * Вход в Wi-Fi машины для CarPlay поверх [CarNetwork] (specifier по SSID из iAP2, режим [CarNetwork.request] `exactSec`).
 * Свой экземпляр [CarNetwork], не общий с CarLife: состояния не пересекаются.
 */
class CarPlayNetwork(context: Context, private val log: (String) -> Unit) {
    private val app = context.applicationContext
    private val cm = app.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val net = CarNetwork(app)
    private val link = AtomicReference<AndroidCarNetworkLink?>(null)
    private val generation = AtomicInteger()

    /** Сеть машины пропала после входа (зовётся на главной нити; [release] её не вызывает). */
    @Volatile var onLost: (() -> Unit)? = null

    fun currentLink(): AndroidCarNetworkLink? = link.get()

    /** Блокирующий; null - не поддерживаем защиту, отказ/таймаут системы или отмена. */
    fun joinBlocking(
        config: Iap2SenderSession.WifiConfiguration,
        timeoutMs: Long,
        isCancelled: () -> Boolean,
    ): AndroidCarNetworkLink? {
        val sec = carPlayWifiSec(config.securityType, config.passphrase.isNotEmpty())
        if (sec == null) {
            log("CarPlay Wi-Fi: защита ${config.securityType} не поддерживается или нет пароля")
            return null
        }
        release()
        val gen = generation.get()
        val latch = CountDownLatch(1)
        val result = AtomicReference<AndroidCarNetworkLink?>(null)
        main.post {
            if (generation.get() != gen) return@post
            net.request(
                config.ssid, if (sec == "open") "" else config.passphrase, timeoutMs,
                onAvailable = { n ->
                    if (generation.get() == gen) {
                        val l = AndroidCarNetworkLink(n, cm, config.ssid)
                        link.set(l)
                        result.set(l)
                        latch.countDown()
                    }
                },
                onUnavailable = { reason ->
                    if (generation.get() == gen) {
                        log("CarPlay Wi-Fi: сеть недоступна ($reason)")
                        latch.countDown()
                    }
                },
                onLost = {
                    if (generation.get() == gen) {
                        link.set(null)
                        log("CarPlay Wi-Fi: сеть машины пропала")
                        onLost?.invoke()
                    }
                },
                exactSec = sec,
            )
        }
        // timeoutMs отсчитывает сама система (requestNetwork); запас на случай, когда колбэк не придёт
        val deadline = SystemClock.uptimeMillis() + timeoutMs + 3_000
        try {
            while (!latch.await(200, TimeUnit.MILLISECONDS)) {
                if (isCancelled() || SystemClock.uptimeMillis() >= deadline) {
                    release()
                    return null
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            release()
            return null
        }
        return result.get().also { if (it == null) release() }
    }

    /** Снять запрос и сеть. Можно звать с любой нити и сколько угодно раз. */
    fun release() {
        generation.incrementAndGet()
        link.set(null)
        main.post { net.release("carplay") }
    }
}
