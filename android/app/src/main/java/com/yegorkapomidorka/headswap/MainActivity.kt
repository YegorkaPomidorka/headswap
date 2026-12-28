package com.yegorkapomidorka.headswap

import android.app.Activity
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.Toast
import com.yegorkapomidorka.headswap.diag.DiagRunner
import com.yegorkapomidorka.headswap.aa.AaCreds
import com.yegorkapomidorka.headswap.aa.AaPrefs
import com.yegorkapomidorka.headswap.aa.AaProbe
import com.yegorkapomidorka.headswap.aa.BridgeMode
import com.yegorkapomidorka.headswap.dex.DexPrefs
import com.yegorkapomidorka.headswap.dex.PhoneActivation
import com.yegorkapomidorka.headswap.link.car.CarAutoStart
import com.yegorkapomidorka.headswap.link.car.CarPairing
import com.yegorkapomidorka.headswap.link.diag.NetProbe
import com.yegorkapomidorka.headswap.ui.Actions
import com.yegorkapomidorka.headswap.ui.AboutScreen
import com.yegorkapomidorka.headswap.ui.DevScreen
import com.yegorkapomidorka.headswap.ui.DiagScreen
import com.yegorkapomidorka.headswap.ui.FaqScreen
import com.yegorkapomidorka.headswap.ui.HomeScreen
import com.yegorkapomidorka.headswap.ui.KnownScreen
import com.yegorkapomidorka.headswap.ui.OnboardingScreen
import com.yegorkapomidorka.headswap.ui.Screen
import com.yegorkapomidorka.headswap.ui.SettingsScreen
import com.yegorkapomidorka.headswap.ui.SettingsSection
import com.yegorkapomidorka.headswap.ui.SettingsSectionScreen
import com.yegorkapomidorka.headswap.ui.StepId
import com.yegorkapomidorka.headswap.ui.UiPrefs
import com.yegorkapomidorka.headswap.ui.Upgrade30Notice
import com.yegorkapomidorka.headswap.ui.Upgrade40Notice
import com.yegorkapomidorka.headswap.ui.UpgradeNotice
import com.yegorkapomidorka.headswap.update.Updater

/**
 * Единственная activity: хранит стек экранов (главный, настройки, для разработчиков, онбординг) и принимает команды intent
 * (`--es cmd ...`). Вся работа с сервисами и USB - в ui.Actions, экраны - в пакете ui.
 */
