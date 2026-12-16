package com.yegorkapomidorka.headswap.launcher

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.telephony.TelephonyManager
import com.yegorkapomidorka.headswap.AppLocale
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** Рейка и строка статуса: время, сеть, Bluetooth, Wi-Fi и громкость медиа телефона. Ничего не нажимается. */
data class StatusInfo(
    val time: String = "--:--", val date: String = "", val net: String = NetLabel.NONE,
    /** После полудня: «PM» в «Средней» рейке при 12 ч ([LauncherSpec.clockAmPm]). */
    val pm: Boolean = false,
    /** Уровень сотового сигнала 0..4 для столбиков в рейке; -1 - не сотовая сеть или уровень неизвестен. */
    val signal: Int = -1,
    val bluetooth: Boolean = false, val wifi: Boolean = false, val volume: Int = 0,
    /** Заряд самого телефона 0..100; -1 - неизвестен (значок не рисуем). */
    val battery: Int = -1, val charging: Boolean = false,
) {
    /** «PM» / «AM» плитки «Часы» при 12 ч; при 24 ч пусто. */
    fun amPm(twelveHour: Boolean): String = if (!twelveHour) "" else if (pm) "PM" else "AM"
}

internal object StatusReader {
    // цифры всегда латинские (и при арабском языке): Locale.ROOT, названия дней - в языке приложения
    private val dateDm = DateTimeFormatter.ofPattern("dd.MM", Locale.ROOT)
    private val dateMd = DateTimeFormatter.ofPattern("MM.dd", Locale.ROOT)

    /** «16.11» или «11.16» ([LauncherPrefs.dateMdy]); день недели добавляет [read]. */
    fun formatDate(now: LocalDateTime, mdy: Boolean): String = now.format(if (mdy) dateMd else dateDm)

    fun read(ctx: Context, twelveHour: Boolean = false, dateMdy: Boolean = false, now: LocalDateTime = LocalDateTime.now()): StatusInfo {
        val battery = BatteryLogic.read(ctx)
        return StatusInfo(
            time = ClockFormat.format(now, twelveHour),
            pm = now.hour >= 12,
            date = weekday(now.dayOfWeek, appLocale(ctx)) + " " + formatDate(now, dateMdy),
            net = network(ctx),
            signal = signal(ctx),
            bluetooth = runCatching { ctx.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }
                .getOrDefault(false),
            wifi = runCatching { ctx.getSystemService(WifiManager::class.java)?.isWifiEnabled == true }.getOrDefault(false),
            volume = runCatching { ctx.getSystemService(AudioManager::class.java)?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0 }
                .getOrDefault(0),
            battery = battery.percent,
            charging = battery.charging,
        )
    }

    /** Язык приложения: ctx здесь applicationContext, на Android 10-12 выбранный язык он знает только через [AppLocale.wrap]. */
    private fun appLocale(ctx: Context): Locale = AppLocale.wrap(ctx).resources.configuration.locales[0]

    private fun weekday(d: DayOfWeek, locale: Locale): String =
        d.getDisplayName(TextStyle.SHORT, locale).replaceFirstChar { it.uppercase() }

    /** Мобильная сеть в статусе (у Wi-Fi свой значок): тип сети даже при активном Wi-Fi, как на магнитолах. */
    private fun network(ctx: Context): String = NetLabel.cellular(cellularType(ctx))

    /** Уровень сигнала мобильной сети 0..4; -1 - сети нет (нет SIM, авиарежим): тогда значок не рисуем. */
    private fun signal(ctx: Context): Int {
        val level = runCatching { ctx.getSystemService(TelephonyManager::class.java)?.signalStrength?.level }.getOrNull()
        return level?.coerceIn(0, 4) ?: -1
    }

    /** Тип сети нужен READ_PHONE_STATE; без него подпись «4G» по умолчанию. */
    private fun cellularType(ctx: Context): Int? {
        if (ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return null
        return runCatching { ctx.getSystemService(TelephonyManager::class.java)?.dataNetworkType }.getOrNull()
    }
}
