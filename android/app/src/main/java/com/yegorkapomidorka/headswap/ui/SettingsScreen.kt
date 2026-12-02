package com.yegorkapomidorka.headswap.ui

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.yegorkapomidorka.headswap.AppLocale
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.AppTheme
import com.yegorkapomidorka.headswap.BridgeService
import com.yegorkapomidorka.headswap.BuildConfig
import com.yegorkapomidorka.headswap.CarLifeState
import com.yegorkapomidorka.headswap.MainActivity
import com.yegorkapomidorka.headswap.R
import com.yegorkapomidorka.headswap.aa.AaDensity
import com.yegorkapomidorka.headswap.aa.AaPrefs
import com.yegorkapomidorka.headswap.aa.BridgeMode
import com.yegorkapomidorka.headswap.aa.CAR_MAKES
import com.yegorkapomidorka.headswap.aa.CallStateSource
import com.yegorkapomidorka.headswap.aa.CarPreset
import com.yegorkapomidorka.headswap.aa.CustomVideoMode
import com.yegorkapomidorka.headswap.aa.EQ_BAND_MAX
import com.yegorkapomidorka.headswap.aa.EQ_BAND_MIN
import com.yegorkapomidorka.headswap.aa.EQ_FREQS
import com.yegorkapomidorka.headswap.aa.EQ_PREAMP_MAX
import com.yegorkapomidorka.headswap.aa.EQ_PREAMP_MIN
import com.yegorkapomidorka.headswap.aa.EqPreset
import com.yegorkapomidorka.headswap.aa.EqSettings
import com.yegorkapomidorka.headswap.aa.FpsSetting
import com.yegorkapomidorka.headswap.aa.MicMode
import com.yegorkapomidorka.headswap.aa.MusicRate
import com.yegorkapomidorka.headswap.aa.NavChannel
import com.yegorkapomidorka.headswap.aa.VideoMode
import com.yegorkapomidorka.headswap.desktop.DesktopAppCatalog
import com.yegorkapomidorka.headswap.dex.DelegatedDesktopAccess
import com.yegorkapomidorka.headswap.dex.DesktopAudioAccess
import com.yegorkapomidorka.headswap.dex.DesktopPick
import com.yegorkapomidorka.headswap.dex.DexPrefs
import com.yegorkapomidorka.headswap.dex.VdmHostRestart
import com.yegorkapomidorka.headswap.dex.VideoRangeMode
import com.yegorkapomidorka.headswap.diag.DiagActions
import com.yegorkapomidorka.headswap.link.bt.CarBtState
import com.yegorkapomidorka.headswap.link.box.BoxFlasher
import com.yegorkapomidorka.headswap.link.car.CarNetwork
import com.yegorkapomidorka.headswap.carplay.BtPick
import com.yegorkapomidorka.headswap.carplay.CarPlayIdentity
import com.yegorkapomidorka.headswap.carplay.CarPlayService
import com.yegorkapomidorka.headswap.carplay.CarPlayText
import com.yegorkapomidorka.headswap.carplay.PLACEHOLDER_MAC
import com.yegorkapomidorka.headswap.carplay.bondedForPick
import com.yegorkapomidorka.headswap.link.car.CarPairing
import com.yegorkapomidorka.headswap.link.car.CarPlayAuto
import com.yegorkapomidorka.headswap.link.car.CarProfile
import com.yegorkapomidorka.headswap.link.car.CarWifi
import com.yegorkapomidorka.headswap.link.car.WlDot
import com.yegorkapomidorka.headswap.link.car.WlKind
import com.yegorkapomidorka.headswap.link.car.WlCarPlay
import com.yegorkapomidorka.headswap.link.car.WlMain
import com.yegorkapomidorka.headswap.link.car.WlMode
import com.yegorkapomidorka.headswap.link.car.WlModePrefs
import com.yegorkapomidorka.headswap.link.car.WlScreen
import com.yegorkapomidorka.headswap.link.car.WlScreenLogic
import com.yegorkapomidorka.headswap.link.car.WlSecondary
import com.yegorkapomidorka.headswap.link.car.WlStage
import com.yegorkapomidorka.headswap.link.car.WlStep
import com.yegorkapomidorka.headswap.link.car.WlStepState
import com.yegorkapomidorka.headswap.link.car.WlTitle
import com.yegorkapomidorka.headswap.link.diag.NetProbe
import com.yegorkapomidorka.headswap.link.wifi.HotspotDetect
import com.yegorkapomidorka.headswap.update.UpdatePrefs
import com.yegorkapomidorka.headswap.update.Updater
import java.text.NumberFormat
import java.util.Locale

/** Шапка «назад + заголовок» и прокручиваемое тело. */
fun scaffold(ctx: Context, title: String, onBack: () -> Unit, body: View): LinearLayout = ctx.vbox().apply {
    val header = ctx.hbox(4).apply {
        pad(ctx, 4, 8, 8, 0)
        addView(ctx.iconButton(R.drawable.ic_back, ctx.clr(R.color.on), ctx.getString(R.string.set_back)).apply { setOnClickListener { onBack() } })
        addView(ctx.text(title, 22f, 600))
    }
    addView(header, ctx.lpDp(MATCH, 64))
    addView(ScrollView(ctx).apply {
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(body, ViewGroup.LayoutParams(MATCH, WRAP))
    }, lp(MATCH, 0, 1f))
}

/** Разделы настроек: на главном экране по строке на каждый, внутри — свой экран (SettingsSectionScreen). */
enum class SettingsSection(val key: String, val titleRes: Int, val iconRes: Int) {
    /** Режим моста: Android Auto / Headswap Desktop и активация рабочего стола с ПК. */
    MODE("mode", R.string.bm_title, R.drawable.ic_plug),
    APPEARANCE("appearance", R.string.set_sec_appearance, R.drawable.ic_palette),
    VIDEO("video", R.string.set_video, R.drawable.ic_video),
    SOUND("sound", R.string.set_sec_sound, R.drawable.ic_mic),

    /** Эквалайзер: вход из «Звук и микрофон», на главном экране своей строки нет. */
    EQ("eq", R.string.eq_title, R.drawable.ic_equalizer),

    /** Беспровод: только в сборке с BuildConfig.WIRELESS_BETA. */
    WIRELESS("wireless", R.string.wl_title, R.drawable.ic_wifi),
    UPDATES("updates", R.string.upd_title, R.drawable.ic_download);

    companion object {
        /** Разделы этой сборки: без беты беспровода его нет ни в меню, ни по ключу; без обновлений - их раздела. */
        fun shown(): List<SettingsSection> = values().filter {
            (it != WIRELESS || BuildConfig.WIRELESS_BETA) && (it != UPDATES || Updater.ENABLED)
        }

        fun byKey(key: String?): SettingsSection? = shown().firstOrNull { it.key == key }

        /** Строки главного экрана настроек: подразделы (EQ) открываются из своих разделов. */
        fun menu(): List<SettingsSection> = shown().filter { it != EQ }
    }
}

private val LANGS = listOf(
    AppLocale.SYSTEM to R.string.lang_system,
    "en" to R.string.lang_en,
    "ru" to R.string.lang_ru,
    "ar" to R.string.lang_ar,
    "fr" to R.string.lang_fr,
    "zh-CN" to R.string.lang_zh,
)

private val THEMES = listOf(
    AppTheme.SYSTEM to R.string.theme_system,
    AppTheme.LIGHT to R.string.theme_light,
    AppTheme.MEDIUM to R.string.theme_medium,
    AppTheme.DARK to R.string.theme_dark,
)

private val MICS = listOf(
    Triple(MicMode.CAR, R.string.mic_car_title, R.string.mic_car_sub),
    Triple(MicMode.PHONE, R.string.mic_phone_title, R.string.mic_phone_sub),
    Triple(MicMode.AUTO, R.string.mic_auto_title, R.string.mic_auto_sub),
)

private val EQ_PRESETS = listOf(
    EqPreset.FLAT to R.string.eq_preset_flat,
    EqPreset.BASS to R.string.eq_preset_bass,
    EqPreset.VOCAL to R.string.eq_preset_vocal,
    EqPreset.ROCK to R.string.eq_preset_rock,
    EqPreset.ELECTRONIC to R.string.eq_preset_electronic,
    EqPreset.CUSTOM to R.string.eq_preset_custom,
)

private fun Context.eqPresetName(p: EqPreset): String = getString(EQ_PRESETS.first { it.first == p }.second)

/** Состояние активации рабочего стола с ПК: подпись и цвет. Дёшево (проверка четырёх разрешений), годится для тикера. */
private fun Context.desktopActivation(): Pair<String, Int> = when (DelegatedDesktopAccess.status(this)) {
    DelegatedDesktopAccess.Status.READY -> getString(R.string.bm_act_on) to R.color.ok
    DelegatedDesktopAccess.Status.PERMISSION_LOST -> getString(R.string.bm_act_lost) to R.color.warn
    DelegatedDesktopAccess.Status.INACTIVE -> getString(R.string.bm_act_off) to R.color.warn
}

private fun Context.micMissing(aa: AaPrefs): Boolean =
    aa.micMode != MicMode.CAR && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED

/** Строка состояния обновлений и её цвет: одна и та же на главном экране и в разделе «Обновления». */
private fun Context.updateStatus(): Pair<String, Int> {
    val rel = Updater.available(this)
    val err = Updater.error
    return when {
        Updater.step == Updater.Step.CHECKING -> getString(R.string.upd_status_checking) to R.color.on2
        Updater.step == Updater.Step.DOWNLOADING -> getString(R.string.upd_status_downloading, rel?.version ?: "", Updater.progress) to R.color.on2
        Updater.step == Updater.Step.INSTALLING -> getString(R.string.upd_status_installing) to R.color.on2
        err != null -> err.get(this) to R.color.warn
        rel != null -> getString(R.string.upd_status_available, rel.version) to R.color.acc
        UpdatePrefs(this).lastCheck > 0 -> getString(R.string.upd_status_latest) to R.color.ok
        else -> getString(R.string.upd_status_never) to R.color.on2
    }
}

/** Главный экран настроек: разделы с текущими значениями, помощь, версия. */
class SettingsScreen(host: MainActivity) : Screen(host) {
    private val aa = AaPrefs(ctx)
    private val summaries = HashMap<SettingsSection, TextView>()
    override val view: View

    init {
        val c = ctx
        val body = c.vbox(12).apply { pad(c, 16, 4, 16, 16) }

        val sections = c.card()
        for ((i, s) in SettingsSection.menu().withIndex()) {
            if (i > 0) sections.addView(c.divider())
            sections.addView(sectionRow(s))
        }
        body.addView(sections, lp(MATCH, WRAP))

        body.addView(c.sectionTitle(c.getString(R.string.set_help)))
        val links = c.card().apply {
            addView(link(R.drawable.ic_report, c.getString(R.string.set_report_title), c.getString(R.string.set_report_note), false) { LogShare.shareReport(c) })
            addView(c.divider())
            addView(link(R.drawable.ic_alert, c.getString(R.string.diag_settings_item), null, false) { host.showDiag() })
            addView(c.divider())
            addView(link(R.drawable.ic_refresh_btn, c.getString(R.string.set_rerun_setup), null, false) { host.showOnboarding(rerun = true) })
            addView(c.divider())
            addView(link(R.drawable.ic_check, c.getString(R.string.set_check_ready), null, false) { host.showOnboarding(checklist = true) })
            addView(c.divider())
            addView(link(R.drawable.ic_terminal, c.getString(R.string.set_for_devs), null, true) { host.showDev() })
            addView(c.divider())
            addView(link(R.drawable.ic_logo, c.getString(R.string.about_title), c.getString(R.string.about_note), false) { host.showAbout() })
        }
        body.addView(links, lp(MATCH, WRAP))

        body.addView(View(c), lp(MATCH, c.dp(12), 1f))
        val ver = try {
            c.packageManager.getPackageInfo(c.packageName, 0).versionName
        } catch (_: Exception) {
            "?"
        }
        body.addView(c.text(c.getString(R.string.set_footer, ver), 13f, 400, c.clr(R.color.on2)).apply { gravity = Gravity.CENTER }, lp(MATCH, WRAP))
        body.addView(supportButton(), LinearLayout.LayoutParams(WRAP, c.dp(44)).margins(c, 0, 12, 0, 8).apply { gravity = Gravity.CENTER_HORIZONTAL })

        refreshSummaries()
        view = scaffold(c, c.getString(R.string.set_title), { host.back() }, body)
    }

    override fun onShow() = refreshSummaries()

    override fun tick() = refreshSummaries()

    override fun onPermissionResult() = refreshSummaries()

    private fun sectionRow(s: SettingsSection): View {
        val c = ctx
        val sum = c.text("", 14f, 400, c.clr(R.color.on2)).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        summaries[s] = sum
        return c.hbox(14).apply {
            pad(c, 14, 12, 12, 12)
            minimumHeight = c.dp(76)
            background = c.rippleBg(null, 0)
            isClickable = true
            setOnClickListener { host.showSettingsSection(s) }
            val badge = FrameLayout(c).apply {
                background = c.shape(c.clr(R.color.pric), 14)
                addView(c.icon(s.iconRes, 22, c.clr(R.color.acc)), FrameLayout.LayoutParams(c.dp(22), c.dp(22), Gravity.CENTER))
            }
            addView(badge, c.lpDp(c.dp(44), 44))
            val col = c.vbox(2).apply {
                addView(c.text(c.getString(s.titleRes), 17f, 500))
                addView(sum)
            }
            addView(col, lp(0, WRAP, 1f))
            addView(c.icon(R.drawable.ic_chevron, 20, c.clr(R.color.on2)))
        }
    }

    /** Подписи под разделами: текущие значения, а при проблеме — её описание цветом предупреждения. */
    private fun refreshSummaries() {
        val c = ctx
        fun set(s: SettingsSection, text: String, color: Int = R.color.on2) {
            val tv = summaries[s] ?: return
            if (tv.text.toString() != text) tv.text = text
            tv.setTextColor(c.clr(color))
        }
        val bridgeMode = BridgeMode.effective(aa.bridgeMode, Build.VERSION.SDK_INT)
        if (bridgeMode == BridgeMode.DESKTOP) {
            val (act, actColor) = c.desktopActivation()
            set(SettingsSection.MODE, c.getString(R.string.bm_sum_state, c.getString(R.string.bm_desktop), act), actColor)
        } else {
            set(SettingsSection.MODE, c.getString(R.string.bm_aa))
        }

        val lang = c.getString(LANGS.firstOrNull { it.first == AppLocale.get(c) }?.second ?: R.string.lang_system)
        val theme = c.getString(THEMES.firstOrNull { it.first == AppTheme.get(c) }?.second ?: R.string.theme_system)
        set(SettingsSection.APPEARANCE, c.getString(R.string.set_sum_appearance, lang, theme))

        val mode = c.getString(if (aa.transcode) R.string.set_transcode_title else R.string.set_direct_title)
        val geo = aa.videoGeometry.effective(aa.transcode)
        val res = if (geo is VideoMode) c.getString(geo.titleRes) else geo.outLabel
        val dpi = aa.aaDensity.takeIf { it != AaDensity.AUTO && BridgeMode.effective(aa.bridgeMode, Build.VERSION.SDK_INT) != BridgeMode.DESKTOP }
            ?.let { c.getString(R.string.set_sum_density, it) }
        set(SettingsSection.VIDEO, listOfNotNull(mode, res, dpi, c.getString(aa.fpsSetting.titleRes)).joinToString(" · "))

        if (c.micMissing(aa)) {
            set(SettingsSection.SOUND, c.getString(R.string.mic_no_permission), R.color.warn)
        } else {
            val mic = c.getString(R.string.set_sum_mic, c.getString(MICS.first { it.first == aa.micMode }.second))
            val eq = if (aa.usbAudio && !aa.eq.isFlat) c.getString(R.string.eq_sum, c.eqPresetName(aa.eqPreset)) else null
            set(SettingsSection.SOUND, listOfNotNull(if (aa.usbAudio) c.getString(R.string.set_usb_audio_title) else null, eq, mic).joinToString(" · "))
        }

        val (upd, color) = c.updateStatus()
        set(SettingsSection.UPDATES, upd, color)

        if (BuildConfig.WIRELESS_BETA) {
            val car = CarProfile(c)
            val dev = car.btName ?: car.btMac ?: ""
            val carText = when {
                WlModePrefs(c).mode == WlMode.CARPLAY -> DexPrefs(c).carPlayTargetName
                !car.isSet -> null
                WlModePrefs(c).mode == WlMode.BOX -> dev      // запомненное устройство - бокс, «Машина:» тут неправда
                else -> c.getString(R.string.wl_car_line, dev)
            }
            set(SettingsSection.WIRELESS, listOfNotNull(CarLifeState.wireless ?: c.getString(R.string.wl_off), carText).joinToString(" · "))
        }
    }