class MainActivity : Activity() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppTheme.wrap(AppLocale.wrap(base)))
    }

    private lateinit var root: FrameLayout
    private val stack = ArrayList<Screen>()
    private val keys = ArrayList<String>()
    private var resumed = false
    private val handler = Handler(Looper.getMainLooper())

    private val refresh = object : Runnable {
        override fun run() {
            current()?.tick()
            handler.postDelayed(this, 500)
        }
    }

    private val permReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_PERMISSION) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            AppLog.i("результат requestPermission: granted=$granted")
            if (granted) Actions.startBridge(this@MainActivity)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (AppTheme.medium) setTheme(R.style.Theme_Headswap_Medium)
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        AaPrefs(this).migrateTo30()        // до экранов и первого подключения (то же в BridgeService.onCreate)
        root = FrameLayout(this)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        root.setOnApplyWindowInsetsListener { v, ins ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = ins.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
            }
            ins
        }
        setContentView(root)
        registerReceiver(permReceiver, IntentFilter(ACTION_PERMISSION), Context.RECEIVER_NOT_EXPORTED)
        AppLog.i("MainActivity.onCreate SDK=${Build.VERSION.SDK_INT} ${Build.MANUFACTURER} ${Build.MODEL}; старт activity: ${describeIntent(intent)}")

        restoreScreens(savedInstanceState)
        DiagRunner.backfillHu(this) { if (resumed) current()?.onShow() }
        val hadCmd = intent?.getStringExtra(EXTRA_CMD) != null
        val fromUsb = intent?.action == UsbManager.ACTION_USB_ACCESSORY_ATTACHED
        if (savedInstanceState == null && !hadCmd && !fromUsb) {
            val prefs = UiPrefs(this)
            // «Свой лаунчер» есть с Android 13: ниже окно про него не нужно, флаг ставим сразу
            if (!BridgeMode.desktopSupported(Build.VERSION.SDK_INT)) prefs.v40NoticeShown = true
            when (UpgradeNotice.onLaunch(prefs.onboardingDone, prefs.v30NoticeShown, prefs.a11yNoticeShown, prefs.v40NoticeShown)) {
                UpgradeNotice.Launch.ONBOARDING -> {
                    showOnboarding()
                    prefs.a11yNoticeShown = true         // новичок узнает всё из онбординга, окна ему не нужны
                    prefs.v30NoticeShown = true
                    prefs.v40NoticeShown = true
                }
                UpgradeNotice.Launch.NOTICE_30 -> {
                    prefs.v30NoticeShown = true          // одного показа достаточно, даже если смахнули
                    Upgrade30Notice.show(this)
                }
                UpgradeNotice.Launch.NOTICE -> {
                    prefs.a11yNoticeShown = true         // одного показа достаточно, даже если смахнули
                    UpgradeNotice.show(this)
                }
                UpgradeNotice.Launch.NOTICE_40 -> {
                    prefs.v40NoticeShown = true          // одного показа достаточно, даже если смахнули
                    Upgrade40Notice.show(this)
                }
                UpgradeNotice.Launch.NONE -> {}
            }
        }
        handleIntent(intent, "старт activity")
        if (savedInstanceState == null && !hadCmd) {
            Thread({ AaCreds.selfTest(this) }, "aa-selftest").start()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        AppLog.i("MainActivity.onNewIntent: новый intent: ${describeIntent(intent)}")
        handleIntent(intent, "новый intent")
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        current()?.onShow()
        handler.post(refresh)
        Updater.maybeCheck(this)
        applyHideFromRecents()
        PhoneActivation.maybeAutoReactivate(this)
        CarAutoStart.onOpen(this)
    }

    /** Карточка главного экрана в «Недавних» по настройке (issue #285); задача лаунчера на ГУ исключена манифестом. */
    fun applyHideFromRecents() {
        // тумблер на экране «Режим» в обоих режимах (Егор 30.11: для AA тоже актуально)
        val hide = DexPrefs(this).hideFromRecents
        getSystemService(ActivityManager::class.java).appTasks
            .firstOrNull { it.taskInfo?.taskId == taskId }
            ?.setExcludeFromRecents(hide)
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(refresh)
        current()?.onHide()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE_SCREENS, keys)
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(permReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (current()?.onBack() == true) return
        if (stack.size > 1) back() else super.onBackPressed()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        current()?.onPermissionResult()
        if (requestCode == REQ_LOCAL_NETWORK) AppLog.i("ACCESS_LOCAL_NETWORK: ${NetProbe.localNetworkGranted(this)}")
        if (requestCode == REQ_PHONE_STATE) {
            AppLog.i("звонки: READ_PHONE_STATE ${if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) "выдано" else "отказано"}")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CarPairing.REQ_CAR_PAIR) {
            CarPairing.onResult(this, resultCode, data)
            current()?.onActivityResultDone()
        }
        if (requestCode == REQ_WALLPAPER) {
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) return
            val app = applicationContext
            // тексты - до потока: язык приложения только у activity, у applicationContext он системный
            val done = getString(R.string.l_wallpaper_set)
            val failed = getString(R.string.l_wallpaper_failed)
            Thread({
                val ok = com.yegorkapomidorka.headswap.launcher.WallpaperImport.run(app, uri)
                handler.post {
                    if (ok) com.yegorkapomidorka.headswap.launcher.LauncherModel.setCustomWallpaper(app)
                    Toast.makeText(app, if (ok) done else failed, Toast.LENGTH_SHORT).show()
                }
            }, "headswap-wallpaper").start()
        }
    }

    /** Отладка беспровода: системный запрос ACCESS_LOCAL_NETWORK (Android 17+). Онбординг с ним появится в Э4. */
    private fun requestLocalNetwork() {
        if (Build.VERSION.SDK_INT < 37) {
            AppLog.i("ACCESS_LOCAL_NETWORK: API ${Build.VERSION.SDK_INT}, разрешения нет, локальная сеть открыта")
            return
        }
        requestPermissions(arrayOf(android.Manifest.permission.ACCESS_LOCAL_NETWORK), REQ_LOCAL_NETWORK)
    }

    // --- навигация ---

    private fun current(): Screen? = stack.lastOrNull()

    private fun push(key: String, s: Screen) {
        if (resumed) current()?.onHide()
        stack.add(s)
        keys.add(key)
        root.removeAllViews()
        root.addView(s.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        if (resumed) s.onShow()
    }

    fun back() {
        if (stack.size <= 1) return
        if (resumed) current()?.onHide()
        stack.removeAt(stack.size - 1)
        keys.removeAt(keys.size - 1)
        val s = stack.last()
        root.removeAllViews()
        root.addView(s.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        if (resumed) s.onShow()
    }

    /** Свернуть стек до главного экрана. */
    private fun toHome() {
        while (stack.size > 1) back()
        if (stack.isEmpty()) push("home", HomeScreen(this))
    }

    fun showSettings() = push("settings", SettingsScreen(this))

    fun showSettingsSection(s: SettingsSection) = push("settings:${s.key}", SettingsSectionScreen(this, s))

    fun showDev() = push("dev", DevScreen(this))

    fun showDiag() = push("diag", DiagScreen(this))

    fun showKnown() = push("known", KnownScreen(this))

    fun showFaq() = push("faq", FaqScreen(this))

    fun showAbout() = push("about", AboutScreen(this))

    /** rerun = показать все шаги; checklist = сразу чеклист готовности. */
    fun showOnboarding(rerun: Boolean = false, checklist: Boolean = false, startAt: StepId? = null) {
        push(if (checklist) "checklist" else if (rerun) "onboarding_all" else "onboarding", OnboardingScreen(this, rerun, checklist, startAt))
    }

    private fun restoreScreens(saved: Bundle?) {
        push("home", HomeScreen(this))
        val savedKeys = saved?.getStringArrayList(STATE_SCREENS) ?: return
        for (k in savedKeys.drop(1)) {
            when (k) {
                "settings" -> showSettings()
                "dev" -> showDev()
                "diag" -> showDiag()
                "known" -> showKnown()
                "faq" -> showFaq()
                "about" -> showAbout()
                "onboarding" -> showOnboarding()
                "onboarding_all" -> showOnboarding(rerun = true)
                "checklist" -> showOnboarding(checklist = true)
                else -> SettingsSection.byKey(k.removePrefix("settings:"))?.let { showSettingsSection(it) }     // раздел настроек после смены темы/языка
            }
        }
    }

    // --- команды intent ---

    private fun handleIntent(intent: Intent?, reason: String) {
        val cmd = intent?.getStringExtra(EXTRA_CMD)
        if (intent != null && cmd != null) {
            intent.removeExtra(EXTRA_CMD)        // не повторять команду при пересоздании activity
            // MainActivity экспортирован: в release чужое приложение не должно гнать отладочные команды; свои (лаунчер) идут из RELEASE_CMDS
            if (!BuildConfig.DEBUG && cmd !in RELEASE_CMDS) {
                AppLog.i("команда из intent отклонена (release): $cmd")
                return
            }
            AppLog.i("команда из intent: $cmd")
            when (cmd) {
                "aa_selftest" -> Actions.aaSelftest(this)
                "aa_probe" -> AaProbe.run(this)                // проба AA-сессии к 127.0.0.1:5277 без CarLife (targetSdk 37)
                // проба локальной сети для беспровода: маяк UDP 7999, ответчик 8999 (--ei seconds N --es to <ip>)
                "net_probe" -> NetProbe.run(this, intent.getIntExtra("seconds", 20), intent.getStringExtra("to"))
                "net_perm" -> requestLocalNetwork()
                // кнопка «Открыть запрос на телефоне» карточки «Телефон» лаунчера Headswap Desktop
                "phone_card_perm" -> {
                    val ask = com.yegorkapomidorka.headswap.launcher.PhoneController.PERMISSIONS.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                    if (ask.isNotEmpty()) requestPermissions(ask.toTypedArray(), REQ_PHONE_CARD)
                }
                // первый голосовой поиск лаунчера: геолокация - центр поиска навигатора (VoiceSearch)
                "voice_geo_perm" -> if (checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION), REQ_VOICE_GEO)
                // «Галерея» в обоях стола лаунчера: системный выбор фото на экране телефона
                "wallpaper_pick" -> try {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), REQ_WALLPAPER)
                } catch (e: Exception) {
                    AppLog.i("обои: выбор фото не открылся: ${e.javaClass.simpleName}")
                    Toast.makeText(this, R.string.l_wallpaper_failed, Toast.LENGTH_LONG).show()
                }
                "open_aa" -> Actions.openAaSettings(this)
                // автостарт беспровода без Bluetooth машины: то же, что ACL_CONNECTED / ACL_DISCONNECTED выбранной машины
                "car_auto" -> startForegroundService(Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_WIFI_B_AUTO))
                "car_auto_off" -> startForegroundService(Intent(this, BridgeService::class.java).setAction(BridgeService.ACTION_WIFI_B_AUTO_OFF))
                // стенд ICCOA без BLE и Wi-Fi: --es host 127.0.0.1 [--es pin 123456]; PIN по умолчанию — как у iccoa_hu.py
                "iccoa_debug" -> startForegroundService(Intent(this, BridgeService::class.java)
                    .putExtra("debug_iccoa", intent.getStringExtra("host") ?: "127.0.0.1")
                    .putExtra("debug_iccoa_pin", intent.getStringExtra("pin") ?: "123456"))
                "mic_test" -> Actions.micTest(this)
                "transcode_test" -> Actions.transcodeTest(this, intent.getStringExtra("opts") ?: "")
                "screen_main" -> toHome()
                "screen_settings" -> {                         // --es section mode|appearance|video|sound|eq|wireless|updates
                    toHome()
                    showSettings()
                    SettingsSection.byKey(intent.getStringExtra("section"))?.let { showSettingsSection(it) }
                }
                "screen_dev" -> { toHome(); showDev() }
                "screen_known" -> { toHome(); showKnown() }
                "screen_faq" -> { toHome(); showFaq() }
                "onboarding" -> {
                    toHome()
                    // --es step mode|devmode|activate|autostart|notif|... открывает онбординг сразу с нужного шага
                    val step = StepId.values().firstOrNull { it.key == intent.getStringExtra("step") }
                    showOnboarding(rerun = true, startAt = step)
                }
                "checklist" -> { toHome(); showOnboarding(checklist = true) }
                "update_check" -> Updater.check(this, manual = true)      // проверить релиз на GitHub сейчас, не дожидаясь интервала
                "a11y_notice" -> UpgradeNotice.show(this)      // окно «Отказ от спецвозможностей» принудительно, флаг не трогает
                "v30_notice" -> Upgrade30Notice.show(this)     // окно «Прямой проброс видео» (3.0) принудительно, флаг не трогает
                "v40_notice" -> Upgrade40Notice.show(this)     // окно «Свой лаунчер на магнитоле» (4.0) принудительно, флаг не трогает
                "shadow_nav" -> com.yegorkapomidorka.headswap.aa.AaShadowNav.start(this)   // ПРОБНИК: AA-сессия без видео ради навигации
                "shadow_nav_video" -> com.yegorkapomidorka.headswap.aa.AaShadowNav.start(this, withVideo = true)
                "shadow_nav_off" -> com.yegorkapomidorka.headswap.aa.AaShadowNav.stop()
                "shadow_proj" -> {                             // ПРОБНИК: экран AA в окне навигатора
                    com.yegorkapomidorka.headswap.aa.AaShadowNav.projection = true
                    com.yegorkapomidorka.headswap.aa.AaShadowNav.start(this, withVideo = true)
                    com.yegorkapomidorka.headswap.launcher.EmbedHost.reproject()
                }
                "shadow_proj_off" -> {
                    com.yegorkapomidorka.headswap.aa.AaShadowNav.projection = false
                    com.yegorkapomidorka.headswap.launcher.EmbedHost.reproject()
                }
                "car_host", "car_host_off" -> {                // свой хост Car App для навигатора: вкл (по умолчанию) / окном
                    com.yegorkapomidorka.headswap.carapp.CarAppHost.enabled = cmd == "car_host"
                    com.yegorkapomidorka.headswap.launcher.EmbedHost.reproject()
                }
                "car_click" -> com.yegorkapomidorka.headswap.carapp.CarAppHost.click(intent.getIntExtra("i", -1))
                "car_back" -> com.yegorkapomidorka.headswap.carapp.CarAppHost.back()
                "car_navigate" -> com.yegorkapomidorka.headswap.carapp.CarAppHost.newIntent(  // --es geo geo:54.7,20.5
                    Intent(com.yegorkapomidorka.headswap.carapp.RouteIntent.ACTION_NAVIGATE, android.net.Uri.parse(intent.getStringExtra("geo") ?: "")))
                "car_scale" -> com.yegorkapomidorka.headswap.carapp.CarAppHost.setScale(intent.getFloatExtra("v", 1f)) // dpi навигатора × v
                "car_night" -> com.yegorkapomidorka.headswap.carapp.CarAppHost.setNight(   // --es v yes|no|app
                    when (intent.getStringExtra("v")) { "yes" -> true; "no" -> false; else -> null })
                "car_dump" -> com.yegorkapomidorka.headswap.carapp.CarAppHost.dumpTemplates = intent.getBooleanExtra("on", true)
                "shadow_dump" -> com.yegorkapomidorka.headswap.aa.AaShadowNav.dump()
                "shadow_tap" -> com.yegorkapomidorka.headswap.aa.AaShadowNav.tap(intent.getIntExtra("x", 0), intent.getIntExtra("y", 0))
                "theme" -> {                                   // --es mode system|light|medium|dark
                    AppTheme.set(this, intent.getStringExtra("mode") ?: AppTheme.SYSTEM)
                    recreate()
                }
                else -> AppLog.i("неизвестная команда '$cmd' (есть aa_selftest, aa_probe, net_probe, net_perm, mic_test, transcode_test, open_aa, car_auto, car_auto_off, a11y_notice, v30_notice, v40_notice)")
            }
            if (intent.hasExtra("scroll_y")) current()?.scrollTo(intent.getIntExtra("scroll_y", 0))     // отладка: снимки нижней части экрана
            return
        }
        if (intent?.action == UsbManager.ACTION_USB_ACCESSORY_ATTACHED) {
            val acc = accessoryFromIntent(intent)
            AppLog.i("== USB_ACCESSORY_ATTACHED, в intent: ${if (acc != null) describe(acc) else "аксессуара нет"}")
        }
        Actions.scan(this, reason)
    }

    @Suppress("DEPRECATION")
    private fun accessoryFromIntent(intent: Intent): UsbAccessory? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        else intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)

    companion object {
        const val ACTION_PERMISSION = "com.yegorkapomidorka.headswap.USB_PERMISSION"
        private const val REQ_LOCAL_NETWORK = 37
        private const val REQ_PHONE_STATE = 40      // 38 - диалог CDM (CarPairing), 39 - BLUETOOTH_CONNECT

        /** adb shell am start -n com.yegorkapomidorka.headswap/.MainActivity --es cmd aa_selftest */
        private const val REQ_WALLPAPER = 43        // 42 - PhoneActivationBlock
        const val EXTRA_CMD = "cmd"
        /** Команды, которые приложение шлёт себе само (LauncherActions); остальные - только debug/smoke. */
        private val RELEASE_CMDS = setOf("phone_card_perm", "wallpaper_pick", "voice_geo_perm")
        private const val REQ_VOICE_GEO = 44
        /** Разрешения карточки «Телефон» лаунчера; тот же код, что SettingsScreen.REQ_PHONE_CARD. */
        const val REQ_PHONE_CARD = 41
        private const val STATE_SCREENS = "screens"

        /**
         * Стартовый intent целиком одной строкой: так видно, как ГУ запускает приложение по ADB (am start -n / -a / extras).
         * Не должна ронять activity: на любом сбое возвращает то, что успела собрать.
         */
        @Suppress("DEPRECATION")
        fun describeIntent(i: Intent?): String {
            if (i == null) return "intent=null"
            return try {
                val extras = i.extras?.let { b -> b.keySet().sorted().joinToString(", ") { k -> "$k=${b.get(k)}" } } ?: ""
                "action=${i.action} cmp=${i.component?.flattenToShortString()} cat=${i.categories} data=${i.dataString} " +
                    "type=${i.type} pkg=${i.`package`} flags=0x${Integer.toHexString(i.flags)} extras={$extras}"
            } catch (e: Exception) {
                "action=${i.action} (разбор intent упал: ${e.javaClass.simpleName}: ${e.message})"
            }
        }

        /** Все поля аксессуара одной строкой. Серийник без разрешения на аксессуар бросает SecurityException. */
        fun describe(a: UsbAccessory): String {
            val serial = try { "\"${a.serial}\"" } catch (_: SecurityException) { "(нет разрешения)" }
            return "manufacturer=\"${a.manufacturer}\" model=\"${a.model}\" description=\"${a.description}\" " +
                "version=\"${a.version}\" uri=\"${a.uri}\" serial=$serial"
        }
    }
}
