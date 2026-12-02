package com.yegorkapomidorka.headswap.carplay

import android.content.Context
import androidx.annotation.RequiresApi
import com.yegorkapomidorka.headswap.dex.DexPrefs
import io.github.shaonialife.cardeck.iap2.Iap2SenderSession
import io.github.shaonialife.cardeck.input.ConsumerKeys
import io.github.shaonialife.cardeck.transport.DuplexStream

/**
 * Склейка [CarPlaySession] с телефоном: каждый метод - вызов готовой части из этого пакета.
 * Нужен API 33 (NSD с привязкой к сети), поэтому создавать только после проверки SDK_INT (см. [CarPlayService]).
 *
 * Адреса `_airplay._tcp` приходят с `%scope` (fe80::1%wlan0). Фильтр сессии `EndpointHosts.isSameNetwork` scope срезает сам
 * (link-local принимает как есть, global сверяет по /64 без scope), а `localIpv6()` отдаёт адреса без scope. Поэтому
 * здесь адреса не нормализуем: scope нужен дальше, чтобы подключиться к link-local адресу.
 */
@RequiresApi(33)
class AndroidCarPlayHost(
    context: Context,
    private val logSink: (String) -> Unit,
    private val onStatus: (CarPlayPhase) -> Unit,
) : CarPlayHost {
    private val app = context.applicationContext
    private val network = CarPlayNetwork(app, logSink)
    private val bluetooth = CarPlayBluetooth(app, logSink) { DexPrefs(app).carPlayTargetMac }

    /** Сессия ставится после создания: ей нужен хост, а хосту - она (потеря сети машины). */
    @Volatile var session: CarPlaySession? = null

    @Volatile private var screen: CarPlayScreen? = null

    init {
        network.onLost = { session?.onCarNetworkLost() }
    }

    override fun log(line: String) = logSink(line)

    override val store: KeyValueStore = SharedPrefsKeyValueStore(app)

    override fun bluetoothMac(): String = CarPlayIdentity.bluetoothMac(app)

    override fun deviceName(): String = CarPlayIdentity.deviceName(app)

    override val mdns: MdnsRegistrar = NsdMdnsRegistrar(app, { network.currentLink()?.network }, logSink)

    override fun startBluetooth(
        busy: () -> Boolean,
        onLink: (stream: DuplexStream, peer: String, inbound: Boolean) -> Unit,
    ) {
        if (!bluetooth.start(busy, onLink)) {
            log("PHASE: Bluetooth: клиент не запустился (разрешение или адаптер)")
            onPhase(CarPlayPhase.BT_UNAVAILABLE)
        }
    }

    override fun stopBluetooth() = bluetooth.stop()

    override fun currentCarNetwork(): CarNetworkLink? = network.currentLink()

    override fun joinCarWifi(
        config: Iap2SenderSession.WifiConfiguration,
        timeoutMs: Long,
        isCancelled: () -> Boolean,
    ): CarNetworkLink? = network.joinBlocking(config, timeoutMs, isCancelled)

    override fun releaseCarWifi() = network.release()

    override fun airplayBrowser(network: CarNetworkLink, accept: (AirplayService) -> Boolean): AirplayBrowser {
        val link = network as? AndroidCarNetworkLink ?: error("сеть машины не AndroidCarNetworkLink: ${network.javaClass.name}")
        return NsdAirplayBrowser(app, link.network, accept, logSink)
    }

    override fun screenSpec(displayWidth: Int, displayHeight: Int, displayMaxFps: Int): ScreenSpec =
        CarPlayScreen.screenSpecFor(displayWidth, displayHeight, displayMaxFps, DexPrefs(app).desktopFps.fixed)

    override fun startScreen(spec: ScreenSpec, sink: ScreenSink): ScreenHandle? {
        CarPlayService.setVideo(spec)
        return CarPlayScreen.startScreen(app, spec, sink, logSink) { reason ->
            log("STREAM ENDED: экран: $reason")
            onPhase(CarPlayPhase.SCREEN_LOST)
        }.also { screen = it }
    }

    override fun onTouch(slot: Int, x: Int, y: Int, down: Boolean) {
        screen?.touch(slot, x, y, down)
    }

    override fun onMediaKey(key: ConsumerKeys.Key) = CarPlayMedia.send(app, key, logSink)

    override fun pcmAvailable(): Boolean = CarPlayPcm.available(app)

    override fun openPcm(sampleRate: Int, channels: Int): PcmSource = CarPlayPcm(app, sampleRate, channels, logSink)

    // shortcut: aacEncoder = null, AAC-LC профили не предлагаются, остаются PCM-профили; AAC добавить, если ГУ потребует AAC
    override fun aacEncoder(sampleRate: Int, channels: Int): AacEncoder? = null

    // shortcut: громкость медиа телефона не трогаем (ГУ играет звук поверх, телефон тоже звучит), для режима «звук только в машине»
    override fun muteMedia() = log("CarPlay: muteMedia не реализован")

    override fun restoreMedia() = log("CarPlay: restoreMedia не реализован")

    override fun onPhase(phase: CarPlayPhase) = onStatus(phase)
}
