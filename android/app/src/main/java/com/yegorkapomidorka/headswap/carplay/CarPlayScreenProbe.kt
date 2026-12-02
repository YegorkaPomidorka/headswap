package com.yegorkapomidorka.headswap.carplay

import android.content.Context
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Debug-проба экрана без сессии CarPlay: 1280x720@30, статистика раз в секунду, IDR на 10 с, стоп на 20 с. */
object CarPlayScreenProbe {
    @Volatile private var running = false

    fun run(context: Context, log: (String) -> Unit) {
        if (running) {
            log("CarPlay probe: уже идёт")
            return
        }
        running = true
        Thread({
            try {
                probe(context.applicationContext, log)
            } catch (e: Exception) {
                log("CarPlay probe: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                running = false
            }
        }, "carplay-probe").start()
    }

    private fun probe(context: Context, log: (String) -> Unit) {
        val configs = AtomicInteger()
        val frames = AtomicInteger()
        val keys = AtomicInteger()
        val bytes = AtomicLong()
        val sink = object : ScreenSink {
            override fun sendConfig(csdAnnexB: ByteArray) {
                configs.incrementAndGet()
                log("CarPlay probe: config ${csdAnnexB.size} Б")
            }

            override fun sendFrame(annexB: ByteArray, keyFrame: Boolean, ptsUs: Long) {
                frames.incrementAndGet()
                bytes.addAndGet(annexB.size.toLong())
                if (keyFrame) keys.incrementAndGet()
            }
        }
        val t0 = System.nanoTime()
        val screen = CarPlayScreen.startScreen(context, ScreenSpec(1280, 720, 30), sink, log) { reason ->
            log("CarPlay probe: экран закончился сам: $reason")
        }
        if (screen == null) {
            log("CarPlay probe: экран не поднялся")
            return
        }
        log("CarPlay probe: экран поднят за ${(System.nanoTime() - t0) / 1_000_000} мс")
        var lastFrames = 0
        var lastBytes = 0L
        for (second in 1..20) {
            Thread.sleep(1000)
            val f = frames.get()
            val b = bytes.get()
            log("CarPlay probe: ${second}c config=${configs.get()} кадров=${f} (+${f - lastFrames}) ключевых=${keys.get()} +${(b - lastBytes) / 1024} КБ")
            lastFrames = f
            lastBytes = b
            if (second == 10) {
                log("CarPlay probe: запрашиваю IDR (ключевых до: ${keys.get()})")
                screen.requestKeyFrame()
            }
        }
        log("CarPlay probe: stop()")
        val t1 = System.nanoTime()
        screen.stop()
        log("CarPlay probe: stop() вернулся за ${(System.nanoTime() - t1) / 1_000_000} мс; кадров=${frames.get()} ключевых=${keys.get()}")
    }
}
