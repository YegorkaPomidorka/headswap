package com.yegorkapomidorka.headswap.carplay

import android.app.UiAutomation
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.ParcelFileDescriptor
import android.provider.Settings
import com.yegorkapomidorka.headswap.dex.DexPrefs
import com.yegorkapomidorka.headswap.link.diag.WLog
import java.util.concurrent.atomic.AtomicReference

/**
 * Кем телефон представляется ГУ. Обычному приложению BluetoothAdapter.address отдаёт 02:00:00:00:00:00, а ГУ сверяет
 * MAC из iAP2 с реальным соединением. Настоящий MAC читаем из shell при активации рабочего стола и кэшируем в [DexPrefs].
 */
object CarPlayIdentity {
    private val MAC_REGEX = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")
    private const val SHELL_TIMEOUT_MS = 4_000L

    /** MAC из вывода `settings get secure bluetooth_address`: верхний регистр, заглушка и мусор - null. */
    fun parseBluetoothMac(output: String): String? =
        MAC_REGEX.find(output)?.value?.uppercase()?.takeIf { it != PLACEHOLDER_MAC }

    /** Быстро и без блокировок: кэш активации, затем Settings.Secure, иначе [PLACEHOLDER_MAC]. */
    fun bluetoothMac(context: Context): String =
        runCatching { DexPrefs(context).phoneBtMac }.getOrNull()
            ?: runCatching { Settings.Secure.getString(context.contentResolver, "bluetooth_address") }
                .getOrNull()?.let(::parseBluetoothMac)
            ?: PLACEHOLDER_MAC

    fun deviceName(context: Context): String =
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.name?.takeIf { it.isNotBlank() } }
            .getOrNull() ?: "iPhone"

    /**
     * Читает MAC через shell-права [automation] и кладёт в [DexPrefs]. Не блокирует вызывающего: работает на своей
     * нити (до 4 с на чтение), сбой молча уходит в лог.
     */
    fun captureBluetoothMac(context: Context, automation: UiAutomation) {
        Thread({
            val mac = runCatching { readViaShell(automation) }.getOrNull()
            if (mac != null) runCatching { DexPrefs(context).phoneBtMac = mac }
            WLog.ev(WLog.BT, "phone-mac", "ok" to (mac != null), "mac" to WLog.maskMac(mac))
        }, "carplay-mac").apply { isDaemon = true }.start()
    }

    private fun readViaShell(automation: UiAutomation): String? {
        val pfd = automation.executeShellCommand("settings get secure bluetooth_address")
        val out = AtomicReference<String?>(null)
        val reader = Thread {
            runCatching { ParcelFileDescriptor.AutoCloseInputStream(pfd).use { out.set(it.readBytes().decodeToString()) } }
        }.apply { isDaemon = true; start() }
        reader.join(SHELL_TIMEOUT_MS)
        if (reader.isAlive) runCatching { pfd.close() }
        return out.get()?.let(::parseBluetoothMac)
    }
}