    /**
     * «Поддержать Егора»: контурная пилюля под версией, открывает страницу поддержки на сайте
     * (реквизиты там, в приложении их нет). URL по языку: ru — СБП на /headswap/support/,
     * остальные — PayPal на /headswap/en/#donate (R.string.set_support_url).
     */
    private fun supportButton(): View {
        val c = ctx
        val fg = c.clr(R.color.acc)
        return c.hbox(8).apply {
            gravity = Gravity.CENTER
            pad(c, 18, 0, 18, 0)
            background = c.rippleBg(c.shape(0, 22, fg, 1.5f), 22)
            isClickable = true
            isFocusable = true
            addView(c.icon(R.drawable.ic_heart, 18, fg))
            addView(c.text(c.getString(R.string.set_support), 15f, 600, fg))
            setOnClickListener {
                try {
                    c.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(c.getString(R.string.set_support_url))))
                } catch (e: Exception) {
                    AppLog.e("поддержка: браузер не открылся: ${e.message}")
                }
            }
        }
    }

    private fun link(icon: Int, title: String, note: String?, chevron: Boolean, onClick: () -> Unit): View {
        val c = ctx
        return c.hbox(14).apply {
            pad(c, 16, 0, 16, 0)
            background = c.rippleBg(null, 0)
            isClickable = true
            setOnClickListener { onClick() }
            addView(c.icon(icon, 22, c.clr(R.color.on2)))
            addView(c.text(title, 16f, 500), lp(0, WRAP, 1f))
            if (note != null) addView(c.text(note, 13f, 400, c.clr(R.color.on2)))
            if (chevron) addView(c.icon(R.drawable.ic_chevron, 20, c.clr(R.color.on2)))
            layoutParams = c.lpDp(MATCH, 56)
        }
    }
}

/** Переключатель из нескольких кнопок в рамке; выбранная залита pric и помечена «✓». */
class Segmented(val ctx: Context, private val labels: List<String>, sp: Float, val onPick: (Int) -> Unit) {
    private val buttons = ArrayList<TextView>()
    val view: LinearLayout = ctx.hbox().apply {
        background = ctx.shape(0, 24, ctx.clr(R.color.line), 1.5f)
        clipToOutline = true
    }

    init {
        for ((i, label) in labels.withIndex()) {
            val b = ctx.text(label, sp, 600).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                pad(ctx, 6, 0, 6, 0)
                isClickable = true
                setOnClickListener { onPick(i) }
            }
            buttons.add(b)
            view.addView(b, lp(0, ctx.dp(48), 1f))
        }
    }

    fun setSelected(sel: Int) {
        for ((i, b) in buttons.withIndex()) {
            val on = i == sel
            b.background = ctx.rippleBg(if (on) ctx.shape(ctx.clr(R.color.pric), 0) else null, 0)
            b.setTextColor(ctx.clr(if (on) R.color.onpric else R.color.on))
            b.text = if (on) "✓ ${labels[i]}" else labels[i]
        }
    }

    /** Недоступный переключатель затемнён, нажатия не проходят (клик висит на каждой кнопке, не на рамке). */
    fun setEnabled(on: Boolean) {
        view.alpha = if (on) 1f else 0.45f
        for (b in buttons) {
            b.isEnabled = on
            b.isClickable = on
        }
    }
}

/** Один раздел настроек (язык и тема, видео, звук, ГУ, обновления). */
class SettingsSectionScreen(host: MainActivity, val section: SettingsSection) : Screen(host) {
    private val aa = AaPrefs(ctx)
    private val langRows = LinkedHashMap<String, RadioRow>()
    private val themeRows = LinkedHashMap<String, RadioRow>()
    private val micRows = HashMap<MicMode, RadioRow>()
    private var musicPick: PickField? = null
    private val navChannelRows = LinkedHashMap<NavChannel, RadioRow>()
    private var makePick: PickField? = null
    private var modeSeg: Segmented? = null
    private var actHost: LinearLayout? = null
    /** Приложения для просмотра видео: видны в режиме Android Auto. */
    private var aaBox: LinearLayout? = null
    /** Плашка статуса активации сверху режима «Свой лаунчер». */
    private var actBanner: View? = null
    private var actBannerIcon: ImageView? = null
    private var actBannerText: TextView? = null
    /** Строка «Звонки и контакты»: видна, если выбран Headswap и не всё разрешено. */
    private var phoneCardRow: View? = null
    private var ownLauncherSelected = true
    private var phoneActivation: PhoneActivationBlock? = null
    private var transcodeSeg: Segmented? = null
    private var transcodeDesc: View? = null
    private var directDesc: View? = null
    private var customResNote: TextView? = null
    private var resField: LinearLayout? = null
    private var resValue: TextView? = null
    private var resRatio: TextView? = null
    private var resSub: TextView? = null
    private var resChevron: ImageView? = null
    private var resPopup: PopupWindow? = null
    private var fpsSeg: Segmented? = null
    private var desktopFpsSeg: Segmented? = null
    private var desktopFpsNote: TextView? = null
    private var videoRangeSeg: Segmented? = null
    private var densityValue: TextView? = null
    private var densitySub: TextView? = null
    private var densityMinus: View? = null
    private var densityPlus: View? = null
    private var densityAuto: TextView? = null
    private var fpsNote: TextView? = null
    private var micNote: TextView? = null
    private val eqPresetBtns = ArrayList<Pair<TextView, EqPreset>>()
    private val eqBars = ArrayList<SeekBar>()
    private val eqValues = ArrayList<TextView>()
    private var eqPreBar: SeekBar? = null
    private var eqPreValue: TextView? = null
    private var eqUsbNote: TextView? = null
    private var eqEntrySub: TextView? = null
    private var eqEntryRow: View? = null
    /** Карточка приложений для видео: пересобирается при каждом возврате на экран (после браузера и установщика). */
    private var appsHost: LinearLayout? = null
    private var updStatus: TextView? = null
    private var updButton: TextView? = null
    /** Корень раздела «По воздуху» (только у SettingsSection.WIRELESS) и то, что в нём нарисовано сейчас. */
    private var wlRoot: LinearLayout? = null
    private var wlShown: WlView? = null
    /** «Сменить» нажато: показываем выбор способа, режим меняется только нажатием на карточку. */
    private var wlChoosing = false
    private var wlNoPermission = false
    private var wlAwaitingPermission = false
    /** Запрос разрешений был от старта бокса (BLUETOOTH_CONNECT + Wi-Fi). */
    private var wlAwaitingBox = false
    private var wlAwaitingCarPermission = false
    /** Нажато «Выбрать бокс»: когда бокс появится в CarProfile, стартуем его сами. */
    private var wlPickingBox = false
    private var wlBtNear = false
    /** CarPlay: «Активировать» (тот же поток, что на главном), запрос BLUETOOTH_CONNECT при первом выборе магнитолы, запрос перед стартом сервиса, список bonded. */
    private var wlActivation: PhoneActivationBlock? = null
    private var wlCpAsked = false
    private var wlAwaitingCp = false
    private var wlCpDevices: List<BtPick> = emptyList()
    private var wlCpAt = 0L
    private var wlBtBusy = false
    private var wlBtAt = 0L
    private var wlHotspotUp = false
    private var wlHotspotAt = 0L
    /** Запрос разрешений был от «Прошить бокс» / «Вернуть заводскую»; это цель прошивки. */
    private var wlAwaitingFlash: BoxFlasher.Target? = null
    private var wlKeepOn = false
    private var callsRow: ToggleRow? = null
    private var callsAwaitingPermission = false
    private var wlCwSsid: EditText? = null
    private var wlCwPass: EditText? = null
    /** Введённое в поля, пока экран перестраивается (смена этапа не должна стирать набранное). */
    private var wlCwDraftSsid: String? = null
    private var wlCwDraftPass: String? = null
    private var wlCwResult: TextView? = null
    private var wlCwResultText = ""
    private var wlCwResultColor = R.color.on2
    /** Запрос сети машины из «Сохранить и проверить»; null - проверки нет. */
    private var wlCwCheck: CarNetwork? = null
    private val cwHandler = Handler(Looper.getMainLooper())
    private val body: LinearLayout = ctx.vbox(6).apply { pad(ctx, 16, 4, 16, 16) }
    override val view: View

    init {
        when (section) {
            SettingsSection.MODE -> buildMode()
            SettingsSection.APPEARANCE -> buildAppearance()
            SettingsSection.VIDEO -> buildVideo()
            SettingsSection.SOUND -> buildSound()
            SettingsSection.EQ -> buildEq()
            SettingsSection.UPDATES -> body.addView(updateCard(), lp(MATCH, WRAP).margins(ctx, 0, 8, 0, 0))
            SettingsSection.WIRELESS -> body.addView(wirelessCard(), lp(MATCH, WRAP).margins(ctx, 0, 8, 0, 0))
        }
        view = scaffold(ctx, ctx.getString(section.titleRes), { host.back() }, body)
    }

    override fun onShow() {
        if (section == SettingsSection.MODE) refreshMode()      // активацию могли выполнить, пока экран был закрыт
        if (section == SettingsSection.VIDEO) refreshVideoMode()      // своё разрешение могли поменять в разделе для разработчиков
        refreshMic()
        refreshEq()
        refreshEqEntry()
        refreshApps()
        refreshUpdate()
        refreshWireless()
        if (aaBox?.visibility == View.VISIBLE) maybeShowAppsWarning()
    }

    override fun onHide() {
        resPopup?.dismiss()
        musicPick?.dismiss()
        makePick?.dismiss()
        keepScreenOn(false)
    }

    override fun tick() {
        if (section == SettingsSection.MODE) refreshMode()
        refreshUpdate()
        refreshWireless()
    }

    override fun onPermissionResult() {
        refreshMic()
        refreshPhoneCardPermissions()
        phoneActivation?.onPermissionResult()
        wlActivation?.onPermissionResult()
        onCallsPermissionResult()
        if (wlAwaitingPermission) {
            wlAwaitingPermission = false
            val lan = Build.VERSION.SDK_INT < 37 || NetProbe.localNetworkGranted(ctx) == "granted"
            if (!lan) wlNoPermission = true
            else startWireless()
        }
        if (wlAwaitingCarPermission) {
            wlAwaitingCarPermission = false
            CarPairing.start(host)      // без разрешения выбор всё равно возможен, refreshWireless предупредит
        }
        if (wlAwaitingCp) {
            wlAwaitingCp = false
            startCarPlay()      // при частичном отказе всё равно пробуем: сервис покажет причину ошибкой
        }
        if (wlAwaitingBox) {
            wlAwaitingBox = false
            startBoxService()           // при частичном отказе всё равно пробуем — упадёт с понятным логом
        }
        wlAwaitingFlash?.let {
            wlAwaitingFlash = null
            if (flashPermissions().isEmpty()) BoxFlasher.start(ctx, it) else wlNoPermission = true
        }
        refreshWireless()
    }

    override fun onActivityResultDone() = refreshWireless()

    /** Раздел «По воздуху»: перестраивается, только когда меняется то, что на нём нарисовано ([WlView]), иначе поля ввода теряют фокус. */
    private fun wirelessCard(): View {
        val root = ctx.vbox(6)
        wlRoot = root
        refreshWireless()
        return root
    }

    /** Нарисованное: модель экрана и тексты, которых в ней нет. Равные значения - перерисовка не нужна. */
    private data class WlView(
        val s: WlScreen,
        /** Имя машины, сети (SSID) или бокса для строки «запомнено». */
        val name: String,
        val wireless: String?,
        val warn: String,
        val noPermission: Boolean,
        val result: Boolean,
        /** Имя прошитого бокса для строки «Бокс прошит · имя»; null - неизвестно. */
        val flashedName: String?,
        /** Прошивальщик идёт (или показывает итог): вместо шагов настройки рисуем его карточку. */
        val fl: FlView?,
        /** Бокс в режиме AA: подсказка включить беспроводной AA в самом Android Auto. */
        val aaHint: Boolean,
        /** CarPlay: сопряжённые магнитолы для выбора (только у CP_PICK). */
        val cpDevices: List<BtPick> = emptyList(),
    )

    /** Что прошивальщик показывает: смена любого поля - перерисовка. */
    private data class FlView(
        val step: BoxFlasher.Step,
        val progress: Int,
        val target: BoxFlasher.Target,
        val boxName: String?,
        val wrong: Map<String, String>?,
    )

