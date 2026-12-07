package com.yegorkapomidorka.headswap.link

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.Ch
import com.yegorkapomidorka.headswap.FrameParser
import com.yegorkapomidorka.headswap.Hex
import com.yegorkapomidorka.headswap.InnerAssembler
import com.yegorkapomidorka.headswap.ProtocolDesync
import com.yegorkapomidorka.headswap.Wire
import com.yegorkapomidorka.headswap.aa.CarlifeAudio
import com.yegorkapomidorka.headswap.aa.DrainMeter
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Один байтовый поток с внешним заголовком [chan u32][len u32]: USB AOA и debug-TCP.
 * Единственный писатель, заголовок отдельным write и тело кусками <= 16384 (Wire.writeSequence), flush на сообщение.
 * Очередей две: видео и всё остальное. Писатель сначала берёт «остальное», поэтому звук, команды и тач не стоят
 * за видеокадрами (ждут только кадр, который уже пишется). Внутри каждой очереди порядок FIFO.
 */
class StreamTransport(
    private val input: InputStream,
    private val output: OutputStream,
    override val caps: TransportCaps,
    override val label: String,
    /** Закрыть исходный дескриптор (pfd.close); зовётся первым в close(), как раньше в сессии. */
    private val closeFd: () -> Unit = {},
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
) : CarTransport {

    private class Out(val chan: Int, val inner: ByteArray, val at: Long)

    private val queue = LinkedBlockingQueue<Out>()   // всё, кроме видео
    private val video = LinkedBlockingQueue<Out>()
    private val ready = Semaphore(0)                 // по разрешению на каждое поставленное сообщение обеих очередей
    private val videoBytes = AtomicLong()
    private val videoFrames = AtomicInteger()
    private val staleMedia = AtomicInteger()
    private val drain = DrainMeter()
    private val parser = FrameParser()
    private val assembler = InnerAssembler()
    private val closed = AtomicBoolean(false)
    private var reader: Thread? = null
    private var writer: Thread? = null
    @Volatile private var desync = false
    @Volatile private var wholeWrites = false

    override fun setWholeWrites(on: Boolean) {
        wholeWrites = on
    }

    @Volatile private var rx = 0L

    override val rxBytes: Long get() = rx
    override val queuedVideoBytes: Long get() = videoBytes.get()
    override val queuedVideoFrames: Int get() = videoFrames.get()
    override val drainBytesPerSec: Double get() = drain.bytesPerSec
    override fun queueSize(chan: Int): Int = queue.size + video.size
    override val dropsStaleMedia: Boolean get() = true
    private val audioStats = AudioWriteStats()

    override fun dropQueued(chan: Int, pred: (ByteArray) -> Boolean): Int {
        var n = 0
        queue.removeIf { o ->
            val drop = o.chan == chan && o.chan != Ch.VIDEO && pred(o.inner)
            if (drop) n++
            drop
        }
        return n
    }

    override fun start(
        sink: (chan: Int, inner: ByteArray) -> Unit,
        onWritten: (chan: Int, inner: ByteArray) -> Unit,
        onClosed: (reason: String) -> Unit,
    ) {
        writer = Thread({ writeLoop(onWritten, onClosed) }, "cl-writer").also { it.start() }
        reader = Thread({ readLoop(sink, onClosed) }, "cl-reader").also { it.start() }
    }

    override fun send(chan: Int, inner: ByteArray) {
        if (closed.get()) return
        if (chan == Ch.VIDEO) {
            videoBytes.addAndGet(inner.size.toLong())
            videoFrames.incrementAndGet()
        }
        (if (chan == Ch.VIDEO) video else queue).put(Out(chan, inner, clock()))
        ready.release()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            closeFd()
        } catch (_: Exception) {
        }
        writer?.interrupt()
        reader?.interrupt()
        try {
            input.close()
        } catch (_: Exception) {
        }
        try {
            output.close()
        } catch (_: Exception) {
        }
    }

    private fun readLoop(sink: (Int, ByteArray) -> Unit, onClosed: (String) -> Unit) {
        val buf = ByteArray(Wire.CHUNK)
        try {
            while (!closed.get()) {
                val n = input.read(buf)
                if (n < 0) {
                    if (!closed.get()) onClosed("EOF чтения (ГУ отключилось)")
                    return
                }
                rx += n
                AppLog.detail("RAW rx read=$n bytes: ${Hex.compact(buf.copyOf(minOf(n, 32)), 32)}")
                if (desync) continue
                try {
                    parser.feed(buf, 0, n) { chan, inner -> assembler.feed(chan, inner, sink) }
                } catch (e: ProtocolDesync) {
                    desync = true
                    AppLog.e("РАССИНХРОН потока: ${e.message}; дальше только сырой дамп")
                    AppLog.detail(Hex.dump(buf.copyOf(n), 256))
                }
            }
        } catch (e: Exception) {
            if (!closed.get()) {
                AppLog.e("ошибка чтения", e)
                onClosed("ошибка чтения: ${e.message}")
            }
        }
    }

    private fun writeLoop(onWritten: (Int, ByteArray) -> Unit, onClosed: (String) -> Unit) {
        try {
            while (!closed.get()) {
                ready.acquire()
                // null = сообщение убрал dropQueued, его разрешение осталось лишним
                val o = queue.poll() ?: video.poll() ?: continue
                val wait = clock() - o.at
                // Устаревший медиа-звук не отправляем: при затыке писателя (сбой Wi-Fi/USB) он копит
                // буфер плеера ГУ и звук уходит в отставание от видео. INIT/STOP не трогаем.
                if (o.chan == Ch.MEDIA && o.inner.size >= 12 && Wire.u32(o.inner, 8) == CarlifeAudio.MEDIA_DATA &&
                    wait > STALE_MEDIA_MS
                ) {
                    if (staleMedia.incrementAndGet() % 50 == 0) {
                        AppLog.i("звук: отброшено ${staleMedia.get()} устаревших MEDIA (> $STALE_MEDIA_MS мс в очереди)")
                    }
                    continue
                }
                val isVideo = o.chan == Ch.VIDEO
                if (isVideo) {
                    videoBytes.addAndGet(-o.inner.size.toLong())
                    videoFrames.decrementAndGet()
                }
                // заголовок отдельным write, тело следом кусками <= 16384 (спека §1.4); Mobis CCNC - тело одним write, как Baidu
                val t0 = System.nanoTime()
                val parts = if (wholeWrites) Wire.writeWhole(o.chan, o.inner) else Wire.writeSequence(o.chan, o.inner)
                for (part in parts) output.write(part)
                output.flush()
                drain.onWrite(clock(), isVideo,o.inner.size, System.nanoTime() - t0)
                if ((o.chan == Ch.MEDIA || o.chan == Ch.TTS) && o.inner.size > 12) {
                    audioStats.onWrite(o.chan == Ch.TTS, o.inner.size - 12, wait, clock(), staleMedia.get(), queue.size + video.size)
                        ?.let { AppLog.i(it, false) }
                }
                onWritten(o.chan, o.inner)
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            if (!closed.get()) {
                AppLog.e("ошибка записи", e)
                onClosed("ошибка записи: ${e.message}")
            }
        }
    }

    companion object {
        /** Медиа-звук, пролежавший в очереди дольше этого, при записи выбрасываем, чтобы не копить буфер плеера ГУ. */
        private const val STALE_MEDIA_MS = 300L

        /** USB-аксессуар (AOA) или debug-TCP, открытый как ParcelFileDescriptor. */
        fun fromPfd(pfd: ParcelFileDescriptor, caps: TransportCaps, label: String) = StreamTransport(
            FileInputStream(pfd.fileDescriptor), FileOutputStream(pfd.fileDescriptor), caps, label,
            closeFd = { pfd.close() },
        )
    }
}
