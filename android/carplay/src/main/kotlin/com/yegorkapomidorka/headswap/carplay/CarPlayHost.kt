package com.yegorkapomidorka.headswap.carplay

import io.github.shaonialife.cardeck.iap2.Iap2SenderSession
import io.github.shaonialife.cardeck.input.ConsumerKeys
import io.github.shaonialife.cardeck.transport.DuplexStream

/**
 * Всё, что CarPlay-сессии нужно от телефона. Реализует приложение (Bluetooth, Wi-Fi машины, mDNS, экран+энкодер,
 * инжект тача, захват звука, хранилище). Протокол и порядок шагов живут в [CarPlaySession], сюда не протекают.
 * Методы с пометкой «блокирующий» зовутся с рабочих нитей сессии, не с главной.
 */
interface CarPlayHost {
    fun log(line: String)

    /** Ключи pairing (Ed25519), память длины MFi и аудиопрофилей по ГУ. Переживает перезапуск. */
    val store: KeyValueStore

    /** Настоящий BT-MAC телефона. Заглушку [PLACEHOLDER_MAC] ГУ молча отвергает. */
    fun bluetoothMac(): String

    /** Имя устройства для iAP2 0x4E09. */
    fun deviceName(): String

    /** Регистрация `_carplay-ctrl._tcp` (привязанная к сети машины). */
    val mdns: MdnsRegistrar

    /**
     * Поднять RFCOMM: клиент к машине (UUID …caff) и сервер (UUID …cafe). Каждое установленное соединение отдаётся
     * в [onLink] с нити RFCOMM хоста; закрытие потока — дело сессии. [onLink] блокирующий: возвращается, когда
     * iAP2-сессия закончилась (как connectLoop оригинала) — только после этого клиент может подключаться заново.
     * `inbound` = true для соединения, пришедшего на сервер (…cafe): у него другие таймаут и имена нитей.
     * Пока [busy] = true, клиент не подключается заново (идёт трансляция или соединение на сервере).
     */
    fun startBluetooth(
        busy: () -> Boolean,
        onLink: (stream: DuplexStream, peer: String, inbound: Boolean) -> Unit,
    )

    fun stopBluetooth()

    /** Сеть машины, если телефон уже в ней (иначе null). */
    fun currentCarNetwork(): CarNetworkLink?

    /** Блокирующий: войти в Wi-Fi ГУ по данным из iAP2. null — не удалось или отменено. */
    fun joinCarWifi(
        config: Iap2SenderSession.WifiConfiguration,
        timeoutMs: Long,
        isCancelled: () -> Boolean,
    ): CarNetworkLink?

    fun releaseCarWifi()

    /** Поиск `_airplay._tcp` в сети машины; [accept] отсекает чужие устройства. */
    fun airplayBrowser(
        network: CarNetworkLink,
        accept: (AirplayService) -> Boolean,
    ): AirplayBrowser

    /** Размер и частота потока по `/info` ГУ (масштаб и fps — настройки приложения). Чётные ширина и высота. */
    fun screenSpec(
        displayWidth: Int,
        displayHeight: Int,
        displayMaxFps: Int,
    ): ScreenSpec

    /** Поднять виртуальный экран и H.264-энкодер, кадры отдавать в [sink]. null — не получилось. */
    fun startScreen(
        spec: ScreenSpec,
        sink: ScreenSink,
    ): ScreenHandle?

    /** Касание в пикселях потока ([ScreenSpec]); слот 0..1. */
    fun onTouch(
        slot: Int,
        x: Int,
        y: Int,
        down: Boolean,
    )

    fun onMediaKey(key: ConsumerKeys.Key)

    /** Захват звука возможен (выдано разрешение). Проверяется до audio SETUP: без захвата поток не договариваем. */
    fun pcmAvailable(): Boolean = true

    /** Захват звука телефона, PCM16 LE. null — захват недоступен (сессия идёт без звука). */
    fun openPcm(
        sampleRate: Int,
        channels: Int,
    ): PcmSource?

    /** AAC-LC энкодер; null — только PCM-профили. */
    fun aacEncoder(
        sampleRate: Int,
        channels: Int,
    ): AacEncoder? = null

    fun muteMedia() {}

    fun restoreMedia() {}

    /** Для статуса в UI: фаза подключения или причина отказа, одной строкой. Пустая строка — сбросить. */
    fun onPhase(phase: String) {}

    /** Трансляция закончилась (ГУ закрыла поток, сеть пропала, отказ SETUP). */
    fun onStreamEnded(reason: String) {}
}

/** Сеть машины: сокеты к ГУ идут через неё ([NetBinding]), интернет остаётся на основной сети. */
interface CarNetworkLink : NetBinding {
    /** Идентичность сети для сравнения (android.net.Network в приложении). */
    val id: Any
    val ssid: String?

    fun gateway(): String?

    fun localIpv4(): String?

    fun localIpv6(): List<String>
}

data class AirplayService(
    val name: String,
    val hosts: List<String>,
    val port: Int,
    val txt: Map<String, String>,
)

interface AirplayBrowser {
    fun start()

    fun stop()

    fun resetCache()

    /** Блокирующий: ждать найденный сервис до [timeoutMs]; 0 — только кэш. */
    fun awaitEndpoint(timeoutMs: Long): AirplayService?
}

data class ScreenSpec(
    val width: Int,
    val height: Int,
    val fps: Int,
)

/** Куда энкодер приложения отдаёт H.264 (Annex-B, 4-байтные стартовые коды). Реализует сессия поверх VideoSender. */
interface ScreenSink {
    fun sendConfig(csdAnnexB: ByteArray)

    fun sendFrame(
        annexB: ByteArray,
        keyFrame: Boolean,
        ptsUs: Long,
    )
}

interface ScreenHandle {
    fun requestKeyFrame()

    fun stop()
}
