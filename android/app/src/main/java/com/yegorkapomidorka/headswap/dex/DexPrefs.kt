// Ported from SadykovIV/headswap_desk (GPL-3.0), author Ildar Sadykov.
package com.yegorkapomidorka.headswap.dex

import android.content.Context
import com.yegorkapomidorka.headswap.aa.CarPreset
import com.yegorkapomidorka.headswap.aa.DesktopGeometryPolicy
import com.yegorkapomidorka.headswap.aa.FpsSetting

/** AUTO = по пресету машины; LIMITED/FULL - ручной выбор, работает на любой машине. */
enum class VideoRangeMode { AUTO, LIMITED, FULL }

/** Desktop preferences are separate from the AA / bridge settings. */
class DexPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("headswap_dex", Context.MODE_PRIVATE)
    private val aaPrefs = context.getSharedPreferences("aa", Context.MODE_PRIVATE)
    /**
     * Звук рабочего стола по USB/Wi-Fi (ADR 0025): тот же переключатель «Звук через Headswap», что в режиме AA
     * (ключ usbAudio в prefs "aa"). Выключен - звук по Bluetooth. Старый ключ desktop_usb_playback_audio не читаем.
     */
    var usbPlaybackAudio: Boolean
        get() = aaPrefs.getBoolean("usbAudio", true)
        set(value) { aaPrefs.edit().putBoolean("usbAudio", value).apply() }
    /** Only Android Desktop is available here; any other stored value falls back to it. */
    var desktopMode: Int
        get() = prefs.getInt("desktop_mode", DesktopModePolicy.ANDROID_DESKTOP).let {
            if (it == DesktopModePolicy.ANDROID_DESKTOP) it else DesktopModePolicy.ANDROID_DESKTOP
        }
        set(value) {
            DesktopModePolicy.requireMode(value)
            prefs.edit().putInt("desktop_mode", value).apply()
        }
    /** Zero selects proportional DPI (DesktopGeometryPolicy.density: клавиатура не делится пополам). */
    var desktopDensity: Int
        get() = prefs.getInt("desktop_density", 0).let {
            if (it == 0) 0 else it.coerceIn(DesktopGeometryPolicy.MIN_DENSITY, DesktopGeometryPolicy.MAX_DENSITY)
        }
        set(value) { if (value != 0) DesktopGeometryPolicy.requireDensity(value); prefs.edit().putInt("desktop_density", value).apply() }
    /** Сторонний лаунчер «пакет/класс» в дочернем окне над нашей панелью навигации (LauncherActivity всегда на ГУ); null - Headswap. */
    var desktopComponent: String?
        get() = prefs.getString("desktop_component", null)?.takeIf(DesktopPick::isComponent)
        set(value) { prefs.edit().putString("desktop_component", value?.takeIf(DesktopPick::isComponent)).apply() }
    /** «Скрыть Headswap из Недавних» (issue #285): HyperOS убивает процесс со смахнутой карточкой, а с ним активацию. */
    var hideFromRecents: Boolean
        get() = prefs.getBoolean("hide_from_recents", false)
        set(value) { prefs.edit().putBoolean("hide_from_recents", value).apply() }
    /** «Восстанавливать активацию» (issue #285, ADR 0073): тихая переактивация при открытии и закреплённый порт 5555. */
    var autoReactivate: Boolean
        get() = prefs.getBoolean("auto_reactivate", false)
        set(value) { prefs.edit().putBoolean("auto_reactivate", value).apply() }
    /** «Хост VirtualDevice на Android 16» (Для разработчиков, h1091, h1541): любой телефон на 16, по умолчанию выключен. */
    var vdmHostOnAndroid16: Boolean
        get() = prefs.getBoolean("vdm_host_android16", false)
        set(value) { prefs.edit().putBoolean("vdm_host_android16", value).apply() }
    /** Настоящий BT-MAC телефона (02:00:... из BluetoothAdapter не годится), читается из shell при активации; нужен для CarPlay. */
    var phoneBtMac: String?
        get() = prefs.getString("phone_bt_mac", null)
        set(value) { prefs.edit().putString("phone_bt_mac", value).apply() }
    /** Пункт «Беспроводной CarPlay» в «По воздуху» (Для разработчиков, бета: с машиной не проверено), по умолчанию выключен. */
    var carPlayEnabled: Boolean
        get() = prefs.getBoolean("carplay_enabled", false)
        set(value) { prefs.edit().putBoolean("carplay_enabled", value).apply() }
    /** Магнитола выбрана как «Найти автоматически»: отличает «не выбрано» от «авто» (в обоих [carPlayTargetMac] = null). */
    var carPlayTargetAuto: Boolean
        get() = prefs.getBoolean("carplay_target_auto", false)
        set(value) { prefs.edit().putBoolean("carplay_target_auto", value).apply() }
    /** CarPlay: MAC сопряжённой ГУ, к которой подключаться; null - автоподбор по сервису …caff. */
    var carPlayTargetMac: String?
        get() = prefs.getString("carplay_target_mac", null)
        set(value) { prefs.edit().putString("carplay_target_mac", value).apply() }
    var carPlayTargetName: String?
        get() = prefs.getString("carplay_target_name", null)
        set(value) { prefs.edit().putString("carplay_target_name", value).apply() }
    /** Direct desktop has an independent 30 fps default; the AA preferences are unchanged. */
    var desktopFps: FpsSetting
        get() = prefs.getString("desktop_fps", null).let { name -> FpsSetting.entries.firstOrNull { it.name == name } ?: FpsSetting.FPS30 }
        set(value) { prefs.edit().putString("desktop_fps", value.name).apply() }

    /**
     * Final H.264 color range. AUTO follows the selected car preset: the CR-V 2026 head unit
     * alternates between two composition paths that treat full-range streams differently
     * (~1.7 Hz brightness pulsing), so only those presets switch to limited range.
     * A manual LIMITED/FULL choice still applies to any car.
     */
    var videoRangeMode: VideoRangeMode
        get() = VideoRangeMode.entries.firstOrNull { it.name == prefs.getString("video_range_mode", null) }
            ?: VideoRangeMode.AUTO
        set(value) { prefs.edit().putString("video_range_mode", value.name).apply() }

    fun effectiveLimitedRange(car: CarPreset?): Boolean = when (videoRangeMode) {
        VideoRangeMode.AUTO -> car?.settings?.limitedRange == true
        VideoRangeMode.LIMITED -> true
        VideoRangeMode.FULL -> false
    }
}

object DexState {
    @Volatile var status: String = "Рабочий стол не запущен"
    @Volatile var error: String? = null
    @Volatile var running: Boolean = false
    @Volatile var displayId: Int = -1
    /** Сервис моста сейчас работает в режиме Headswap Desktop: уведомление показывает статус рабочего стола, а не AA. */
    @Volatile var desktopSession: Boolean = false
}