    private fun refreshWireless() {
        val root = wlRoot ?: return
        val c = ctx
        val mode = WlModePrefs(c).mode
        val stage = CarLifeState.wlStage
        val car = CarProfile(c)
        val cw = CarWifi(c)
        if (wlPickingBox && mode == WlMode.BOX && car.isSet) {
            wlPickingBox = false
            onBoxStart()
        }
        val now = SystemClock.elapsedRealtime()
        if (WlScreenLogic.needsBt(mode, car.isSet, stage)) {
            if (!wlBtBusy && now - wlBtAt >= WL_POLL_MS) {
                wlBtBusy = true
                wlBtAt = now
                CarBtState.check(c, car.btMac) { near ->
                    wlBtBusy = false
                    wlBtNear = near
                    refreshWireless()
                }
            }
        } else {
            wlBtNear = false
        }
        if (mode == WlMode.HOTSPOT && stage != WlStage.OFF) {
            if (now - wlHotspotAt >= WL_POLL_MS) {
                wlHotspotAt = now
                wlHotspotUp = HotspotDetect.isUp(c)
            }
        }
        if (BoxFlasher.step == BoxFlasher.Step.DONE) BoxFlasher.reset()      // итог - сам экран: ряд «прошит» (после отката - «не прошит»)
        val prefs = WlModePrefs(c)
        val fl = if (mode == WlMode.BOX && BoxFlasher.step != BoxFlasher.Step.IDLE) {
            FlView(BoxFlasher.step, BoxFlasher.progress, BoxFlasher.target, BoxFlasher.boxName, BoxFlasher.wrong)
        } else null
        keepScreenOn(BoxFlasher.busy)
        val flashed = mode == WlMode.BOX && prefs.flashed()
        val cp = if (mode == WlMode.CARPLAY) {
            WlCarPlay(
                activated = DelegatedDesktopAccess.isReady(c) && CarPlayIdentity.bluetoothMac(c) != PLACEHOLDER_MAC,
                chosen = CarPlayAuto.chosen(c), alive = CarPlayService.alive, status = CarPlayService.status,
            )
        } else null
        val s = WlScreenLogic.screen(mode, wlChoosing, stage, car.isSet, cw.isSet, wlBtNear, wlHotspotUp, flashed, cp)
        if (s.kind == WlKind.CP_PICK) {
            // как onCarPick: BLUETOOTH_CONNECT один раз при входе в выбор; отказ выбор не блокирует (список тогда пуст, автоподбор работает)
            if (!carBtGranted() && !wlCpAsked) {
                wlCpAsked = true
                host.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQ_CAR_BT)
            }
            if (now - wlCpAt >= WL_POLL_MS) {
                wlCpAt = now
                wlCpDevices = bondedForPick(c)
            }
        }
        val warn = when {
            mode == WlMode.CARPLAY -> if ((s.kind == WlKind.READY || s.kind == WlKind.CP_PICK) && !carBtGranted()) c.getString(R.string.wl_car_no_permission) else ""
            (mode != WlMode.P2P && mode != WlMode.BOX) || s.kind == WlKind.CHOOSE || s.kind == WlKind.STATE -> ""
            !CarPairing.available(c) -> c.getString(R.string.wl_car_unavailable)
            // без BLUETOOTH_CONNECT (31+) система не доставляет ACL выбранной машины: триггер молчит
            car.isSet && !carBtGranted() -> c.getString(R.string.wl_car_no_permission)
            else -> ""
        }
        val name = when (mode) {
            WlMode.CAR_WIFI -> cw.ssid.orEmpty()      // SSID на экране показываем, в логи и отчёт он не уходит
            WlMode.CARPLAY -> DexPrefs(c).let { p -> p.carPlayTargetMac?.let { p.carPlayTargetName ?: it } ?: c.getString(R.string.wl_cp_auto_name) }
            else -> if (car.isSet) car.btName ?: car.btMac.orEmpty() else ""
        }
        val wireless = when {
            s.kind != WlKind.STATE -> null
            mode == WlMode.CARPLAY -> cp?.status?.fault?.let { c.getString(CarPlayText.fault(it)) }
            else -> CarLifeState.wireless
        }
        val v = WlView(
            s, name, wireless, warn, wlNoPermission,
            wlCwResultText.isNotEmpty() && s.kind != WlKind.SETUP,
            prefs.boxFlashedName.takeIf { s.flashedRow }, fl,
            mode == WlMode.BOX && BridgeMode.effective(aa.bridgeMode, Build.VERSION.SDK_INT) == BridgeMode.ANDROID_AUTO,
            if (s.kind == WlKind.CP_PICK) wlCpDevices else emptyList(),
        )
        if (v == wlShown) return
        wlShown = v
        rebuildWireless(root, v)
    }

    private fun rebuildWireless(root: LinearLayout, v: WlView) {
        val c = ctx
        wlCwSsid?.let { wlCwDraftSsid = it.text.toString() }
        wlCwPass?.let { wlCwDraftPass = it.text.toString() }
        wlCwSsid = null
        wlCwPass = null
        wlCwResult = null
        root.removeAllViews()
        val s = v.s
        if (s.kind == WlKind.CHOOSE) {
            buildChoose(root, s.mode)
            return
        }
        val fl = v.fl
        root.addView(modeRow(s.mode, locked = BoxFlasher.busy), lp(MATCH, WRAP).margins(c, 0, 8, 0, 0))
        if (fl != null) {
            buildFlasher(root, fl)
            return
        }
        if (s.flashedRow) {
            root.addView(okRow(v.flashedName?.let { c.getString(R.string.wl_row_flashed, it) } ?: c.getString(R.string.wl_row_flashed_noname)), lp(MATCH, WRAP))
        }
        if (s.kind == WlKind.SETUP) root.addView(setupCard(s.mode, s.flashedRow), lp(MATCH, WRAP))
        if (s.kind == WlKind.CP_NOACT) root.addView(noticeRow(c.getString(R.string.wl_cp_noact), warn = true), lp(MATCH, WRAP))
        if (s.kind == WlKind.CP_PICK) buildCarPlayPick(root, v)
        if (s.deviceRow) root.addView(deviceRow(s.mode, v.name), lp(MATCH, WRAP))
        if (s.mode == WlMode.CARPLAY && s.kind == WlKind.READY) root.addView(noticeRow(c.getString(R.string.wl_cp_warn), warn = true), lp(MATCH, WRAP))
        if (s.mode == WlMode.CAR_WIFI && (s.kind == WlKind.SETUP || v.result)) {
            root.addView(c.text(wlCwResultText, 13f, 400, c.clr(wlCwResultColor)).apply {
                visibility = if (wlCwResultText.isEmpty()) View.GONE else View.VISIBLE
                wlCwResult = this
            }, lp(MATCH, WRAP).margins(c, 8, 0, 8, 0))
        }
        when (s.kind) {
            WlKind.STATE -> root.addView(statusCard(s, v), lp(MATCH, WRAP))
            WlKind.BOX_WAIT -> root.addView(boxWaitCard(), lp(MATCH, WRAP))
            else -> {}
        }
        val label = when (s.main) {
            WlMain.NONE -> null
            WlMain.PICK_CAR -> R.string.wl_car_pick
            WlMain.PICK_BOX -> R.string.wl_box_pick
            WlMain.FLASH_BOX -> R.string.wl_box_flash
            WlMain.SAVE_NET -> R.string.wl_cw_save
            WlMain.WAIT_WIFI -> R.string.wl_start
            WlMain.CONNECT_BOX -> R.string.wl_btn_connect
            WlMain.HOTSPOT_ON -> R.string.wl_btn_hotspot_on
            WlMain.OPEN_WIFI -> R.string.wl_btn_open_wifi
            WlMain.CP_ACTIVATE -> R.string.home_desk_btn_activate
            WlMain.CP_WAIT -> R.string.wl_cp_wait
            WlMain.CP_RETRY -> R.string.carplay_btn_retry
        }
        // высота кнопок задаётся явно: pill с WRAP сжимается до высоты текста
        if (label != null) {
            root.addView(c.primaryButton(c.getString(label), heightDp = 60, sp = 17f).apply { setOnClickListener { onWlMain(s.main) } },
                lp(MATCH, c.dp(60)))
        }
        val secondary = when (s.secondary) {
            WlSecondary.NONE -> null
            WlSecondary.ALREADY_FLASHED -> R.string.wl_box_already
            WlSecondary.RESTORE_STOCK -> R.string.wl_box_restore
        }
        if (secondary != null) {
            root.addView(c.outlineButton(c.getString(secondary), heightDp = 60, sp = 17f).apply { setOnClickListener { onWlSecondary(s.secondary) } },
                lp(MATCH, c.dp(60)))
        }
        if (v.warn.isNotEmpty()) root.addView(c.text(v.warn, 13f, 400, c.clr(R.color.warn)), lp(MATCH, WRAP).margins(c, 8, 0, 8, 0))
        if (v.noPermission && (s.main == WlMain.FLASH_BOX || s.secondary == WlSecondary.RESTORE_STOCK)) {
            root.addView(c.text(c.getString(R.string.fl_no_permission), 13f, 400, c.clr(R.color.warn)), lp(MATCH, WRAP).margins(c, 8, 0, 8, 0))
        }
        if (v.noPermission && s.main == WlMain.WAIT_WIFI) {
            root.addView(c.text(c.getString(R.string.wl_no_permission), 13f, 400, c.clr(R.color.warn)), lp(MATCH, WRAP).margins(c, 8, 0, 8, 0))
        }
        if (s.stop) {
            root.addView(c.outlineButton(c.getString(R.string.wl_btn_stop), heightDp = 60, sp = 17f).apply {
                setOnClickListener { if (s.mode == WlMode.CARPLAY) CarPlayService.stop(c) else stopIfRunning() }
            }, lp(MATCH, c.dp(60)))
        }
        // без галочки в Android Auto бокс не уходит в режим AA и ГУ через него молчит (лог 30.11)
        if (v.aaHint) {
            root.addView(c.text(c.getString(R.string.wl_box_aa_hint), 14f, 500, c.clr(R.color.pri)).apply {
                setOnClickListener { Actions.openAaSettings(c) }
            }, lp(MATCH, WRAP).margins(c, 8, 4, 8, 0))
        }
        if (s.mode == WlMode.BOX) {
            root.addView(c.hbox(14).apply {
                background = c.rippleBg(wlCard(), 20)
                pad(c, 16, 12, 16, 12)
                isClickable = true
                addView(c.icon(R.drawable.ic_car_usb, 28, c.clr(R.color.on2)))
                addView(c.vbox(2).apply {
                    addView(c.text(c.getString(R.string.wl_box_buy), 16f, 600))
                    addView(c.text(c.getString(R.string.wl_box_supported), 13f, 400, c.clr(R.color.on2)))
                }, lp(0, WRAP, 1f))
                addView(c.icon(R.drawable.ic_open, 20, c.clr(R.color.on2)))
                setOnClickListener {
                    try {
                        c.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(BOX_BUY_URL)))
                    } catch (e: Exception) {
                        AppLog.e("бокс: браузер не открылся: ${e.message}")
                    }
                }
            }, lp(MATCH, WRAP).margins(c, 0, 16, 0, 0))
        }
    }

    private fun wlCard(radius: Int = 20, fill: Int = R.color.surf): GradientDrawable = ctx.shape(ctx.clr(fill), radius)

    private fun wlModeName(m: WlMode): Int = WL_MODES.first { it.mode == m }.title

    /** Выбор способа: четыре карточки, текущая подсвечена, внизу плашка про кабель. */
    private fun buildChoose(root: LinearLayout, current: WlMode) {
        val c = ctx
        root.addView(c.text(c.getString(R.string.wl_choose_title), 20f, 600), lp(MATCH, WRAP).margins(c, 8, 8, 8, 6))
        for (m in WL_MODES.filter { it.mode != WlMode.CARPLAY || carPlayAvailable() }) {
            val cur = m.mode == current
            val main = if (cur) R.color.onpric else R.color.on
            val sub = if (cur) R.color.onpric else R.color.on2
            root.addView(c.hbox(14).apply {
                background = c.rippleBg(wlCard(20, if (cur) R.color.pric else R.color.surf), 20)
                minimumHeight = c.dp(88)
                pad(c, 16, 12, 16, 12)
                isClickable = true
                setOnClickListener { onWlModePick(m.mode) }
                addView(c.icon(m.icon, 28, c.clr(sub)))
                addView(c.vbox(2).apply {
                    if (m.mode == WlMode.CARPLAY) {
                        addView(c.hbox(8).apply {
                            addView(c.text(c.getString(m.title), 17f, 600, c.clr(main)))
                            addView(c.text(c.getString(R.string.wl_beta), 12f, 600, c.clr(R.color.onpric)).apply {
                                background = c.shape(c.clr(R.color.pric), 10)
                                pad(c, 8, 2, 8, 2)
                            })
                        })
                    } else {
                        addView(c.text(c.getString(m.title), 17f, 600, c.clr(main)))
                    }
                    addView(c.text(c.getString(m.sub), 14f, 400, c.clr(sub)))
                }, lp(0, WRAP, 1f))
                addView(if (cur) c.icon(R.drawable.ic_check, 22, c.clr(main)) else c.icon(R.drawable.ic_chevron, 20, c.clr(R.color.on2)))
            }, lp(MATCH, WRAP))
        }
        root.addView(c.hbox(14).apply {
            background = wlCard(20, R.color.surf2)
            pad(c, 16, 14, 16, 14)
            addView(c.icon(R.drawable.ic_plug, 28, c.clr(R.color.acc)))
            addView(c.vbox(2).apply {
                addView(c.text(c.getString(R.string.wl_cable_title), 16f, 600))
                addView(c.text(c.getString(R.string.wl_cable_sub), 14f, 400, c.clr(R.color.on2)))
            }, lp(0, WRAP, 1f))
        }, lp(MATCH, WRAP).margins(c, 0, 8, 0, 0))
    }

    /** Верхняя строка «Способ подключения · название · Сменить». */
    private fun modeRow(mode: WlMode, locked: Boolean = false): View {
        val c = ctx
        return c.hbox(14).apply {
            background = c.rippleBg(wlCard(), 20)
            minimumHeight = c.dp(68)
            pad(c, 16, 10, 16, 10)
            if (!locked) {
                isClickable = true
                setOnClickListener {
                    wlChoosing = true
                    refreshWireless()
                }
            }
            addView(c.vbox(2).apply {
                addView(c.text(c.getString(R.string.wl_mode_label), 13f, 400, c.clr(R.color.on2)))
                addView(c.text(c.getString(wlModeName(mode)), 17f, 600))
            }, lp(0, WRAP, 1f))
            if (!locked) addView(c.text(c.getString(R.string.wl_change), 14f, 600, c.clr(R.color.acc)))
        }
    }

    /** «Настройте один раз»: шаги по способам, для Wi-Fi машины - два поля. */
    private fun setupCard(mode: WlMode, flashed: Boolean = false): View {
        val c = ctx
        val card = c.vbox(16).apply {
            background = wlCard()
            pad(c, 16, 16, 16, 16)
        }
        card.addView(c.text(c.getString(R.string.wl_setup_title), 20f, 600))
        if (mode == WlMode.CAR_WIFI) {
            val cw = CarWifi(c)
            wlCwSsid = wifiField(c.getString(R.string.wl_cw_ssid_hint), password = false).apply { setText(wlCwDraftSsid ?: cw.ssid.orEmpty()) }
            wlCwPass = wifiField(c.getString(R.string.wl_cw_pass_hint), password = true).apply { setText(wlCwDraftPass ?: cw.pass) }
            for ((label, field) in listOf(R.string.wl_cw_ssid_label to wlCwSsid!!, R.string.wl_cw_pass_label to wlCwPass!!)) {
                card.addView(c.vbox(6).apply {
                    addView(c.text(c.getString(label), 14f, 500, c.clr(R.color.on2)))
                    addView(field, lp(MATCH, c.dp(52)))
                })
            }
            return card
        }
        val steps = when (mode) {
            WlMode.P2P -> listOf(R.string.wl_p2p_s1, R.string.wl_p2p_s2, R.string.wl_p2p_s3)
            WlMode.HOTSPOT -> listOf(R.string.wl_hs_s1, R.string.wl_hs_s2)
            WlMode.CARPLAY -> emptyList()      // у CarPlay своя настройка (CP_NOACT, CP_PICK), сюда не попадает
            // в Wi-Fi бокса приложение входит само; у прошитого бокс уже вставлен, «Прошейте» не нужно
            else -> if (flashed) listOf(R.string.wl_box_s2, R.string.wl_box_s4)
            else listOf(R.string.wl_box_s1, R.string.wl_box_sflash, R.string.wl_box_s2, R.string.wl_box_s4)
        }
        card.addView(c.vbox(14).apply {
            steps.forEachIndexed { i, res ->
                addView(c.hbox(12).apply {
                    gravity = Gravity.TOP
                    val num = FrameLayout(c).apply {
                        background = c.oval(c.clr(R.color.pric))
                        addView(c.text((i + 1).toString(), 14f, 700, c.clr(R.color.onpric)), FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
                    }
                    addView(num, LinearLayout.LayoutParams(c.dp(28), c.dp(28)))
                    addView(c.text(c.getString(res), 16f, 500).apply { pad(c, 0, 3, 0, 0) }, lp(0, WRAP, 1f))
                })
            }
        })
        return card
    }

    /** Строка с зелёной галкой и текстом, без действий. */
    private fun okRow(text: String): View {
        val c = ctx
        return c.hbox(12).apply {
            background = wlCard()
            minimumHeight = c.dp(56)
            pad(c, 16, 10, 16, 10)
            addView(wlCircle(28, R.color.okc, R.drawable.ic_check, 16, R.color.ok))
            addView(c.text(text, 17f, 600).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, lp(0, WRAP, 1f))
        }
    }

    /** «Машина/Сеть/Бокс запомнены · имя · Забыть». */
    private fun deviceRow(mode: WlMode, name: String): View {
        val c = ctx
        val label = when (mode) {
            WlMode.CAR_WIFI -> R.string.wl_row_net
            WlMode.BOX -> R.string.wl_row_box
            WlMode.CARPLAY -> R.string.wl_row_cp
            else -> R.string.wl_row_car
        }
        return c.hbox(12).apply {
            background = wlCard()
            minimumHeight = c.dp(68)
            pad(c, 16, 10, 8, 10)
            addView(wlCircle(28, R.color.okc, R.drawable.ic_check, 16, R.color.ok))
            addView(c.vbox(2).apply {
                addView(c.text(c.getString(label), 13f, 400, c.clr(R.color.on2)))
                addView(c.text(name, 17f, 600).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }, lp(0, WRAP, 1f))
            addView(c.text(c.getString(R.string.wl_forget), 14f, 600, c.clr(R.color.acc)).apply {
                pad(c, 8, 12, 8, 12)
                isClickable = true
                setOnClickListener { onWlForget(mode) }
            })
        }
    }

    private fun wlCircle(sizeDp: Int, fill: Int, icon: Int, iconDp: Int, tint: Int): FrameLayout = FrameLayout(ctx).apply {
        background = ctx.oval(ctx.clr(fill))
        addView(ctx.icon(icon, iconDp, ctx.clr(tint)), FrameLayout.LayoutParams(ctx.dp(iconDp), ctx.dp(iconDp), Gravity.CENTER))
        layoutParams = LinearLayout.LayoutParams(ctx.dp(sizeDp), ctx.dp(sizeDp))
    }

    /** Карточка состояния: точка и заголовок, подсказка движка, ступеньки. */
    private fun statusCard(s: WlScreen, v: WlView): View {
        val c = ctx
        val card = c.vbox(14).apply {
            background = wlCard()
            pad(c, 16, 16, 16, 16)
        }
        val title = when (s.title) {
            WlTitle.CONNECTED -> R.string.wl_t_connected
            WlTitle.CONNECTING -> R.string.wl_t_connecting
            WlTitle.HOTSPOT_OFF -> R.string.wl_t_hotspot_off
            WlTitle.NO_BOX_WIFI -> R.string.wl_t_no_box_wifi
            WlTitle.CP_ERROR -> R.string.carplay_err_title
            else -> R.string.wl_t_waiting
        }
        val dot = when (s.dot) {
            WlDot.OK -> R.color.ok
            WlDot.WARN -> R.color.warn
            WlDot.PRI -> R.color.pri
        }
        card.addView(c.vbox(4).apply {
            addView(c.hbox(12).apply {
                addView(View(c).apply { background = c.oval(c.clr(dot)) }, LinearLayout.LayoutParams(c.dp(12), c.dp(12)))
                addView(c.text(c.getString(title), 20f, 600))
            })
            v.wireless?.let { addView(c.text(it, 13f, 400, c.clr(R.color.on2))) }
        })
        card.addView(c.vbox(4).apply {
            for ((step, state) in s.steps) addView(stepRow(step, state, v.name))
        })
        return card
    }

    private fun stepRow(step: WlStep, state: WlStepState, deviceName: String): View {
        val c = ctx
        val label = when (step) {
            WlStep.BT_CAR -> R.string.wl_st_bt_car
            WlStep.WIFI_DIRECT -> R.string.wl_st_wifi_direct
            WlStep.JOIN_CAR_WIFI -> R.string.wl_st_join_cw
            WlStep.HOTSPOT -> if (state == WlStepState.ERROR) R.string.wl_st_hotspot else R.string.wl_st_hotspot_on
            WlStep.CAR_IN_NET -> R.string.wl_st_car_in_net
            WlStep.BT_BOX -> R.string.wl_st_bt_box
            WlStep.WIFI_BOX -> R.string.wl_st_wifi_box
            WlStep.CAR_LIVE -> R.string.wl_st_car_live
            WlStep.CP_WIFI -> R.string.wl_mode_cw
            WlStep.CP_PAIRING -> R.string.carplay_step_pairing
            WlStep.CP_DESKTOP -> R.string.wl_st_cp_desktop
        }
        val right = when {
            state != WlStepState.ERROR -> null
            step == WlStep.HOTSPOT -> c.getString(R.string.wl_st_off)
            step == WlStep.WIFI_BOX -> deviceName
            else -> null
        }
        return stepRowOf(c.getString(label), state, right)
    }

    /** Ступенька с готовым текстом: кружок состояния, подпись, справа (по желанию) предупреждение. */
    private fun stepRowOf(label: String, state: WlStepState, right: String?): View {
        val c = ctx
        val icon: View = when (state) {
            WlStepState.DONE -> wlCircle(24, R.color.okc, R.drawable.ic_check, 14, R.color.ok)
            WlStepState.ACTIVE -> WlRing(c).apply { layoutParams = LinearLayout.LayoutParams(c.dp(24), c.dp(24)) }
            WlStepState.WAIT -> View(c).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setStroke(c.dp(2), c.clr(R.color.line))
                }
                layoutParams = LinearLayout.LayoutParams(c.dp(24), c.dp(24))
            }
            WlStepState.ERROR -> FrameLayout(c).apply {
                background = c.oval(c.clr(R.color.warnc))
                addView(c.text("!", 14f, 700, c.clr(R.color.warn)), FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
                layoutParams = LinearLayout.LayoutParams(c.dp(24), c.dp(24))
            }
        }
        val color = when (state) {
            WlStepState.WAIT -> R.color.on2
            WlStepState.ERROR -> R.color.warn
            else -> R.color.on
        }
        return c.hbox(12).apply {
            minimumHeight = c.dp(36)
            addView(icon)
            addView(c.text(label, 15f, if (state == WlStepState.ACTIVE || state == WlStepState.ERROR) 600 else 500, c.clr(color)), lp(0, WRAP, 1f))
            if (right != null) addView(c.text(right, 13f, 400, c.clr(R.color.warn)).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
    }

    /** Бокс выбран и ждёт: компактная карточка, подключение идёт само. */
    private fun boxWaitCard(): View {
        val c = ctx
        return c.hbox(14).apply {
            background = wlCard()
            pad(c, 16, 16, 16, 16)
            addView(WlRing(c).apply { layoutParams = LinearLayout.LayoutParams(c.dp(24), c.dp(24)) })
            addView(c.vbox(2).apply {
                addView(c.text(c.getString(R.string.wl_t_box_wait), 20f, 600))
                addView(c.text(c.getString(R.string.wl_t_box_auto), 14f, 400, c.clr(R.color.on2)))
            }, lp(0, WRAP, 1f))
        }
    }

    private fun onWlMain(m: WlMain) {
        when (m) {
            WlMain.PICK_CAR -> onCarPick()
            WlMain.PICK_BOX -> {
                wlPickingBox = true
                onCarPick()
            }
            WlMain.FLASH_BOX -> onFlashStart(BoxFlasher.Target.HEADSWAP)
            WlMain.SAVE_NET -> onCarWifiSave()
            WlMain.WAIT_WIFI -> onWirelessStart()
            WlMain.CONNECT_BOX -> onBoxStart()
            WlMain.HOTSPOT_ON -> DiagActions.run(host, "hotspot")
            WlMain.OPEN_WIFI -> DiagActions.run(host, "wifi")
            WlMain.CP_ACTIVATE -> (wlActivation ?: PhoneActivationBlock(host, embedded = true).also { wlActivation = it }).activateNow()
            WlMain.CP_WAIT, WlMain.CP_RETRY -> onCarPlayStart()
            WlMain.NONE -> {}
        }
    }

    private fun onWlSecondary(m: WlSecondary) {
        when (m) {
            WlSecondary.ALREADY_FLASHED -> {
                WlModePrefs(ctx).boxFlashed = true      // через веб прошитость не узнать: верим человеку
                refreshWireless()
            }
            WlSecondary.RESTORE_STOCK -> onFlashStart(BoxFlasher.Target.STOCK)
            WlSecondary.NONE -> {}
        }
    }

    /** Остановить сервис, если он что-то ждёт или держит: смена способа и забытое устройство не должны оставлять его работать вхолостую. */
    private fun stopIfRunning() {
        if (CarLifeState.wlStage != WlStage.OFF) Actions.stopBridge(ctx)
    }

    private fun onWlModePick(m: WlMode) {
        val prefs = WlModePrefs(ctx)
        if (m != prefs.mode) {
            stopIfRunning()
            BoxFlasher.cancel()
            prefs.set(m)
            wlPickingBox = false
            wlCwResultText = ""
        }
        wlChoosing = false
        refreshWireless()
    }

    /** «Забыть» в строке: машина и бокс лежат в CarProfile, сеть машины - в CarWifi. */
    private fun onWlForget(mode: WlMode) {
        if (mode == WlMode.CAR_WIFI) {
            onCarWifiForget()
            return
        }
        if (mode == WlMode.CARPLAY) {
            CarPlayAuto.forget(ctx)      // не CarPairing: CarPlay не трогает CarProfile и CDM
            refreshWireless()
            return
        }
        stopIfRunning()
        CarPairing.forget(ctx)
        wlPickingBox = false
        refreshWireless()
    }

    private fun wifiField(hint: String, password: Boolean): EditText = EditText(ctx).apply {
        this.hint = hint
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(ctx.clr(R.color.on))
        setHintTextColor(ctx.clr(R.color.on2))
        typeface = ctx.sans(400)
        background = ctx.shape(ctx.clr(R.color.surf2), 14)
        pad(ctx, 16, 0, 16, 0)
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or
            if (password) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        typeface = ctx.sans(400)      // setInputType для пароля сам ставит моноширинный
    }

    private fun showCwResult(text: String, color: Int = R.color.on2) {
        wlCwResultText = text
        wlCwResultColor = color
        wlCwResult?.apply {
            this.text = text
            setTextColor(ctx.clr(color))
            visibility = View.VISIBLE
        }
        refreshWireless()      // в вариантах «сеть запомнена» строка результата появляется перерисовкой
    }

    /**
     * «Сохранить и проверить»: запрос сети машины с переднего плана, чтобы человек увидел и одобрил системный диалог (из фона
     * его не показать). Это только одобрение/проверка: через 5 с после входа запрос снимаем, дальше его держит сервис.
     */
    private fun onCarWifiSave() {
        val ssid = wlCwSsid?.text?.toString().orEmpty()
        val pass = wlCwPass?.text?.toString().orEmpty()
        if (ssid.isEmpty()) {
            showCwResult(ctx.getString(R.string.wl_cw_need_ssid), R.color.warn)
            return
        }
        CarWifi(ctx).save(ssid, pass)
        wlCwDraftSsid = null
        wlCwDraftPass = null
        wlCwCheck?.release("recheck")
        val net = CarNetwork(ctx)
        wlCwCheck = net
        showCwResult(ctx.getString(R.string.wl_cw_checking))
        val fail = {
            if (wlCwCheck === net) {
                showCwResult(ctx.getString(R.string.wl_cw_fail), R.color.warn)
                wlCwCheck = null
            }
        }
        net.request(
            ssid, pass, CW_CHECK_TIMEOUT_MS,
            onAvailable = {
                if (wlCwCheck === net) {
                    showCwResult(ctx.getString(R.string.wl_cw_ok), R.color.ok)
                    cwHandler.postDelayed({
                        if (wlCwCheck === net) {
                            net.release("check")
                            wlCwCheck = null
                        }
                    }, CW_CHECK_HOLD_MS)
                }
            },
            onUnavailable = { fail() },
            onLost = { fail() },
        )
        refreshWireless()
    }

    private fun onCarWifiForget() {
        stopIfRunning()
        CarWifi(ctx).clear()
        wlCwCheck?.release("forget")
        wlCwCheck = null
        wlCwDraftSsid = null
        wlCwDraftPass = null
        wlCwResultText = ""
        refreshWireless()
    }

    private fun carBtGranted() =
        Build.VERSION.SDK_INT < 31 || ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** На Android 12+ перед выбором просим BLUETOOTH_CONNECT (имя устройства, доставка ACL); отказ выбор не блокирует. */
    private fun onCarPick() {
        if (!carBtGranted()) {
            wlAwaitingCarPermission = true
            host.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQ_CAR_BT)
            return
        }
        CarPairing.start(host)
    }

    /**
     * На Android 17+ без ACCESS_LOCAL_NETWORK LAN режется молча: сначала спрашиваем, старт - в onPermissionResult.
     * BLUETOOTH_CONNECT (Android 12+) и «Устройства поблизости» (Wi-Fi Direct) - для ветки A, без них беспровод всё равно стартует.
     */
    private fun onWirelessStart() {
        wlNoPermission = false
        val ask = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 37 && NetProbe.localNetworkGranted(ctx) != "granted") ask += Manifest.permission.ACCESS_LOCAL_NETWORK
        if (!carBtGranted()) ask += Manifest.permission.BLUETOOTH_CONNECT
        // ветка A: вход в Wi-Fi Direct-группу ГУ; без него беспровод стартует, но только веткой B
        val p2p = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (ctx.checkSelfPermission(p2p) != PackageManager.PERMISSION_GRANTED) {
            ask += p2p
            // Android 12 молча отклоняет FINE без COARSE в том же запросе
            if (p2p == Manifest.permission.ACCESS_FINE_LOCATION) ask += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (ask.isNotEmpty()) {
            wlAwaitingPermission = true
            host.requestPermissions(ask.toTypedArray(), REQ_LOCAL_NETWORK)
            return
        }
        startWireless()
    }

    private fun startWireless() {
        AppLog.i("кнопка «Ждать машину по Wi-Fi»")
        ctx.startForegroundService(Intent(ctx, BridgeService::class.java).setAction(BridgeService.ACTION_WIFI_B))
    }

    /** CarPlay доступен как способ: тумблер «Для разработчиков» и API 33+ (NSD с привязкой к сети). */
    private fun carPlayAvailable() = Build.VERSION.SDK_INT >= 33 && DexPrefs(ctx).carPlayEnabled

    /** «Ждать машину» / «Повторить»: BLUETOOTH_CONNECT, вход в Wi-Fi машины и локальная сеть, потом [CarPlayService.start]. */
    private fun onCarPlayStart() {
        val ask = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 37 && NetProbe.localNetworkGranted(ctx) != "granted") ask += Manifest.permission.ACCESS_LOCAL_NETWORK
        if (!carBtGranted()) ask += Manifest.permission.BLUETOOTH_CONNECT
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
            ask += Manifest.permission.NEARBY_WIFI_DEVICES
        }
        if (ask.isNotEmpty()) {
            wlAwaitingCp = true
            host.requestPermissions(ask.toTypedArray(), REQ_LOCAL_NETWORK)
            return
        }
        startCarPlay()
    }

    private fun startCarPlay() {
        AppLog.i("кнопка «Ждать машину» (CarPlay)")
        CarPlayService.start(ctx)
        refreshWireless()
    }

    /** Магнитола выбрана: конкретная ([mac], [name]) или «автоматически» (mac = null). */
    private fun onCarPlayPick(mac: String?, name: String?) {
        CarPlayAuto.saveTarget(ctx, mac, name)
        refreshWireless()
    }

    /** Выбор магнитолы: «Найти автоматически», сопряжённые, подсказка про настройки Bluetooth, предупреждение про звонки. */
    private fun buildCarPlayPick(root: LinearLayout, v: WlView) {
        val c = ctx
        root.addView(c.text(c.getString(R.string.wl_cp_pick_title), 20f, 600), lp(MATCH, WRAP).margins(c, 8, 8, 8, 6))
        fun row(icon: Int, title: String, onClick: () -> Unit) = c.hbox(14).apply {
            background = c.rippleBg(wlCard(), 20)
            minimumHeight = c.dp(68)
            pad(c, 16, 10, 16, 10)
            isClickable = true
            setOnClickListener { onClick() }
            addView(c.icon(icon, 28, c.clr(R.color.on2)))
            addView(c.text(title, 17f, 600).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, lp(0, WRAP, 1f))
            addView(c.icon(R.drawable.ic_chevron, 20, c.clr(R.color.on2)))
        }
        root.addView(row(R.drawable.ic_refresh, c.getString(R.string.wl_cp_auto)) { onCarPlayPick(null, null) }, lp(MATCH, WRAP))
        for (d in v.cpDevices) root.addView(row(R.drawable.ic_car, d.name) { onCarPlayPick(d.mac, d.name) }, lp(MATCH, WRAP))
        root.addView(c.text(c.getString(R.string.wl_cp_not_listed), 14f, 500, c.clr(R.color.acc)).apply {
            pad(c, 8, 10, 8, 10)
            isClickable = true
            setOnClickListener {
                try {
                    c.startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                    AppLog.e("CarPlay: настройки Bluetooth не открылись: ${e.message}")
                }
            }
        }, lp(MATCH, WRAP))
        root.addView(noticeRow(c.getString(R.string.wl_cp_warn), warn = true), lp(MATCH, WRAP))
    }

    /** Плашка с кружком: предупреждение (оранжевый «!») или обычная (галка). */
    private fun noticeRow(text: String, warn: Boolean): View {
        val c = ctx
        return c.hbox(12).apply {
            background = wlCard()
            minimumHeight = c.dp(56)
            pad(c, 16, 10, 16, 10)
            addView(
                if (warn) wlCircle(28, R.color.warnc, R.drawable.ic_alert, 16, R.color.warn)
                else wlCircle(28, R.color.okc, R.drawable.ic_check, 16, R.color.ok),
            )
            addView(c.text(text, 15f, 500), lp(0, WRAP, 1f))
        }
    }

    /** Старт бокса: после выбора бокса (само) и кнопкой «Подключить». */
    private fun onBoxStart() {
        AppLog.i("старт бокса из настроек")
        // BLUETOOTH_CONNECT (RFCOMM к боксу) + «Устройства поблизости» (вход в Wi-Fi бокса)
        val ask = ArrayList<String>()
        if (!carBtGranted()) ask += Manifest.permission.BLUETOOTH_CONNECT
        val wifi = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (ctx.checkSelfPermission(wifi) != PackageManager.PERMISSION_GRANTED) {
            ask += wifi
            if (wifi == Manifest.permission.ACCESS_FINE_LOCATION) ask += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (ask.isNotEmpty()) {
            wlAwaitingBox = true
            host.requestPermissions(ask.toTypedArray(), REQ_LOCAL_NETWORK)
            return
        }
        startBoxService()
    }

    /** Разрешения прошивки: вход в Wi-Fi бокса и локальная сеть (панель на 192.168.1.101); Bluetooth не нужен. */
    private fun flashPermissions(): List<String> {
        val ask = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 37 && NetProbe.localNetworkGranted(ctx) != "granted") ask += Manifest.permission.ACCESS_LOCAL_NETWORK
        val wifi = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (ctx.checkSelfPermission(wifi) != PackageManager.PERMISSION_GRANTED) {
            ask += wifi
            if (wifi == Manifest.permission.ACCESS_FINE_LOCATION) ask += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        return ask
    }

    private fun onFlashStart(target: BoxFlasher.Target) {
        AppLog.i("прошивка бокса из настроек: $target")
        wlNoPermission = false
        stopIfRunning()      // мост бокса дерётся за ту же сеть
        val ask = flashPermissions()
        if (ask.isNotEmpty()) {
            wlAwaitingFlash = target
            host.requestPermissions(ask.toTypedArray(), REQ_LOCAL_NETWORK)
            return
        }
        BoxFlasher.start(ctx, target)
        refreshWireless()
    }

    private fun keepScreenOn(on: Boolean) {
        if (on == wlKeepOn) return
        wlKeepOn = on
        val w = host.window
        if (on) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // --- карточка прошивальщика ---

    private fun buildFlasher(root: LinearLayout, fl: FlView) {
        val c = ctx
        val stock = fl.target == BoxFlasher.Target.STOCK
        val found = fl.boxName?.let { c.getString(R.string.fl_found, it) } ?: c.getString(R.string.fl_found_noname)
        fun button(label: Int, main: Boolean, action: () -> Unit) {
            val b = if (main) c.primaryButton(c.getString(label), heightDp = 60, sp = 17f) else c.outlineButton(c.getString(label), heightDp = 60, sp = 17f)
            root.addView(b.apply { setOnClickListener { action(); refreshWireless() } }, lp(MATCH, c.dp(60)))
        }
        fun cancel() = button(R.string.act_cancel, false) { BoxFlasher.cancel() }
        fun failCard(title: Int, sub: Int) = root.addView(flCard(R.color.warn, c.getString(title), c.getString(sub)), lp(MATCH, WRAP))
        when (fl.step) {
            BoxFlasher.Step.DOWNLOAD, BoxFlasher.Step.JOIN -> {
                val dl = fl.step == BoxFlasher.Step.DOWNLOAD
                root.addView(flCard(R.color.pri, c.getString(R.string.fl_t_search), c.getString(R.string.fl_t_search_sub)).apply {
                    addView(c.vbox(4).apply {
                        addView(stepRowOf(c.getString(R.string.fl_st_downloaded), if (dl) WlStepState.ACTIVE else WlStepState.DONE, null))
                        addView(stepRowOf(c.getString(R.string.fl_st_join), if (dl) WlStepState.WAIT else WlStepState.ACTIVE, null))
                    })
                }, lp(MATCH, WRAP))
                cancel()
            }
            BoxFlasher.Step.CONFIRM -> {
                root.addView(okRow(found), lp(MATCH, WRAP))
                root.addView(
                    flCard(
                        R.color.pri,
                        c.getString(if (stock) R.string.fl_t_confirm_stock else R.string.fl_t_confirm),
                        c.getString(if (stock) R.string.fl_confirm_stock_sub else R.string.fl_confirm_sub),
                    ),
                    lp(MATCH, WRAP),
                )
                button(if (stock) R.string.fl_btn_restore else R.string.fl_btn_flash, true) { BoxFlasher.confirm() }
                cancel()
            }
            BoxFlasher.Step.UPLOAD, BoxFlasher.Step.INSTALL, BoxFlasher.Step.REBOOT -> {
                val up = fl.step == BoxFlasher.Step.UPLOAD
                val inst = fl.step == BoxFlasher.Step.INSTALL
                root.addView(okRow(found), lp(MATCH, WRAP))
                root.addView(flCard(R.color.pri, c.getString(R.string.fl_t_flashing), c.getString(R.string.fl_flashing_sub)).apply {
                    addView(c.hbox().apply {
                        background = c.shape(c.clr(R.color.surf2), 4)
                        weightSum = 100f
                        addView(View(c).apply { background = c.shape(c.clr(R.color.pri), 4) }, lp(0, c.dp(8), fl.progress.toFloat()))
                        addView(View(c), lp(0, c.dp(8), (100 - fl.progress).toFloat()))
                    }, lp(MATCH, c.dp(8)))
                    addView(c.vbox(4).apply {
                        addView(stepRowOf(c.getString(R.string.fl_st_downloaded), WlStepState.DONE, null))
                        addView(stepRowOf(c.getString(R.string.fl_st_upload, fl.progress), if (up) WlStepState.ACTIVE else WlStepState.DONE, null))
                        addView(stepRowOf(c.getString(R.string.fl_st_install), if (up) WlStepState.WAIT else if (inst) WlStepState.ACTIVE else WlStepState.DONE, null))
                        addView(stepRowOf(c.getString(R.string.fl_st_reboot), if (up || inst) WlStepState.WAIT else WlStepState.ACTIVE, null))
                    })
                }, lp(MATCH, WRAP))
            }
            BoxFlasher.Step.FAIL_UPLOAD -> {
                failCard(R.string.fl_t_fail_upload, R.string.fl_fail_upload_sub)
                button(R.string.fl_btn_retry, true) { BoxFlasher.retry() }
                cancel()
            }
            BoxFlasher.Step.FAIL_NET -> {
                failCard(R.string.fl_t_fail_net, R.string.fl_fail_net_sub)
                button(R.string.fl_btn_retry, true) { BoxFlasher.retry() }
                cancel()
            }
            BoxFlasher.Step.WRONG -> {
                root.addView(flCard(R.color.warn, c.getString(R.string.fl_t_wrong), c.getString(R.string.fl_wrong_sub)).apply {
                    addView(wrongTable(fl))
                }, lp(MATCH, WRAP))
                button(R.string.fl_btn_close, false) { BoxFlasher.reset() }
            }
            BoxFlasher.Step.LOST -> {
                failCard(R.string.fl_t_lost, R.string.fl_lost_sub)
                button(R.string.fl_btn_recheck, true) { BoxFlasher.recheck() }
                cancel()
            }
            BoxFlasher.Step.IDLE, BoxFlasher.Step.DONE -> {}
        }
    }

    /** Карточка прошивальщика: точка и заголовок, подсказка; ступеньки и прочее дописывает вызывающий. */
    private fun flCard(dot: Int, title: String, sub: String): LinearLayout {
        val c = ctx
        return c.vbox(14).apply {
            background = wlCard()
            pad(c, 16, 16, 16, 16)
            addView(c.vbox(4).apply {
                addView(c.hbox(12).apply {
                    addView(View(c).apply { background = c.oval(c.clr(dot)) }, LinearLayout.LayoutParams(c.dp(12), c.dp(12)))
                    addView(c.text(title, 20f, 600))
                })
                addView(c.text(sub, 14f, 400, c.clr(R.color.on2)))
            })
        }
    }

    /** «Нужен / Этот бокс» по строкам Чип, Прошивка, Версия, Wi-Fi. Пустое - «не отвечает». */
    private fun wrongTable(fl: FlView): View {
        val c = ctx
        val w = fl.wrong.orEmpty()
        val none = c.getString(R.string.fl_no_answer)
        fun row(label: String, need: String, have: String?, check: Boolean, header: Boolean = false) = c.hbox(8).apply {
            minimumHeight = c.dp(32)
            val bad = check && !need.equals(have, true)
            val col = if (header) R.color.on2 else R.color.on
            addView(c.text(label, 14f, 500, c.clr(R.color.on2)), lp(0, WRAP, 0.8f))
            addView(c.text(need, 14f, if (header) 500 else 600, c.clr(col)), lp(0, WRAP, 1f))
            addView(c.text(if (header) have.orEmpty() else have?.takeIf { it.isNotEmpty() } ?: none, 14f, if (header) 500 else 600, c.clr(if (bad || (!header && have.isNullOrEmpty())) R.color.warn else col)), lp(0, WRAP, 1.2f))
        }
        return c.vbox(2).apply {
            addView(row("", c.getString(R.string.fl_col_need), c.getString(R.string.fl_col_this), false, header = true))
            addView(row(c.getString(R.string.fl_row_chip), "AK3918AN", w["platform"], true))
            addView(row(c.getString(R.string.fl_row_fw), "Suding", w["custom"], true))
            addView(row(c.getString(R.string.fl_row_ver), "—", w["system_version"], false))
            addView(row(c.getString(R.string.fl_row_wifi), "—", fl.boxName, false))
        }
    }

    private fun startBoxService() {
        ctx.startForegroundService(Intent(ctx, BridgeService::class.java).setAction(BridgeService.ACTION_BOX))
    }

    private companion object {
        /** Лот бокса на AliExpress, проверенный в Vezel (AK3918AN, прошивка suding). */
        const val BOX_BUY_URL = "https://ali.click/49vws1a"
        /** Тот же код, что MainActivity.REQ_LOCAL_NETWORK: результат попадает в её лог. */
        const val REQ_LOCAL_NETWORK = 37
        /** BLUETOOTH_CONNECT перед выбором машины (38 занят диалогом CDM, CarPairing.REQ_CAR_PAIR). */
        const val REQ_CAR_BT = 39
        /** READ_PHONE_STATE при включении «Сообщать ГУ о звонках»; тот же код, что MainActivity.REQ_PHONE_STATE (лог результата). */
        const val REQ_PHONE_STATE = 40
        /** Разрешения карточки «Телефон» лаунчера Headswap Desktop. */
        const val REQ_PHONE_CARD = 41
        val PHONE_CARD_PERMISSIONS = listOf(
            Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS,
        )
        /** Проверка Wi-Fi машины из настроек: сколько ждём одобрения и входа, и сколько держим сеть после входа. */
        const val CW_CHECK_TIMEOUT_MS = 60_000L
        const val CW_CHECK_HOLD_MS = 5_000L
        /** Как часто спрашиваем Bluetooth запомненного устройства и состояние точки доступа: тик экрана 500 мс для этого часто. */
        const val WL_POLL_MS = 3_000L
        class WlModeInfo(val mode: WlMode, val title: Int, val sub: Int, val icon: Int)
        val WL_MODES = listOf(
            WlModeInfo(WlMode.P2P, R.string.wl_mode_p2p, R.string.wl_mode_p2p_sub, R.drawable.ic_car_wifi),
            WlModeInfo(WlMode.CAR_WIFI, R.string.wl_mode_cw, R.string.wl_mode_cw_sub, R.drawable.ic_wifi),
            WlModeInfo(WlMode.HOTSPOT, R.string.wl_mode_hotspot, R.string.wl_mode_hotspot_sub, R.drawable.ic_status_wifi),
            WlModeInfo(WlMode.BOX, R.string.wl_mode_box, R.string.wl_mode_box_sub, R.drawable.ic_car_usb),
            // показывается только при тумблере «Для разработчиков» (carPlayAvailable), но имя режима нужно всегда
            WlModeInfo(WlMode.CARPLAY, R.string.wl_mode_carplay, R.string.wl_mode_carplay_sub, R.drawable.ic_carplay),
        )
        /** Группы выпадающего списка разрешений; WIDE_836 отдельной строкой нет (это WIDE_976 в passthrough). */
        val RES_STANDARD = listOf(VideoMode.R800, VideoMode.R1024, VideoMode.R720, VideoMode.R1080)
        val RES_WIDE = listOf(VideoMode.WIDE, VideoMode.WIDE_MID, VideoMode.WIDE_HD, VideoMode.WIDE_640, VideoMode.WIDE_2_1, VideoMode.WIDE_976)
        val RES_PORTRAIT = listOf(VideoMode.PORTRAIT_960, VideoMode.PORTRAIT_1152)
        /** Слова названия машины, которые в списке разрешений не нужны: годы, двигатель, гибрид, рестайлинг. */
        val CAR_NAME_NOISE = Regex("""(?i)(19|20)\d\d([–-](19|20)?\d\d)?|\d\.\dT|гибрид|hybrid|дорестайл|рестайлинг|restyling|facelift|pre-facelift""")
    }

    private fun note(text: String, color: Int = R.color.on2): TextView =
        ctx.text(text, 13f, 400, ctx.clr(color)).also { body.addView(it, lp(WRAP, WRAP).margins(ctx, 8, 2, 8, 0)) }

    // --- режим моста ---

    private fun buildMode() {
        val c = ctx
        fun top() = lp(MATCH, WRAP).margins(c, 0, 10, 0, 0)
        if (!BridgeMode.desktopSupported(Build.VERSION.SDK_INT)) {
            // ниже Android 13 режим DESKTOP недоступен и трактуется как Android Auto
            body.addView(c.sectionTitle(c.getString(R.string.bm_title)))
            body.addView(c.text(c.getString(R.string.bm_need_13), 16f, 600, c.clr(R.color.warn)), lp(WRAP, WRAP).margins(c, 8, 4, 8, 0))
            note(c.getString(R.string.bm_aa_note))
            aaBox = buildAppsBox().also { body.addView(it, top()) }
            addHideFromRecents()
            return
        }
        val seg = Segmented(c, listOf(c.getString(R.string.bm_aa), c.getString(R.string.bm_own_launcher)), 15f) { setBridgeMode(BridgeMode.values()[it]) }
        modeSeg = seg
        body.addView(seg.view, lp(MATCH, WRAP))
        actHost = c.vbox(16).also { body.addView(it, top()) }
        aaBox = buildAppsBox().also { body.addView(it, top()) }
        addHideFromRecents()
        refreshMode()
    }

    /** «Скрыть Headswap из Недавних» — в обоих режимах (Егор 30.11: для AA тоже актуально). */
    private fun addHideFromRecents() {
        val c = ctx
        val dex = DexPrefs(c)
        body.addView(ToggleRow(c, c.getString(R.string.bm_hide_recents_title), c.getString(R.string.bm_hide_recents_sub), dex.hideFromRecents) {
            dex.hideFromRecents = it
            AppLog.i("настройка: скрыть из Недавних -> $it")
            host.applyHideFromRecents()
        }.view, lp(MATCH, WRAP).margins(c, 0, 16, 0, 0))
    }

    private fun setBridgeMode(m: BridgeMode) {
        if (aa.bridgeMode == m) return
        aa.bridgeMode = m
        host.applyHideFromRecents()
        val running = BridgeService.alive && CarLifeState.running
        AppLog.i("настройка: режим моста -> ${m.key}" + if (running) ", применится к следующему подключению (текущая сессия не прерывается)" else "")
        refreshMode()
    }

    private fun refreshMode() {
        val c = ctx
        val seg = modeSeg ?: return
        val desktop = aa.bridgeMode == BridgeMode.DESKTOP
        seg.setSelected(if (desktop) 1 else 0)
        refreshUsbAudio()
        aaBox?.visibility = if (desktop) View.GONE else View.VISIBLE
        val box = actHost ?: return
        if (!desktop) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE
        if (box.childCount == 0) buildActivation(box)      // токен создаётся только когда блок впервые понадобился
        refreshActBanner()
        refreshPhoneCardPermissions()      // разрешения могли выдать в системных настройках
        phoneActivation?.refresh()
    }

    /** Плашка статуса сверху «Своего лаунчера»: «доступ потерян» показываем как «не активирован». */
    private fun refreshActBanner() {
        val c = ctx
        val on = DelegatedDesktopAccess.status(c) == DelegatedDesktopAccess.Status.READY
        if (actBanner?.tag == on) return
        actBanner?.tag = on
        val fg = c.clr(if (on) R.color.ok else R.color.warn)
        actBanner?.background = c.shape(c.clr(if (on) R.color.okc else R.color.warnc), 16)
        actBannerIcon?.setImageResource(if (on) R.drawable.ic_check else R.drawable.ic_alert_circle)
        actBannerIcon?.imageTintList = ColorStateList.valueOf(fg)
        actBannerText?.text = c.getString(if (on) R.string.bm_banner_on else R.string.bm_banner_off)
        actBannerText?.setTextColor(fg)
    }

    /** Блок раздела «Режим» для своего лаунчера: статус, выбор лаунчера, разрешения звонков (только у Headswap), активация. */
    private fun buildActivation(box: LinearLayout) {
        val c = ctx
        val icon = c.icon(R.drawable.ic_alert_circle, 22, c.clr(R.color.warn))
        val label = c.text("", 16f, 600)
        actBannerIcon = icon
        actBannerText = label
        actBanner = c.hbox(12).apply {
            minimumHeight = c.dp(56)
            pad(c, 16, 0, 16, 0)
            addView(icon)
            addView(label, lp(0, WRAP, 1f))
        }.also { box.addView(it, lp(MATCH, WRAP)) }
        refreshActBanner()
        // журнал вызовов, контакты, звонок и ответ с экрана ГУ есть только у нашего лаунчера; строку создаём до списка: он зовёт колбэк сразу
        val permRow = phoneCardRow().also { phoneCardRow = it }
        buildDesktopLauncher(box) { ownLauncher ->
            ownLauncherSelected = ownLauncher
            refreshPhoneCardPermissions()
        }
        box.addView(permRow, lp(MATCH, WRAP))
        phoneActivation = PhoneActivationBlock(host).also { box.addView(it.view, lp(MATCH, WRAP)) }
        val dex = DexPrefs(c)
        box.addView(ToggleRow(c, c.getString(R.string.bm_auto_react_title), c.getString(R.string.bm_auto_react_sub), dex.autoReactivate) {
            dex.autoReactivate = it
            AppLog.i("настройка: восстанавливать активацию -> $it")
            // уже активирован: закрепить 5555 сейчас, пока есть Wi-Fi, а не ждать следующей активации
            if (it && DelegatedDesktopAccess.isReady(c)) VdmHostRestart.pinAfterActivation(c)
        }.view, lp(MATCH, WRAP).margins(c, 0, 12, 0, 0))
        refreshPhoneCardPermissions()
    }

    /**
     * Лаунчер на ГУ: наш Headswap или любой установленный HOME-лаунчер (CarDash, DriveDeck) в окне над нашей панелью
     * «Назад / Домой / Недавние». Выбор пишется в DexPrefs и применяется к идущему сеансу через showDesktop: наш
     * LauncherActivity по onNewIntent перечитывает выбор. Список читаем не на главном потоке.
     */
    private fun buildDesktopLauncher(box: LinearLayout, onSelected: (ownLauncher: Boolean) -> Unit) {
        val c = ctx
        val dex = DexPrefs(c)
        var options = emptyList<DesktopAppCatalog.Entry>()
        var loaded = false      // пока список лаунчеров не прочитан, выбранный чужой не считаем пропавшим
        val rows = LinkedHashMap<String?, RadioRow>()      // ключ - «пакет/класс», null - Headswap
        fun mark() {
            val current = DesktopPick.selected(dex.desktopComponent, options)?.key      // лаунчер пропал: показываем Headswap, он и запустится
            for ((key, row) in rows) row.setSelected(key == current)
            onSelected(current == null && (loaded || dex.desktopComponent == null))
        }
        val list = c.vbox(8)
        fun add(key: String?, title: String) {
            val row = RadioRow(c, title, "") {
                if (dex.desktopComponent == key) return@RadioRow
                dex.desktopComponent = key
                AppLog.i("настройка: лаунчер на ГУ -> ${key ?: "Headswap"}")
                mark()
                if (BridgeService.alive) BridgeService.requestDesktopHome(c)
            }
            rows[key] = row
            list.addView(row.view, lp(MATCH, WRAP))
        }
        add(null, c.getString(R.string.bm_launcher_own))
        mark()
        box.addView(c.sectionTitle(c.getString(R.string.bm_launcher_title)))
        box.addView(list, lp(MATCH, WRAP))
        Thread({
            val found = DesktopPick.installed(c)
            Handler(Looper.getMainLooper()).post {
                options = found
                loaded = true
                for (e in found) add(e.key, e.label)
                mark()
            }
        }, "desktop-launchers").apply { isDaemon = true; start() }
    }

    private fun missingPhoneCardPermissions(): List<String> = PHONE_CARD_PERMISSIONS.filter {
        ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }

    private fun requestPhoneCardPermissions() {
        val ask = missingPhoneCardPermissions()
        if (ask.isEmpty()) {
            Toast.makeText(ctx, R.string.l_perm_granted, Toast.LENGTH_SHORT).show()
            return
        }
        host.requestPermissions(ask.toTypedArray(), REQ_PHONE_CARD)
    }

    /** Строка «Звонки и контакты» нужна, пока выбран Headswap и что-то не разрешено; иначе её нет совсем. */
    private fun refreshPhoneCardPermissions() {
        phoneCardRow?.visibility = if (ownLauncherSelected && missingPhoneCardPermissions().isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun phoneCardRow(): View {
        val c = ctx
        return c.hbox(14).apply {
            minimumHeight = c.dp(72)
            pad(c, 16, 12, 12, 12)
            background = c.shape(c.clr(R.color.surf), 16)
            val tile = FrameLayout(c).apply {
                background = c.shape(c.clr(R.color.surf2), 12)
                addView(c.icon(R.drawable.ic_phone, 20, c.clr(R.color.acc)), FrameLayout.LayoutParams(c.dp(20), c.dp(20), Gravity.CENTER))
            }
            addView(tile, c.lpDp(c.dp(40), 40))
            addView(c.vbox(2).apply {
                addView(c.text(c.getString(R.string.l_perm_title), 16f, 500))
                addView(c.text(c.getString(R.string.l_perm_sub), 13f, 400, c.clr(R.color.on2)).apply { lineHeight = c.dp(17) })
            }, lp(0, WRAP, 1f))
            addView(c.primaryButton(c.getString(R.string.l_perm_allow), heightDp = 40, sp = 15f).apply {
                setOnClickListener { requestPhoneCardPermissions() }
            }, c.lpDp(WRAP, 40))
        }
    }

    // --- язык и тема ---

    private fun buildAppearance() {
        val c = ctx
        body.addView(c.sectionTitle(c.getString(R.string.lang_title)))
        for ((tag, titleRes) in LANGS) {
            val row = RadioRow(c, c.getString(titleRes), "") { setLang(tag) }
            langRows[tag] = row
            body.addView(row.view, lp(MATCH, WRAP))
        }
        refreshLang()

        body.addView(c.sectionTitle(c.getString(R.string.theme_title)))
        for ((mode, titleRes) in THEMES) {
            val row = RadioRow(c, c.getString(titleRes), "") { setTheme(mode) }
            themeRows[mode] = row
            body.addView(row.view, lp(MATCH, WRAP))
        }
        refreshTheme()
    }

    private fun setLang(tag: String) {
        if (AppLocale.get(ctx) == tag) return
        AppLocale.set(ctx, tag)
        refreshLang()
        if (AppLocale.needsRecreate) host.recreate()      // на 33+ activity пересоздаёт система
    }

    private fun refreshLang() {
        val cur = AppLocale.get(ctx)
        for ((tag, row) in langRows) row.setSelected(cur == tag)
    }

    private fun setTheme(mode: String) {
        if (AppTheme.get(ctx) == mode) return
        AppTheme.set(ctx, mode)
        refreshTheme()
        host.recreate()      // тема и цвета читаются при создании activity
    }

    private fun refreshTheme() {
        val cur = AppTheme.get(ctx)
        for ((mode, row) in themeRows) row.setSelected(cur == mode)
    }

    // --- видео ---

    private fun buildVideo() {
        val c = ctx
        val desktop = BridgeMode.effective(aa.bridgeMode, Build.VERSION.SDK_INT) == BridgeMode.DESKTOP
        if (!desktop) {
            body.addView(c.sectionTitle(c.getString(R.string.set_mode)))
            val seg = Segmented(c, listOf(c.getString(R.string.set_transcode_title), c.getString(R.string.set_direct_title)), 15f) { setTranscode(it == 0) }
            transcodeSeg = seg
            body.addView(seg.view, lp(MATCH, WRAP))
            body.addView(modeDescription(), lp(MATCH, WRAP).margins(c, 8, 4, 8, 0))
        }

        body.addView(c.sectionTitle(c.getString(R.string.set_video_range_title)))
        val rangeSeg = Segmented(c, listOf(
            c.getString(R.string.set_video_range_auto),
            c.getString(R.string.set_video_range_limited),
            c.getString(R.string.set_video_range_full),
        ), 15f) { setVideoRangeMode(VideoRangeMode.entries[it]) }
        videoRangeSeg = rangeSeg
        body.addView(rangeSeg.view, lp(MATCH, WRAP))
        note(c.getString(R.string.set_video_range_note))
        refreshVideoRange()

        body.addView(c.sectionTitle(c.getString(R.string.set_resolution)))
        customResNote = note("").apply { visibility = View.GONE }
        body.addView(resolutionField(), lp(MATCH, WRAP))
        note(c.getString(R.string.set_apply_next))

        // h1453: «Свой лаунчер» берёт dpi рабочего стола сам, масштаб AA там ни на что не влияет
        if (!desktop) {
            body.addView(c.sectionTitle(c.getString(R.string.set_aa_density)))
            body.addView(densityCard(), lp(MATCH, WRAP))
            note(c.getString(R.string.set_aa_density_note))
        }

        if (desktop) {
            body.addView(c.sectionTitle(c.getString(R.string.set_desktop_fps_title)))
            val dFps = FpsSetting.values().filter { it != FpsSetting.FPS60 }
            val dSeg = Segmented(c, dFps.map { c.getString(it.titleRes) }, 15f) { setDesktopFps(dFps[it]) }
            desktopFpsSeg = dSeg
            body.addView(dSeg.view, lp(MATCH, WRAP))
            desktopFpsNote = note("")
            note(c.getString(R.string.set_desktop_fps_note))
            refreshDesktopFps()
        } else {
            body.addView(c.sectionTitle(c.getString(R.string.set_fps)))
            val fps = FpsSetting.values().filter { it != FpsSetting.FPS60 }
            val fSeg = Segmented(c, fps.map { c.getString(it.titleRes) }, 15f) { setFps(fps[it]) }
            fpsSeg = fSeg
            body.addView(fSeg.view, lp(MATCH, WRAP))
            fpsNote = note("")
            note(c.getString(R.string.set_fps_note))
        }

        setTranscode(aa.transcode, save = false)
        refreshFps()
    }

    private fun setTranscode(on: Boolean, save: Boolean = true) {
        if (save) aa.transcode = on
        transcodeSeg?.setSelected(if (on) 0 else 1)
        transcodeDesc?.visibility = if (on) View.VISIBLE else View.INVISIBLE
        directDesc?.visibility = if (on) View.INVISIBLE else View.VISIBLE
        refreshVideoMode()
        refreshFps()
    }

    /**
     * Описание режима под переключателем: суть серым, плюс цветом ok, минус цветом warn. Оба блока лежат друг на друге,
     * невидимый INVISIBLE: высота всегда по большему, ниже ничего не прыгает при переключении.
     */
    private fun modeDescription(): View {
        val c = ctx
        fun block(desc: Int, plus: Int, minus: Int) = c.vbox(4).apply {
            for ((res, color) in listOf(desc to R.color.on2, plus to R.color.ok, minus to R.color.warn)) {
                addView(c.text(c.getString(res), 13f, 400, c.clr(color)).apply { setLineSpacing(0f, 1.4f) }, lp(MATCH, WRAP))
            }
        }
        val t = block(R.string.set_transcode_desc, R.string.set_transcode_plus, R.string.set_transcode_minus)
        val d = block(R.string.set_direct_desc, R.string.set_direct_plus, R.string.set_direct_minus)
        transcodeDesc = t
        directDesc = d
        return FrameLayout(c).apply {
            addView(t, FrameLayout.LayoutParams(MATCH, WRAP))
            addView(d, FrameLayout.LayoutParams(MATCH, WRAP))
        }
    }

    private fun setVideoMode(m: VideoMode) {
        if (blocked(m)) return      // кроп: перекодирование или SPS-кроп (h529)
        aa.videoMode = m
        refreshVideoMode()
    }

    /** Режим недоступен без перекодирования: в passthrough он схлопнулся бы в 1280×720 (кроп с масштабом SPS-кропом не сделать). */
    private fun blocked(m: VideoMode): Boolean = m != VideoMode.R720 && m.effective(aa.transcode) == VideoMode.R720

    /** Строка списка, которой показывается режим: WIDE_836 отдельно не показывается, это WIDE_976 в passthrough. */
    private fun rowOf(m: VideoMode): VideoMode = if (m == VideoMode.WIDE_836) VideoMode.WIDE_976 else m

    /** Разрешение строки: в passthrough WIDE_976 показывает 1920×836; недоступная строка - своё, а не 1280×720. */
    private fun rowLabel(m: VideoMode): String = (if (blocked(m)) m else m.effective(aa.transcode)).outLabel

    private fun ratioOf(m: VideoMode): String = when (m) {
        VideoMode.R800 -> "5:3"
        VideoMode.R1024 -> "17:10"
        VideoMode.R720, VideoMode.R1080 -> "16:9"
        VideoMode.WIDE, VideoMode.WIDE_MID, VideoMode.WIDE_HD -> "8:3"
        VideoMode.WIDE_640 -> "3:1"
        VideoMode.WIDE_2_1 -> "2:1"
        VideoMode.WIDE_976, VideoMode.WIDE_836 -> ctx.getString(R.string.set_res_ratio_wide_976)
        VideoMode.PORTRAIT_960 -> "3:4"
        VideoMode.PORTRAIT_1152 -> "5:6"
    }

    /**
     * Машины из «Мой автомобиль» с этим режимом: «Honda CR-V…, Vezel… · Volkswagen Bora…, Golf…» (бренд - первое слово названия).
     * Режим по умолчанию (1280×720) стоит у всех машин без особого экрана, их не перечисляем. null = машин нет.
     */
    private fun carsFor(m: VideoMode): String? {
        if (m == VideoMode.DEFAULT) return null
        val names = CarPreset.values().filter { it.settings.videoMode == m }.map { shortCarName(ctx.getString(it.titleRes)) }
        if (names.isEmpty()) return null
        return names.distinct().joinToString(", ")
    }

    /** Марка и модель без годов, поколений, рестайлов и двигателя: «Honda CR-V, 6 поколение, дорестайл» -> «Honda CR-V». */
    private fun shortCarName(title: String): String =
        title.substringBefore(',').substringBefore('(')
            .split(' ').filter { it.isNotEmpty() && !CAR_NAME_NOISE.matches(it) }
            .joinToString(" ")
            .replaceFirst("Volkswagen ", "VW ")

    /** Подпись режима: машины, для которых он задан, иначе короткое описание. */
    private fun subOf(m: VideoMode): String = carsFor(m) ?: ctx.getString(m.subRes)

    /** Поле «Разрешение видео»: текущее разрешение, пропорция, машины; по нажатию - выпадающий список под полем. */
    private fun resolutionField(): View {
        val c = ctx
        val value = c.text("", 20f, 600)
        val ratio = c.text("", 12f, 600, c.clr(R.color.on2)).apply {
            background = c.shape(0, 8, c.clr(R.color.line), 1)
            pad(c, 6, 2, 6, 2)
        }
        val sub = c.text("", 14f, 400, c.clr(R.color.on2)).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val chevron = c.icon(R.drawable.ic_chevron, 20, c.clr(R.color.on2))
        resValue = value
        resRatio = ratio
        resSub = sub
        resChevron = chevron
        val field = c.hbox(12).apply {
            minimumHeight = c.dp(76)
            pad(c, 16, 12, 14, 12)
            isClickable = true
            isFocusable = true
            contentDescription = c.getString(R.string.set_res_pick)
            addView(c.vbox(4).apply {
                addView(c.hbox(8).apply {
                    addView(value)
                    addView(ratio)
                }, lp(WRAP, WRAP))
                addView(sub, lp(MATCH, WRAP))
            }, lp(0, WRAP, 1f))
            addView(chevron)
            setOnClickListener { showResPopup() }
        }
        resField = field
        setResFieldOpen(false)
        return field
    }

    /** Открытый список: рамка pri и шеврон вверх. */
    private fun setResFieldOpen(open: Boolean) = setFieldOpen(resField, resChevron, open)

    private fun setFieldOpen(field: View?, chevron: View?, open: Boolean) {
        val c = ctx
        field?.background = c.rippleBg(c.shape(c.clr(R.color.surf), 20, if (open) c.clr(R.color.pri) else 0, 1.5f), 20)
        chevron?.rotation = c.chevronRotation(open)
    }

    /** Выпадающий список разрешений под полем, шириной поля; не влезает по высоте - прокрутка. */
    private fun showResPopup() {
        val anchor = resField ?: return
        if (resPopup != null) return
        val c = ctx
        val selected = rowOf(aa.videoMode.effective(aa.transcode))
        val list = c.vbox().apply { pad(c, 0, 4, 0, 8) }
        for ((titleRes, modes) in listOf(
            R.string.set_res_group_standard to RES_STANDARD, R.string.set_res_group_wide to RES_WIDE, R.string.set_res_group_portrait to RES_PORTRAIT,
        )) {
            list.addView(c.text(c.getString(titleRes).uppercase(), 12f, 600, c.clr(R.color.acc)).apply {
                letterSpacing = 0.06f
                pad(c, 16, 12, 16, 6)
            }, lp(MATCH, WRAP))
            for (m in modes) list.addView(resRow(m, m == selected), lp(MATCH, WRAP).margins(c, 6, 0, 6, 0))
        }
        resPopup = openDropdown(anchor, resChevron, list) { resPopup = null }
    }

    /**
     * Выпадающий список под полем шириной поля: рамка pri и шеврон вверх, пока открыт; не влезает по высоте - прокрутка.
     * Общее для «Разрешения видео», «Частоты музыки» и «Марки автомобиля».
     */
    private fun openDropdown(anchor: View, chevron: View?, list: View, onClosed: () -> Unit): PopupWindow {
        val c = ctx
        val content = c.vbox().apply {
            background = c.shape(c.clr(R.color.surf2), 16)
            clipToOutline = true
            addView(ScrollView(c).apply { addView(list) }, lp(MATCH, 0, 1f))
        }
        // высота: весь список или место под полем (не меньше 280 dp: тогда PopupWindow сам прокрутит экран к полю)
        content.measure(View.MeasureSpec.makeMeasureSpec(anchor.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        val frame = Rect()
        anchor.getWindowVisibleDisplayFrame(frame)
        val gap = c.dp(6)
        val below = frame.bottom - (loc[1] + anchor.height) - gap - c.dp(8)
        val height = minOf(content.measuredHeight, maxOf(below, c.dp(280)))
        val pw = PopupWindow(content, anchor.width, height, true).apply {
            setBackgroundDrawable(c.shape(c.clr(R.color.surf2), 16))
            elevation = c.dp(8).toFloat()
            isOutsideTouchable = true
            setOnDismissListener {
                onClosed()
                setFieldOpen(anchor, chevron, false)
            }
        }
        setFieldOpen(anchor, chevron, true)
        pw.showAsDropDown(anchor, 0, gap)
        return pw
    }

    /** Строка списка: разрешение и пропорция слева, машины или описание справа; недоступная в режиме - затемнена и не нажимается. */
    private fun resRow(m: VideoMode, selected: Boolean): View {
        val c = ctx
        val blocked = blocked(m)
        val fg = c.clr(if (selected) R.color.onpric else R.color.on)
        val fg2 = c.clr(if (selected) R.color.onpric else R.color.on2)
        return c.hbox(12).apply {
            minimumHeight = c.dp(56)
            pad(c, 10, 8, 10, 8)
            background = c.rippleBg(if (selected) c.shape(c.clr(R.color.pric), 12) else null, 12)
            alpha = if (blocked) 0.45f else 1f
            isClickable = true
            // силуэт экрана в пропорции режима, под ним пропорция цифрой
            val label = rowLabel(m)
            val (w, h) = label.split('×').map { it.trim().toIntOrNull() ?: 1 }.let { it[0] to it.getOrElse(1) { 1 } }
            addView(c.vbox(3).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                addView(View(c).apply { background = c.shape(0, 3, fg2, 1.5f) },
                    LinearLayout.LayoutParams(c.dp(36), c.dp(36f * h / w)))
                addView(c.text(ratioOf(m), 10f, 400, fg2).apply { gravity = Gravity.CENTER_HORIZONTAL }, lp(MATCH, WRAP))
            }, LinearLayout.LayoutParams(c.dp(40), WRAP).apply { gravity = Gravity.CENTER_VERTICAL })
            addView(c.vbox(2).apply {
                addView(c.text(label, 16f, 600, fg))
                addView(c.text(if (blocked) c.getString(R.string.set_needs_transcode) else subOf(m), 13f, 400, fg2).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
            }, lp(0, WRAP, 1f))
            if (selected) addView(c.icon(R.drawable.ic_check, 20, fg))
            setOnClickListener {
                if (blocked) return@setOnClickListener
                resPopup?.dismiss()
                setVideoMode(m)
            }
        }
    }

    /** Поле показывает режим, который реально применится (без перекодирования недоступный - 1280×720, в prefs выбор остаётся). */
    private fun refreshVideoMode() {
        val shown = aa.videoMode.effective(aa.transcode)
        val row = rowOf(shown)
        // своё разрешение из раздела для разработчиков перекрывает выбор (без перекодирования оно само уходит в R720)
        val custom = aa.videoGeometry.effective(aa.transcode) as? CustomVideoMode
        customResNote?.apply {
            visibility = if (custom != null) View.VISIBLE else View.GONE
            if (custom != null) text = ctx.getString(R.string.set_custom_res_active, custom.outLabel, ctx.getString(R.string.dev_title))
        }
        resValue?.text = shown.outLabel
        resRatio?.text = ratioOf(row)
        resSub?.text = subOf(row)
        resField?.alpha = if (custom != null) 0.6f else 1f
        refreshDensity()      // «авто» зависит от режима
    }

    /** «Авто  −  значение  +»: 11 вариантов (авто и 100..280 через 20) не влезают в Segmented, поэтому степпер. */
    private fun densityCard(): View {
        val c = ctx
        fun stepButton(label: String, desc: String, up: Boolean) = c.text(label, 24f, 500, c.clr(R.color.acc)).apply {
            gravity = Gravity.CENTER
            contentDescription = desc
            background = c.rippleBg(c.shape(c.clr(R.color.pric), 24), 24)
            isClickable = true
            setOnClickListener { setDensity(AaDensity.step(aa.aaDensity, autoDensity(), up)) }
        }
        val minus = stepButton("−", c.getString(R.string.set_aa_density_smaller), false)
        val plus = stepButton("+", c.getString(R.string.set_aa_density_larger), true)
        val value = c.text("", 17f, 600).apply { gravity = Gravity.CENTER }
        val sub = c.text("", 13f, 400, c.clr(R.color.on2)).apply { gravity = Gravity.CENTER }
        val auto = c.text(c.getString(R.string.set_aa_density_reset), 15f, 600).apply {
            gravity = Gravity.CENTER
            pad(c, 14, 0, 14, 0)
            isClickable = true
            setOnClickListener { setDensity(AaDensity.AUTO) }
        }
        densityMinus = minus
        densityPlus = plus
        densityValue = value
        densitySub = sub
        densityAuto = auto
        val row = c.hbox(10).apply {
            background = c.shape(c.clr(R.color.surf), 20)
            pad(c, 12, 10, 12, 10)
            addView(auto, c.lpDp(WRAP, 44))
            // «− значение +» - числовая ось, физически слева направо и в RTL
            addView(c.hbox(10).apply {
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                addView(minus, c.lpDp(c.dp(48), 48))
                addView(c.vbox(2).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    addView(value, lp(MATCH, WRAP))
                    addView(sub, lp(MATCH, WRAP))
                }, lp(0, WRAP, 1f))
                addView(plus, c.lpDp(c.dp(48), 48))
            }, lp(0, WRAP, 1f))
        }
        refreshDensity()
        return row
    }

    /** density режима, который реально применится (с учётом passthrough). */
    private fun autoDensity(): Int = aa.videoGeometry.effective(aa.transcode).density

    private fun setDensity(v: Int) {
        aa.aaDensity = v
        refreshDensity()
    }

    private fun refreshDensity() {
        val value = densityValue ?: return
        val c = ctx
        val cur = aa.aaDensity
        val auto = autoDensity()
        val isAuto = cur == AaDensity.AUTO
        value.text = if (isAuto) c.getString(R.string.set_aa_density_auto, auto) else c.getString(R.string.set_aa_density_manual, cur)
        densitySub?.text = if (isAuto) c.getString(R.string.set_aa_density_auto_sub) else c.getString(R.string.set_aa_density_manual_sub, auto)
        for ((b, up) in listOf(densityMinus to false, densityPlus to true)) {
            val can = AaDensity.step(cur, auto, up) != cur
            b?.isEnabled = can
            b?.alpha = if (can) 1f else 0.35f
        }
        densityAuto?.apply {
            background = c.rippleBg(if (isAuto) c.shape(c.clr(R.color.pric), 22) else c.shape(0, 22, c.clr(R.color.line), 1.5f), 22)
            setTextColor(c.clr(if (isAuto) R.color.onpric else R.color.on))
            text = if (isAuto) "✓ ${c.getString(R.string.set_aa_density_reset)}" else c.getString(R.string.set_aa_density_reset)
        }
    }

    private fun setFps(f: FpsSetting) {
        aa.fpsSetting = f
        refreshFps()
    }

    private fun setDesktopFps(f: FpsSetting) {
        DexPrefs(ctx).desktopFps = f
        refreshDesktopFps()
    }

    private fun setVideoRangeMode(mode: VideoRangeMode) {
        DexPrefs(ctx).videoRangeMode = mode
        refreshVideoRange()
    }

    private fun refreshVideoRange() {
        videoRangeSeg?.setSelected(DexPrefs(ctx).videoRangeMode.ordinal)
    }

    private fun refreshDesktopFps() {
        val cur = DexPrefs(ctx).desktopFps
        val options = FpsSetting.values().filter { it != FpsSetting.FPS60 }
        desktopFpsSeg?.setSelected(options.indexOf(cur).coerceAtLeast(0))
        desktopFpsNote?.text = ctx.getString(cur.subRes)
    }

    /** В прямом пробросе частоту задаёт AA: переключатель затемнён и не нажимается, выбор в prefs остаётся. */
    private fun refreshFps() {
        val direct = !aa.transcode
        fpsSeg?.setSelected(FpsSetting.values().filter { it != FpsSetting.FPS60 }.indexOf(aa.fpsSetting).coerceAtLeast(0))
        fpsSeg?.setEnabled(!direct)
        fpsNote?.text = ctx.getString(if (direct) R.string.set_fps_direct else aa.fpsSetting.subRes)
    }

    // --- звук и микрофон ---

    private fun buildSound() {
        val c = ctx
        body.addView(c.sectionTitle(c.getString(R.string.set_sound)))
        usbAudioRow = ToggleRow(c, c.getString(R.string.set_usb_audio_title), c.getString(R.string.set_usb_audio_sub), aa.usbAudio) {
            aa.usbAudio = it
            refreshEqEntry()
            refreshUsbAudio()
        }
        body.addView(usbAudioRow!!.view)
        refreshUsbAudio()
        body.addView(eqEntry(), lp(MATCH, WRAP).margins(c, 0, 6, 0, 0))

        body.addView(c.sectionTitle(c.getString(R.string.set_nav_prompts)))
        for (m in NavChannel.values()) {
            val row = RadioRow(c, c.getString(m.titleRes), c.getString(m.subRes)) { setNavChannel(m) }
            navChannelRows[m] = row
            body.addView(row.view, lp(MATCH, WRAP))
        }
        refreshNavChannel()

        body.addView(c.sectionTitle(c.getString(R.string.set_music_rate)))
        body.addView(musicRateField().view, lp(MATCH, WRAP))
        note(c.getString(R.string.set_music_rate_note))
        refreshMusicRate()

        body.addView(c.sectionTitle(c.getString(R.string.set_mic)))
        for ((m, titleRes, subRes) in MICS) {
            val row = RadioRow(c, c.getString(titleRes), c.getString(subRes)) { setMic(m) }
            micRows[m] = row
            body.addView(row.view, lp(MATCH, WRAP))
        }
        micNote = note("", R.color.warn)
        refreshMic()

        callsRow = ToggleRow(c, c.getString(R.string.set_calls_title), c.getString(R.string.set_calls_sub), aa.callsToHu) { onCallsToggle(it) }
        body.addView(callsRow!!.view, lp(MATCH, WRAP).margins(c, 0, 12, 0, 0))
    }

    private var usbAudioRow: ToggleRow? = null

    /**
     * ADR 0025: один переключатель на оба режима. На рабочем столе захват звука даёт только активация с ним включённым -
     * если активировали при выключенном (или в бете 7, где звук был только по Bluetooth), подсказываем повторить.
     */
    private fun refreshUsbAudio() {
        val row = usbAudioRow ?: return
        val desktop = BridgeMode.effective(aa.bridgeMode, Build.VERSION.SDK_INT) == BridgeMode.DESKTOP
        row.setChecked(aa.usbAudio)
        val reactivate = desktop && aa.usbAudio && DelegatedDesktopAccess.isReady(ctx) && !DesktopAudioAccess.hasPermission(ctx)
        row.subView?.text = ctx.getString(if (reactivate) R.string.set_usb_audio_desktop else R.string.set_usb_audio_sub)
    }

    /** Включение просит READ_PHONE_STATE (API 31+); результат - в onPermissionResult. */
    private fun onCallsToggle(on: Boolean) {
        aa.callsToHu = on
        if (!on || callsPermissionGranted()) return
        callsAwaitingPermission = true
        host.requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), REQ_PHONE_STATE)
    }

    private fun callsPermissionGranted() =
        Build.VERSION.SDK_INT < CallStateSource.PERMISSION_SDK ||
            ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    /** Отказ в «Телефон»: флажок возвращаем в выкл. */
    private fun onCallsPermissionResult() {
        if (!callsAwaitingPermission) return
        callsAwaitingPermission = false
        if (callsPermissionGranted()) return
        AppLog.i("звонки: READ_PHONE_STATE отказано, флажок «Сообщать ГУ о звонках» выключен")
        aa.callsToHu = false
        callsRow?.setChecked(false)
    }

    /** Строка «Эквалайзер · пресет ›» под «Звук по USB»: открывает экран EQ; без звука по USB затемнена. */
    private fun eqEntry(): View {
        val c = ctx
        val sub = c.text("", 14f, 400, c.clr(R.color.on2))
        eqEntrySub = sub
        return c.hbox(12).apply {
            minimumHeight = c.dp(72)
            pad(c, 16, 12, 12, 12)
            background = c.rippleBg(c.shape(c.clr(R.color.surf), 20), 20)
            isClickable = true
            setOnClickListener { host.showSettingsSection(SettingsSection.EQ) }
            addView(c.vbox(2).apply {
                addView(c.text(c.getString(R.string.eq_title), 17f, 500))
                addView(sub)
            }, lp(0, WRAP, 1f))
            addView(c.icon(R.drawable.ic_chevron, 20, c.clr(R.color.on2)))
            eqEntryRow = this
        }.also { refreshEqEntry() }
    }

    private fun refreshEqEntry() {
        val sub = eqEntrySub ?: return
        val usb = aa.usbAudio
        sub.text = if (usb) ctx.eqPresetName(aa.eqPreset) else ctx.getString(R.string.eq_sum_usb_only)
        eqEntryRow?.alpha = if (usb) 1f else 0.45f
    }

    private fun setMusicRate(r: MusicRate) {
        aa.musicRate = r
        refreshMusicRate()
    }

    private fun refreshMusicRate() {
        musicPick?.value?.text = ctx.getString(aa.musicRate.titleRes)
    }

    /**
     * Поле-выпадашка: значение и шеврон, по нажатию список под полем шириной поля (выбранная строка отмечена, как у
     * разрешения видео). Общее для «Частоты музыки» и «Марки автомобиля».
     */
    private inner class PickField(
        desc: String,
        private val labels: () -> List<String>,
        private val selected: () -> Int,
        private val onPick: (Int) -> Unit,
    ) {
        private val c = ctx
        val value = c.text("", 17f, 500)
        private val chevron = c.icon(R.drawable.ic_chevron, 20, c.clr(R.color.on2))
        private var popup: PopupWindow? = null
        val view: LinearLayout = c.hbox(12).apply {
            minimumHeight = c.dp(60)
            pad(c, 16, 12, 14, 12)
            isClickable = true
            isFocusable = true
            contentDescription = desc
            addView(value, lp(0, WRAP, 1f))
            addView(chevron)
            setOnClickListener { show() }
        }

        init {
            setFieldOpen(view, chevron, false)
        }

        fun dismiss() {
            popup?.dismiss()
        }

        private fun show() {
            if (popup != null) return
            val list = c.vbox().apply { pad(c, 6, 6, 6, 6) }
            val sel = selected()
            for ((i, label) in labels().withIndex()) {
                val on = i == sel
                val fg = c.clr(if (on) R.color.onpric else R.color.on)
                list.addView(c.hbox(12).apply {
                    minimumHeight = c.dp(56)
                    pad(c, 10, 8, 10, 8)
                    background = c.rippleBg(if (on) c.shape(c.clr(R.color.pric), 12) else null, 12)
                    isClickable = true
                    addView(c.text(label, 16f, 600, fg), lp(0, WRAP, 1f))
                    if (on) addView(c.icon(R.drawable.ic_check, 20, fg))
                    setOnClickListener {
                        popup?.dismiss()
                        onPick(i)
                    }
                }, lp(MATCH, WRAP))
            }
            popup = openDropdown(view, chevron, list) { popup = null }
        }
    }

    /** Поле «Частота музыки». */
    private fun musicRateField(): PickField {
        val rates = MusicRate.values()
        return PickField(ctx.getString(R.string.set_music_rate), { rates.map { ctx.getString(it.titleRes) } }, { rates.indexOf(aa.musicRate) }) {
            setMusicRate(rates[it])
        }.also { musicPick = it }
    }

    private fun setNavChannel(m: NavChannel) {
        aa.navChannel = m
        refreshNavChannel()
    }

    private fun refreshNavChannel() {
        for ((m, row) in navChannelRows) row.setSelected(aa.navChannel == m)
    }

    private fun setMic(m: MicMode) {
        aa.micMode = m
        if (m != MicMode.CAR && ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            host.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 2)
        }
        refreshMic()
    }

    private fun refreshMic() {
        val note = micNote ?: return
        for ((m, row) in micRows) row.setSelected(aa.micMode == m)
        val missing = ctx.micMissing(aa)
        note.text = if (missing) ctx.getString(R.string.mic_no_permission) else ""
        note.visibility = if (missing) View.VISIBLE else View.GONE
    }

    // --- эквалайзер ---

    private fun buildEq() {
        val c = ctx
        eqUsbNote = note(c.getString(R.string.eq_usb_only), R.color.warn)
        body.addView(c.sectionTitle(c.getString(R.string.eq_presets)))
        // каждая кнопка отдельная пилюля, по две в ряд
        val grid = c.vbox(8)
        for (row in EQ_PRESETS.chunked(2)) {
            val line = c.hbox(8)
            for ((p, titleRes) in row) {
                val b = c.text(c.getString(titleRes), 15f, 600).apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    pad(c, 8, 0, 8, 0)
                    isClickable = true
                    setOnClickListener { pickEqPreset(p) }
                }
                eqPresetBtns.add(b to p)
                line.addView(b, lp(0, c.dp(48), 1f))
            }
            grid.addView(line, lp(MATCH, WRAP))
        }
        body.addView(grid, lp(MATCH, WRAP))

        body.addView(c.sectionTitle(c.getString(R.string.eq_bands)))
        val bands = c.card().apply { pad(c, 0, 6, 0, 6) }
        for ((i, f) in EQ_FREQS.withIndex()) {
            val (row, bar, value) = eqSliderRow(freqLabel(f), EQ_BAND_MIN, EQ_BAND_MAX) { setEqBand(i, it) }
            eqBars.add(bar)
            eqValues.add(value)
            bands.addView(row)
        }
        body.addView(bands, lp(MATCH, WRAP))

        body.addView(c.sectionTitle(c.getString(R.string.eq_preamp)))
        val pre = c.card().apply { pad(c, 0, 6, 0, 6) }
        val (preRow, preBar, preValue) = eqSliderRow("", EQ_PREAMP_MIN, EQ_PREAMP_MAX) { setEqPreamp(it) }
        eqPreBar = preBar
        eqPreValue = preValue
        pre.addView(preRow)
        body.addView(pre, lp(MATCH, WRAP))

        body.addView(c.tonalButton(c.getString(R.string.eq_reset)).apply { setOnClickListener { pickEqPreset(EqPreset.FLAT) } },
            c.lpDp(MATCH, 52).margins(c, 0, 12, 0, 0))
        note(c.getString(R.string.eq_note))
        refreshEq()
    }

    /** Строка «подпись | слайдер | значение в дБ»; onChange только от пальца. */
    private fun eqSliderRow(label: String, min: Int, max: Int, onChange: (Int) -> Unit): Triple<View, SeekBar, TextView> {
        val c = ctx
        val value = c.text("", 14f, 500, c.clr(R.color.on2)).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        val bar = SeekBar(c).apply {
            this.max = max - min
            progressTintList = ColorStateList.valueOf(c.clr(R.color.acc))
            thumbTintList = ColorStateList.valueOf(c.clr(R.color.acc))
            progressBackgroundTintList = ColorStateList.valueOf(c.clr(R.color.line))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) onChange(progress + min)
                }

                override fun onStartTrackingTouch(sb: SeekBar) {}

                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }
        val row = c.hbox(4).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR      // частоты и ползунок физически слева направо
            pad(c, 16, 0, 16, 0)
            if (label.isNotEmpty()) addView(c.text(label, 14f, 500).apply { maxLines = 1 }, c.lpDp(c.dp(64), 44))
            addView(bar, c.lpDp(0, 44, 1f))
            addView(value, c.lpDp(c.dp(64), 44))
        }
        return Triple(row, bar, value)
    }

    private fun freqLabel(f: Int): String {
        if (f < 1000) return ctx.getString(R.string.eq_hz, f.toString())
        val loc = Locale.Builder().setLocale(ctx.resources.configuration.locales[0]).setUnicodeLocaleKeyword("nu", "latn").build()
        val nf = NumberFormat.getInstance(loc).apply { maximumFractionDigits = 1 }
        return ctx.getString(R.string.eq_khz, nf.format(f / 1000.0))
    }

    /** Знак и число в изоляции LTR (U+2066..U+2069): в RTL строке знак не уезжает на другую сторону числа. */
    private fun dbLabel(v: Int): String =
        ctx.getString(R.string.eq_db, "\u2066" + (if (v > 0) "+$v" else if (v < 0) "−${-v}" else "0") + "\u2069")

    /** Любое движение слайдера = «Свой»; его значения запоминаются отдельно. */
    private fun applyCustomEq(s: EqSettings) {
        aa.eq = s
        aa.eqCustom = s
        aa.eqPreset = EqPreset.CUSTOM
        refreshEq()
    }

    private fun setEqBand(i: Int, v: Int) {
        val cur = aa.eq
        applyCustomEq(cur.copy(bands = cur.bands.toMutableList().also { it[i] = v }))
    }

    private fun setEqPreamp(v: Int) = applyCustomEq(aa.eq.copy(preamp = v))

    private fun pickEqPreset(p: EqPreset) {
        aa.eq = p.settings ?: aa.eqCustom
        aa.eqPreset = p
        refreshEq()
    }

    private fun refreshEq() {
        val usbNote = eqUsbNote ?: return
        val s = aa.eq
        for ((i, bar) in eqBars.withIndex()) {
            val v = s.bands[i]
            if (bar.progress != v - EQ_BAND_MIN) bar.progress = v - EQ_BAND_MIN
            eqValues[i].text = dbLabel(v)
        }
        eqPreBar?.let { if (it.progress != s.preamp - EQ_PREAMP_MIN) it.progress = s.preamp - EQ_PREAMP_MIN }
        eqPreValue?.text = dbLabel(s.preamp)
        val preset = aa.eqPreset
        val c = ctx
        for ((b, p) in eqPresetBtns) {
            val on = p == preset
            b.background = c.rippleBg(if (on) c.shape(c.clr(R.color.pric), 24) else c.shape(0, 24, c.clr(R.color.line), 1.5f), 24)
            b.setTextColor(c.clr(if (on) R.color.onpric else R.color.on))
            val title = c.eqPresetName(p)
            b.text = if (on) "✓ $title" else title
        }
        usbNote.visibility = if (aa.usbAudio) View.GONE else View.VISIBLE
    }

    // --- марка автомобиля (на экране «Режим», в режиме Android Auto) ---

    /** Заголовок, поле-выпадашка «Марка автомобиля» и короткая подпись под ним. */
    private fun carMakeBlock(): View {
        val c = ctx
        // «Без марки» (null) первой, остальные по алфавиту; сохраняется ключ марки (CAR_MAKES), не подпись
        val makes = listOf<String?>(null) + CAR_MAKES.sorted()
        val pick = PickField(c.getString(R.string.set_car_make), { makes.map { it ?: c.getString(R.string.set_car_make_default) } }, { makes.indexOf(aa.carMake) }) {
            aa.carMake = makes[it]
            refreshCarMake()
        }
        makePick = pick
        refreshCarMake()
        return c.vbox(6).apply {
            addView(c.sectionTitle(c.getString(R.string.set_car_make)))
            addView(pick.view, lp(MATCH, WRAP))
            addView(c.text(c.getString(R.string.set_car_make_sub), 13f, 400, c.clr(R.color.on2)), lp(WRAP, WRAP).margins(c, 8, 0, 8, 0))
        }
    }

    private fun refreshCarMake() {
        makePick?.value?.text = aa.carMake ?: ctx.getString(R.string.set_car_make_default)
    }

    // --- приложения для просмотра видео (на экране «Режим», в режиме Android Auto) ---

    /** Заголовок, предупреждение про стоянку, карточка приложений и подсказка «не отображается в АА». */
    private fun buildAppsBox(): LinearLayout {
        val c = ctx
        val box = c.vbox(16)
        box.addView(carMakeBlock())
        box.addView(c.sectionTitle(c.getString(R.string.apps_title)))
        box.addView(c.hbox(8).apply {
            addView(c.icon(R.drawable.ic_alert, 18, c.clr(R.color.warn)))
            addView(c.text(c.getString(R.string.apps_warn_banner), 14f, 400, c.clr(R.color.warn)).apply { lineHeight = c.dp(20) }, lp(0, WRAP, 1f))
        }, lp(MATCH, WRAP).margins(c, 4, 0, 4, 0))
        appsHost = c.card().also { box.addView(it, lp(MATCH, WRAP)) }
        box.addView(c.vbox(10).apply {
            addView(c.text(c.getString(R.string.apps_hint_title), 15f, 600))
            for ((i, res) in listOf(R.string.apps_hint_step1, R.string.apps_hint_step2).withIndex()) {
                addView(c.hbox(12).apply {
                    addView(FrameLayout(c).apply {
                        background = c.oval(c.clr(R.color.surf2))
                        addView(c.text("${i + 1}", 13f, 600, c.clr(R.color.acc)), FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
                    }, c.lpDp(c.dp(24), 24))
                    addView(c.text(c.getString(res), 14f, 400, c.clr(R.color.on2)), lp(0, WRAP, 1f))
                }, lp(MATCH, WRAP))
            }
        }, lp(MATCH, WRAP).margins(c, 4, 0, 4, 0))
        refreshApps()
        return box
    }

    /**
     * Строка списка: плитка с буквой, имя, описание (у каталожных, с требованием к Android; у чужих второй строки нет),
     * справа «Открыть» (установлено) или «Скачать».
     */
    private fun appRow(name: CharSequence, pkg: String, app: HuApp?, installed: Boolean): View {
        val c = ctx
        val unsupported = !installed && app != null && HuApps.status(c, app).unsupported
        val desc = app?.let { listOfNotNull(c.getString(it.descRes), it.reqRes?.let { r -> c.getString(r) }).joinToString(" · ") }
        return c.hbox(16).apply {
            minimumHeight = c.dp(72)
            pad(c, 20, 0, 12, 0)
            addView(FrameLayout(c).apply {
                background = c.shape(c.clr(R.color.surf2), 12)
                addView(c.text(name.take(1), 16f, 700, c.clr(R.color.acc)), FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
            }, c.lpDp(c.dp(40), 40))
            addView(c.vbox(2).apply {
                pad(c, 0, 12, 0, 12)
                addView(c.text(name, 16f, 500))
                if (desc != null) addView(c.text(desc, 13f, 400, c.clr(R.color.on2)).apply { lineHeight = c.dp(17) })
                if (unsupported) addView(c.text(c.getString(R.string.apps_unsupported), 13f, 400, c.clr(R.color.warn)))
            }, lp(0, WRAP, 1f))
            when {
                installed -> if (HuApps.launchIntent(c, pkg) != null) {
                    addView(c.containerButton(c.getString(R.string.apps_open), heightDp = 40, sp = 15f).apply {
                        setOnClickListener { HuApps.open(c, pkg) }
                    }, c.lpDp(WRAP, 40))
                }
                !unsupported && app != null -> addView(c.outlineButton(c.getString(R.string.apps_download), heightDp = 40, sp = 15f).apply {
                    setOnClickListener { HuApps.download(c, app) }
                }, c.lpDp(WRAP, 40))
            }
        }
    }

    /** Поиск по PackageManager: зовётся при каждом возврате на экран (после браузера и установщика). Сначала установленные, потом каталог. */
    private fun refreshApps() {
        val host = appsHost ?: return
        val c = ctx
        val pm = c.packageManager
        val sel = HuApps.detect(c)
        host.removeAllViews()
        val rows = ArrayList<View>()
        sel.installed.mapNotNull { pkg ->
            try {
                pkg to pm.getApplicationInfo(pkg, 0).loadLabel(pm)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        }.sortedBy { it.second.toString().lowercase() }
            .forEach { (pkg, label) -> rows.add(appRow(label, pkg, HuApps.CATALOG.firstOrNull { it.pkg == pkg }, true)) }
        sel.recommended.forEach { rows.add(appRow(it.name, it.pkg, it, false)) }
        for ((i, row) in rows.withIndex()) {
            if (i > 0) host.addView(c.divider().apply { layoutParams = lp(MATCH, c.dp(1)).margins(c, 76) })
            host.addView(row, lp(MATCH, WRAP))
        }
    }

    /** Один раз за установку: видео на ходу не блокируем, ответственность на водителе. */
    private fun maybeShowAppsWarning() {
        if (aa.appsWarningShown) return
        aa.appsWarningShown = true
        AlertDialog.Builder(ctx, R.style.Theme_Headswap_Dialog)
            .setTitle(R.string.apps_warn_title)
            .setMessage(R.string.apps_warn_text)
            .setPositiveButton(R.string.apps_warn_ok, null)
            .show()
    }

    // --- обновления ---

    /** Переключатель проверки + строка состояния с кнопкой «Проверить и обновить» / «Обновить сейчас» (как карточка автозапуска). */
    private fun updateCard(): View {
        val c = ctx
        val prefs = UpdatePrefs(c)
        val card = c.vbox().apply { background = c.shape(c.clr(R.color.surf), 20) }
        card.addView(
            ToggleRow(c, c.getString(R.string.upd_check_title), c.getString(R.string.upd_check_sub), prefs.enabled, 72, false, 17f, 14f) {
                prefs.enabled = it
                if (it) Updater.maybeCheck(c)
            }.view,
            lp(MATCH, WRAP),
        )
        card.addView(c.divider())
        val row = c.hbox(12).apply { pad(c, 16, 10, 12, 10); minimumHeight = c.dp(64) }
        val status = c.text("", 14f, 400, c.clr(R.color.on2))
        val button = c.text("", 15f, 600, c.clr(R.color.acc)).apply {
            gravity = Gravity.CENTER
            pad(c, 14, 0, 14, 0)
            background = c.rippleBg(null, 20)
            isClickable = true
            setOnClickListener { Updater.checkAndUpdate(host) }
        }
        updStatus = status
        updButton = button
        row.addView(status, lp(0, WRAP, 1f))
        row.addView(button, c.lpDp(WRAP, 44))
        card.addView(row, lp(MATCH, WRAP))
        refreshUpdate()
        return card
    }

    private fun refreshUpdate() {
        val status = updStatus ?: return
        val button = updButton ?: return
        val c = ctx
        val (text, color) = c.updateStatus()
        if (status.text.toString() != text) status.text = text
        status.setTextColor(c.clr(color))
        val label = c.getString(if (Updater.available(c) != null) R.string.upd_btn_update_now else R.string.upd_btn_check)
        if (button.text.toString() != label) button.text = label
        button.visibility = if (Updater.step != Updater.Step.IDLE) View.GONE else View.VISIBLE
    }
}
