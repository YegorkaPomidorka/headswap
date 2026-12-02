package com.yegorkapomidorka.headswap.carplay

import java.net.DatagramSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import javax.net.SocketFactory

// Швы между протокольным ядром (io.github.shaonialife.cardeck.*) и платформой.
// Ядро остаётся чистым JVM; Android-реализации пишет приложение.

/** Заглушка BT-MAC, пока настоящий не получен (так же, как в оригинале). */
const val PLACEHOLDER_MAC = "02:00:00:00:00:00"

/** Монотонные миллисекунды (замена SystemClock.uptimeMillis). */
internal fun uptimeMillis(): Long = System.nanoTime() / 1_000_000L

/**
 * Замена SharedPreferences. Один экземпляр = корень хранилища; [scope] даёт именованное
 * подхранилище (аналог файла getSharedPreferences(name)), независимое по ключам и [clear].
 */
interface KeyValueStore {
    fun scope(name: String): KeyValueStore

    fun getString(key: String): String?

    fun getInt(
        key: String,
        default: Int,
    ): Int

    fun getBoolean(
        key: String,
        default: Boolean,
    ): Boolean

    fun putString(
        key: String,
        value: String,
    )

    fun putInt(
        key: String,
        value: Int,
    )

    fun putBoolean(
        key: String,
        value: Boolean,
    )

    fun remove(key: String)

    /** Очищает только это (под)хранилище. */
    fun clear()

    /** Снимок всех пар (значения: String / Int / Boolean). */
    fun all(): Map<String, Any?>
}

/** Хранилище в памяти (тесты, режим «без памяти между запусками»). */
class InMemoryKeyValueStore : KeyValueStore {
    private val values = ConcurrentHashMap<String, Any>()
    private val scopes = ConcurrentHashMap<String, InMemoryKeyValueStore>()

    override fun scope(name: String): KeyValueStore = scopes.computeIfAbsent(name) { InMemoryKeyValueStore() }

    override fun getString(key: String): String? = values[key] as? String

    override fun getInt(
        key: String,
        default: Int,
    ): Int = values[key] as? Int ?: default

    override fun getBoolean(
        key: String,
        default: Boolean,
    ): Boolean = values[key] as? Boolean ?: default

    override fun putString(
        key: String,
        value: String,
    ) {
        values[key] = value
    }

    override fun putInt(
        key: String,
        value: Int,
    ) {
        values[key] = value
    }

    override fun putBoolean(
        key: String,
        value: Boolean,
    ) {
        values[key] = value
    }

    override fun remove(key: String) {
        values.remove(key)
    }

    override fun clear() {
        values.clear()
    }

    override fun all(): Map<String, Any?> = HashMap(values)
}

/**
 * Сокеты в сеть ГУ без bindProcessToNetwork (интернет приложения остаётся на основной сети).
 * Приложение отдаёт Network.socketFactory и Network.bindSocket.
 */
interface NetBinding {
    /** Фабрика TCP-сокетов; createSocket() даёт несвязанный сокет, привязанный к сети ГУ. */
    val socketFactory: SocketFactory

    /** Привязывает ещё не соединённый UDP-сокет к сети ГУ. */
    fun bindUdp(socket: DatagramSocket)

    companion object {
        /** Обычные сокеты, без привязки (тесты, стенд). */
        val DEFAULT: NetBinding =
            object : NetBinding {
                override val socketFactory: SocketFactory = SocketFactory.getDefault()

                override fun bindUdp(socket: DatagramSocket) = Unit
            }
    }
}

/** Новый TCP-сокет в сети ГУ (несвязанный, как `Socket()`). */
internal fun NetBinding.newTcpSocket(): Socket = socketFactory.createSocket()

/** Новый UDP-сокет в сети ГУ: создан несвязанным, привязан к сети, затем bind на любой порт (как `DatagramSocket()`). */
internal fun NetBinding.newUdpSocket(): DatagramSocket =
    DatagramSocket(null).also { socket ->
        try {
            bindUdp(socket)
            socket.bind(null)
        } catch (error: Exception) {
            socket.close()
            throw error
        }
    }

/** Регистрация mDNS-сервиса (NsdManager в приложении). */
interface MdnsRegistrar {
    /** Непрозрачная ссылка на регистрацию для [unregister]. */
    interface Registration

    interface Listener {
        fun onRegistered(serviceName: String)

        fun onFailed(errorCode: Int)
    }

    fun register(
        serviceName: String,
        type: String,
        port: Int,
        txt: Map<String, String>,
        listener: Listener,
    ): Registration

    fun unregister(registration: Registration)
}

/** Источник PCM s16le стерео (захват системного звука в приложении). Поведение как у AudioRecord. */
interface PcmSource {
    /** Начать захват; бросает исключение, если не вышло. */
    fun start()

    /** Блокирующее чтение: число прочитанных байт, отрицательное — ошибка (как AudioRecord.READ_BLOCKING). */
    fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int

    /** Остановить и освободить; повторный вызов безвреден. */
    fun stop()
}

/** AAC-LC кодер (MediaCodec в приложении). Выход — готовые к отправке кадры (сырые или с ADTS — решает кодер). */
interface AacEncoder {
    fun start(): Boolean

    /** Принимает [length] байт PCM (ровно [pcmBytes] на кадр), возвращает 0..N закодированных кадров. */
    fun encode(
        pcm: ByteArray,
        length: Int,
    ): List<ByteArray>

    fun stop()

    companion object {
        const val FRAME_SAMPLES = 1024

        fun pcmBytes(channels: Int): Int = FRAME_SAMPLES * channels * 2
    }
}
