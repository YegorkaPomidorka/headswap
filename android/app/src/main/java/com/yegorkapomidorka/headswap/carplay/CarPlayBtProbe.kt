package com.yegorkapomidorka.headswap.carplay

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.yegorkapomidorka.headswap.dex.DexPrefs
import com.yegorkapomidorka.headswap.link.diag.WLog

/** Debug-проба: MAC (маскированный), bonded с признаком …caff и один connect к кандидату на 15 с. Своя нить. */
object CarPlayBtProbe {
    private const val CONNECT_LIMIT_MS = 15_000L

    @SuppressLint("MissingPermission")
    fun run(context: Context, log: (String) -> Unit) {
        Thread({
            val bt = CarPlayBluetooth(context, log) { null }
            if (!bt.hasPermission()) return@Thread log("BTPROBE: нет BLUETOOTH_CONNECT")
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            if (adapter == null || !adapter.isEnabled) return@Thread log("BTPROBE: Bluetooth недоступен или выключен")
            log("BTPROBE: mac=${WLog.maskMac(CarPlayIdentity.bluetoothMac(context))} name=${CarPlayIdentity.deviceName(context)}")
            val bonded = runCatching { adapter.bondedDevices.toList() }.getOrDefault(emptyList())
            val rows = bonded.map { d ->
                val iap2 = runCatching { d.uuids?.any { it.uuid == CarPlayBluetooth.ACCESSORY_UUID } == true }.getOrDefault(false)
                val cls = runCatching { d.bluetoothClass?.deviceClass }.getOrNull() ?: 0
                val wearable = CarPlayBtPolicy.isWearableAudio(cls)
                log("BTPROBE: bonded ${WLog.maskMac(d.address)} «${runCatching { d.name }.getOrNull()}» caff=$iap2 class=0x${cls.toString(16)} wearable=$wearable")
                BondedBt(d.address, iap2, wearable) to d
            }
            val target = runCatching { DexPrefs(context).carPlayTargetMac }.getOrNull()
            val pick = CarPlayBtPolicy.candidates(rows.map { it.first }, target).firstOrNull()
                ?: return@Thread log("BTPROBE: кандидатов нет")
            val device = rows.first { it.first == pick }.second
            runCatching { adapter.cancelDiscovery() }   // без BLUETOOTH_SCAN на A12+ бросает SecurityException
            val socket: BluetoothSocket = runCatching { device.createRfcommSocketToServiceRecord(CarPlayBluetooth.ACCESSORY_UUID) }
                .getOrElse { return@Thread log("BTPROBE: сокет не создан: ${it.message}") }
            // connect() блокирует до ~15 с; по таймеру закрываем сокет снаружи.
            val killer = Thread {
                try {
                    Thread.sleep(CONNECT_LIMIT_MS)
                    runCatching { socket.close() }
                } catch (_: InterruptedException) {
                }
            }.apply { isDaemon = true; start() }
            val t0 = System.currentTimeMillis()
            try {
                socket.connect()
                log("BTPROBE: connect к ${WLog.maskMac(device.address)} удался за ${System.currentTimeMillis() - t0} мс")
            } catch (e: Exception) {
                log("BTPROBE: connect к ${WLog.maskMac(device.address)} не удался за ${System.currentTimeMillis() - t0} мс: ${e.message}")
            } finally {
                killer.interrupt()
                runCatching { socket.close() }
            }
        }, "carplay-bt-probe").apply { isDaemon = true }.start()
    }
}
