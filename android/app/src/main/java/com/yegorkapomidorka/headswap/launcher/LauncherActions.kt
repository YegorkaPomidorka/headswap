package com.yegorkapomidorka.headswap.launcher

import android.app.ActivityOptions
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Display
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.MainActivity
import com.yegorkapomidorka.headswap.dex.DexState

/** Действия кнопок лаунчера в одном месте: переходы между экранами, запуск приложений, назад. */
object LauncherActions {
    private val model get() = LauncherModel

    /** Логотип на рейке: на главном - «Все приложения», на любом другом экране (и в открытом приложении) - домой. */
    fun logo() { if (model.area == Area.Home) model.go(Area.AllApps) else home() }

    /** Домой, единственная точка возврата на главный экран. */
    fun home() { if (model.foreign != null) ForeignActions.home() else model.home() }
    /** Выход в меню ГУ: долгое нажатие логотипа и двойное «Домой» на шайбе (ADR 0048). */
    fun huDesktop() { com.yegorkapomidorka.headswap.BridgeService.requestHuDesktop(model.context) }
    fun openPicker() { model.pickerForLayers = false; model.go(Area.Picker) }
    /** «+» в «Слоях» (настройки «Экран»): тот же выбор приложения, выбранное уходит в слои, Назад - в настройки. */
    fun openLayerPicker() { model.pickerForLayers = true; model.go(Area.Picker) }
    fun addLayer(l: Layer) {
        model.addLayer(l)
        model.pickerForLayers = false
        model.back()
    }
    /** Шестерёнка на рейке: настройки; повторное нажатие - назад. */
    fun openSettings() {
        if (model.area == Area.Settings) { model.back(); return }
        model.settingsPage = SettingsPage.LOOK
        model.aboutLicense = null
        model.go(Area.Settings)
    }
    /** Тап по карточке «Телефон»: экран «Вызовы»; пропущенные считаются просмотренными. */
    fun openCalls() {
        model.markMissedSeen()
        model.go(Area.Calls)
    }

    /** «Перезвонить» / «Позвонить»: звонок на номер, счётчик пропущенных сбрасывается. */
    fun callBack(number: String) {
        if (!model.launchDebounce.allow(model.now())) return
        model.markMissedSeen()
        PhoneController.dial(model.context, number)
    }
    fun cycleCardView() { model.nextCardView() }

    /** «−»/«+» нижней рейки портрета: шаг громкости медиа, как жест двумя пальцами (мост пишет в лог и двигает STREAM_MUSIC). */
    fun adjustVolume(steps: Int) {
        val hook = com.yegorkapomidorka.headswap.dex.DesktopKeys.adjustVolume
        if (hook == null) AppLog.i("LAUNCHER громкость ${if (steps > 0) "+" else ""}$steps: нет сессии рабочего стола", false)
        else hook(steps)
    }
    fun swapTiles() { model.swapTiles() }

    /** «Развернуть» плашку-приложение: то же окно на весь экран (ключ тот же - только смена размера, без перезапуска). */
    fun openTileApp() { model.tileAppKey?.let { AppRef.parse(it) }?.let { openApp(it) } }

    /** Карточка «Телефон» без доступа: окно Headswap на экране телефона с запросом разрешений карточки. */
    fun openPhoneRequest() {
        if (!model.launchDebounce.allow(model.now())) return
        val ctx = model.context
        val intent = Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_CMD, "phone_card_perm")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
        runCatching { ctx.startActivity(intent, opts.toBundle()) }
            .onSuccess { AppLog.i("LAUNCHER запрос разрешений карточки «Телефон» открыт на телефоне", false) }
            .onFailure { AppLog.i("LAUNCHER запрос разрешений на телефоне: ${it.javaClass.simpleName}: ${it.message}", false) }
    }

    /** «Галерея» в обоях: выбор фото на экране телефона (на виртуальном дисплее ГУ системный выбор не открывается), файл копируется в filesDir. */
    fun openWallpaperPicker() {
        if (!model.launchDebounce.allow(model.now())) return
        val ctx = model.context
        val intent = Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_CMD, "wallpaper_pick")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
        runCatching { ctx.startActivity(intent, opts.toBundle()) }
            .onSuccess { AppLog.i("LAUNCHER выбор обоев открыт на телефоне", false) }
            .onFailure { AppLog.i("LAUNCHER выбор обоев на телефоне: ${it.javaClass.simpleName}: ${it.message}", false) }
    }

    /** Настройки приложения [pkg] на телефоне (h1029: геолокация навигатора «в любом режиме»); лаунчер на экране ГУ. */
    fun openAppSettings(pkg: String) {
        if (!model.launchDebounce.allow(model.now())) return
        val ctx = model.context
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
        runCatching { ctx.startActivity(intent, opts.toBundle()) }
            .onSuccess { AppLog.i("LAUNCHER настройки $pkg открыты на телефоне", false) }
            .onFailure { AppLog.i("LAUNCHER настройки $pkg на телефоне: ${it.javaClass.simpleName}: ${it.message}", false) }
    }

    /** Выбор в Picker: приложение уходит в нижний ряд главного, туда же и возвращаемся. */
    fun addApp(ref: AppRef) {
        model.addApp(ref)
        home()
    }

    fun confirmRemove() {
        model.confirmRemove?.let { model.removeApp(it) }
        model.confirmRemove = null
    }

    /** Антидребезг 400 мс и блокировка повторного тапа, пока приложение стартует (до 8 с). */
    fun openApp(ref: AppRef) {
        val now = model.now()
        if (!model.launchDebounce.allow(now) || model.launchLock.isLocked(now)) return
        // навигатор уже живёт в своём окне: приложение из списка с тем же пакетом разворачивает его
        if (ref.pkg == model.navigatorPkg) { openNavigatorWindow(); return }
        // тап по уже открытому приложению: экран не меняется, поэтому проверку задачи запускаем руками
        if (model.area == Area.App(ref)) { EmbedHost.refresh(EmbedHost.app); return }
        model.launchLock.begin(ref.key, now)
        model.starting = model.label(ref) ?: ref.pkg
        model.appKey = ref.key
        model.go(Area.App(ref))
    }


    /** Тап по телу карточки музыки: приложение плеера на весь экран справа от рейки. */
    fun openMusicApp() {
        openPlayerApp(MusicController.state.pkg ?: model.selectedPlayer ?: return)
    }

    /** Приложение плеера [pkg] на весь экран справа от рейки (и когда Play не разбудил его в фоне). Главный поток. */
    fun openPlayerApp(pkg: String) {
        val entry = model.catalog.firstOrNull { it.packageName == pkg } ?: return
        openApp(AppRef(entry.packageName, entry.className))
    }

    fun openPlayers() { model.go(Area.Players) }

    /** «Яндекс — с Алисой», потом «Яндекс Старт» (старое имя пакета): тот же порядок, что в [com.yegorkapomidorka.headswap.dex.PhoneAssistant]. */
    internal val ALICE_PACKAGES = listOf("com.yandex.searchapp", "ru.yandex.searchplugin")
    private const val ALICE_CLASS = "ru.yandex.searchplugin.AssistantActivityAlias"

    private fun installed(pkg: String) = runCatching { model.context.packageManager.getApplicationInfo(pkg, 0) }.isSuccess

    /**
     * Помощник кнопки голоса: Яндекс с Алисой; нет его - Gemini из Google app (только голосом, ADR 0035).
     * Ни того ни другого - Алиса (окно покажет ошибку).
     */
    internal fun gemini(): Boolean = ALICE_PACKAGES.none(::installed) &&
        installed(com.yegorkapomidorka.headswap.dex.EmbeddedDisplayPolicy.GEMINI_PACKAGE)

    /** Ключ «пакет/класс» помощника для дочернего окна. */
    internal fun aliceKey(): String {
        if (gemini()) return com.yegorkapomidorka.headswap.dex.EmbeddedDisplayPolicy.run { "$GEMINI_PACKAGE/$GEMINI_CLASS" }
        val pkg = ALICE_PACKAGES.firstOrNull(::installed) ?: ALICE_PACKAGES[0]
        return "$pkg/$ALICE_CLASS"
    }

    /** Кнопка голоса: панель Алисы слева за рейкой; повторное нажатие закрывает. Главный поток. */
    fun toggleAssistant() {
        // машинный вид навигатора: голосовой поиск в навигатор вместо Алисы (ADR 0090)
        if (carNavVisible()) {
            if (model.assistantOpen) closeAssistant("голосовой поиск в навигаторе")
            VoiceSearch.toggle(model.context)
            return
        }
        if (VOICE_ONLY) { voiceOnly(); return }
        if (model.assistantOpen) closeAssistant("повторная кнопка голоса") else openAssistant()
    }

    /** На экране навигатор на весь экран через свой хост Car App - то же условие, что у [NavHostOverlay]. */
    private fun carNavVisible() = model.area == Area.Navigator && EmbedHost.nav.carHost &&
        EmbedHost.nav.status == EmbedStatus.READY && com.yegorkapomidorka.headswap.carapp.CarAppHost.pkg != null

    /** «Алиса только голосом» (ADR 0034): скрытый дисплей и плашка вместо панели слева. Gemini - всегда голосом. */
    private val VOICE_ONLY get() = model.aliceVoiceOnly || gemini()

    /**
     * Алиса на скрытом дочернем дисплее: он ALWAYS_UNLOCKED, и Яндекс, которого сессия помощника перезапускает полным
     * приложением, не упирается в блокировку телефона (на экране телефона упирался, стенд 07.11). Слой за экраном,
     * на ГУ ничего не видно; голос идёт захватом звука.
     * Повторное нажатие - панель заново: задачи Яндекса закрываем и запускаем как в первый раз. ASSIST поверх живой задачи
     * утаскивал её (singleTask) на заблокированный экран телефона, прослушивание сбрасывалось, а перенос обратно
     * посреди перехода MIUI оставлял на телефоне призрак окна, глотавший жесты (стенд 07.11).
     */
    private fun voiceOnly() {
        // Honda 20772104 со звуком по BT и realme RMX3921 (h1292); остальным - как раньше
        val short = com.yegorkapomidorka.headswap.dex.DesktopKeys.voiceShortHold?.invoke() == true
        // Алиса на этом телефоне стартует 5-12 с, водитель жмёт снова, и перезапуск сбивает ей старт (h1292)
        if (short && model.assistantOpen && model.assistantHidden && VoiceHold.ignoreRepeat(android.os.SystemClock.uptimeMillis() - voiceHold.since,
                voiceHold.active || AliceVoice.phase != AliceVoice.Phase.HIDDEN)) {
            AppLog.i("ASSIST скрытая Алиса: повторное нажатие до старта — игнор", false)
            return
        }
        // запомнить, играла ли музыка, до VR=1 из openAssistant
        if (short) MusicGuard.begin(model.context, GUARD_SKIP)
        voiceHold.short = short
        // разговор по фокусу Алисы из дампа звука (h1292 test4)
        AliceAudio.begin(System.currentTimeMillis())
        // звук мимо Headswap: плашка по 10 с микрофона пряталась посреди фразы, и мост возвращал музыку (h1702)
        val track = short || com.yegorkapomidorka.headswap.dex.DesktopKeys.voiceFocusTrack?.invoke() == true
        voiceHold.talk = if (track) AliceTalk(System.currentTimeMillis()) { AppLog.i(it, false) } else null
        voiceHold.lastSnap = null
        if (model.assistantOpen) {
            AppLog.i("ASSIST скрытая Алиса: повторное нажатие, панель заново", false)
            // closeAssistant чистит дисплей в потоке, потом видит, что панель снова открыта, и перезапускает слот
            closeAssistant("скрытая Алиса: повторное нажатие")
        }
        model.assistantHidden = true
        openAssistant()
        val gemini = gemini()
        AliceVoice.start(model.context, gemini)
        if (gemini) {
            // Gemini отвечает только при включённом экране телефона и только штатной сессии помощника: запуск
            // интентом на скрытом дисплее он блокирует («Main display is OFF», «Interaction blocked», стенд 07.11)
            geminiAt = android.os.SystemClock.uptimeMillis()
            val ctx = model.context.applicationContext
            Thread({
                val assist = com.yegorkapomidorka.headswap.dex.PhoneAssistant
                assist.closePhonePackage(ctx, "com.google.android.apps.maps")
                assist.closePhonePackage(ctx, assist.YOUTUBE_MUSIC)
            }, "assist-maps").start()
            val inject = com.yegorkapomidorka.headswap.dex.DesktopKeys.injectKey
            AppLog.i("ASSIST Gemini: клавиша помощника${if (inject == null) " - нет шлюза ввода" else ""}", false)
            inject?.invoke(android.view.KeyEvent.KEYCODE_VOICE_ASSIST)
        }
        val main = hiddenHandler
        main.removeCallbacks(hiddenClose)
        main.postDelayed(hiddenClose, HIDDEN_MS)
        // значок голоса на ГУ - на время разговора с Алисой, не на всё время жизни дисплея (VoiceHold, h1292)
        main.removeCallbacks(voiceHold)
        voiceHold.since = android.os.SystemClock.uptimeMillis()
        voiceHold.active = false
        voiceHold.quietSince = 0L
        voiceHold.vrOff = false
        main.postDelayed(voiceHold, VOICE_HOLD_TICK_MS)
    }

    private const val VOICE_HOLD_TICK_MS = 250L

    /** Сессии, которых страж музыки не трогает: сама Алиса (и Gemini). */
    private val GUARD_SKIP get() = (ALICE_PACKAGES + com.yegorkapomidorka.headswap.dex.EmbeddedDisplayPolicy.GEMINI_PACKAGE).toSet()

    /**
     * Снимает VR=1 с ГУ, когда Алиса затихла ([VoiceHold]); закрытие панели снимает его само. [short] (Honda 20772104
     * со звуком по BT) - VR=0 уже на старте Алисы, до конца разговора музыку держит [MusicGuard].
     */
    private val voiceHold = object : Runnable {
        var since = 0L
        var active = false
        var quietSince = 0L
        var short = false
        var vrOff = false
        var vrOffAt = 0L
        /** Разговор по дампу звука ([AliceTalk]); null - звук через Headswap. Нет права DUMP - по-старому, по фазам плашки. */
        var talk: AliceTalk? = null
        var lastSnap: AliceAudio.Snapshot? = null
        override fun run() {
            val ctx = model.context
            if (!model.assistantHidden) { if (short) MusicGuard.end(ctx); AliceAudio.focus = null; return }
            val now = android.os.SystemClock.uptimeMillis()
            // дамп не ответил за NO_START_MS - считаем недоступным, не держим музыку на паузе до потолка
            val t = talk?.takeIf { !AliceAudio.unavailable && (lastSnap != null || now - since < VoiceHold.NO_START_MS) }
            if (t != null) {
                AliceAudio.poll(ctx)
                AliceAudio.latest?.takeIf { it !== lastSnap }?.let { lastSnap = it; t.update(it); AliceAudio.focus = t.focusState }
                if (t.micStarted) active = true
            }
            if (AliceVoice.phase != AliceVoice.Phase.HIDDEN) { active = true; quietSince = 0L }
            else if (quietSince == 0L) quietSince = now
            val quiet = if (quietSince == 0L) 0L else now - quietSince
            if (!vrOff && VoiceHold.releaseVr(now - since, active, quiet, short)) {
                vrOff = true
                vrOffAt = now
                AppLog.i("ASSIST значок голоса ГУ снят через ${now - since} мс (${if (short) (if (active) "Алиса начала" else "Алиса не начала") else "по таймеру"})", false)
                com.yegorkapomidorka.headswap.dex.DesktopKeys.voiceStatus?.invoke(false)
            }
            if (short) {
                MusicGuard.tick(ctx, GUARD_SKIP)
                val end = if (t != null) t.ended != null else VoiceHold.release(now - since, active, quiet)
                if (end) {
                    MusicGuard.end(ctx)
                    // плашка успеет спрятаться по focus=false, потом снова обычные правила (новый вопрос голосом)
                    hiddenHandler.postDelayed({ if (AliceAudio.focus == false) AliceAudio.focus = null }, 2_000L)
                    return
                }
            } else if (vrOff && (t == null || t.ended != null)) {
                // не short: VR снят по таймеру, фокус Алисы нужен только плашке - тикаем, пока разговор идёт (h1702)
                if (t == null) { if (AliceAudio.focus == true) AliceAudio.focus = null }
                else hiddenHandler.postDelayed({ if (AliceAudio.focus == false) AliceAudio.focus = null }, 2_000L)
                return
            }
            // ГУ даёт AVRCP play через 1-4 с после VR=0, Яндекс Музыка встаёт на паузу ещё ~1,5 с: страж тикает чаще
            val fast = short && vrOff && now - vrOffAt < GUARD_FAST_MS
            hiddenHandler.postDelayed(this, if (fast) GUARD_FAST_TICK_MS else VOICE_HOLD_TICK_MS)
        }
    }

    private const val GUARD_FAST_MS = 8_000L // VR=0 теперь через 0,5 с, Алиса у Ольги стартует до 12 с
    private const val GUARD_FAST_TICK_MS = 100L

    /** Скрытая Алиса держит дисплей столько после последнего нажатия, потом отпускает. */
    private const val HIDDEN_MS = 120_000L
    /** Один Handler: removeCallbacks снимает только свои сообщения, с новым Handler таймер не сбрасывался (стенд 07.11). */
    private val hiddenHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val hiddenClose = Runnable { closeAssistant("скрытая Алиса: время вышло") }

    /** Алиса на телефоне (кнопкой голоса или сама): её маршрут из экрана телефона - в плитку навигатора, «Поехали» жмёт водитель. */
    fun startRouteCatcher(ctx: android.content.Context) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        com.yegorkapomidorka.headswap.dex.PhoneAssistant.watchPhone(ctx, com.yegorkapomidorka.headswap.carapp.RouteIntent::geoFor,
            onRoute = { t, geo -> main.post { if (VOICE_ONLY) routeFromAlice(t, geo) } },
            onMusic = { t -> main.post { musicFromGemini(t) } })
    }

    /** Когда последний раз звали Gemini: YouTube Music перехватываем только сразу после вопроса. */
    private var geminiAt = 0L
    private const val GEMINI_MUSIC_MS = 60_000L
    private const val YANDEX_MUSIC = "ru.yandex.music"

    /**
     * Gemini на «включи музыку» открывает YouTube Music: Яндекс Музыку он не знает (стенд 07.11). Задачу закрываем,
     * её сессию ставим на паузу и играем выбранный плеер Headswap. Запрос (трек, артист) не переносим - продолжаем плеер.
     */
    private fun musicFromGemini(t: android.app.ActivityManager.RunningTaskInfo) {
        val ytm = com.yegorkapomidorka.headswap.dex.PhoneAssistant.YOUTUBE_MUSIC
        // плеер не выбран («Плеер телефона») - Яндекс Музыка, если стоит: ради неё перехват и затеян
        val player = model.musicPlayer ?: model.localPlayer ?: YANDEX_MUSIC.takeIf { installed(it) && !model.arabic }
        if (android.os.SystemClock.uptimeMillis() - geminiAt > GEMINI_MUSIC_MS || player == null || player == ytm) {
            AppLog.i("ASSIST YouTube Music не трогаем (Gemini не звали или плеер ${player ?: "не выбран"})", false)
            return
        }
        AppLog.i("ASSIST музыка от Gemini: YouTube Music -> $player", false)
        val ctx = model.context.applicationContext
        val taskId = t.taskId
        Thread({ com.yegorkapomidorka.headswap.dex.PhoneAssistant.removeTask(taskId) }, "assist-music").start()
        MusicController.pausePackage(ctx, ytm)
        MusicController.playPackage(ctx, player)
        // YouTube Music после закрытия задачи ещё может запустить воспроизведение: добиваем паузой
        for (ms in longArrayOf(1500L, 4000L)) hiddenHandler.postDelayed({ MusicController.pausePackage(ctx, ytm) }, ms)
    }

    fun openAssistant() {
        if (model.assistantOpen) return
        AppLog.i("ASSIST панель открыта, экран=${model.area}", false)
        model.assistantOpen = true
        com.yegorkapomidorka.headswap.dex.DesktopKeys.voiceStatus?.invoke(true)
    }

    /** Закрыть панель и отпустить дочерний дисплей; [why] - причина для лога. */
    fun closeAssistant(why: String) {
        if (!model.assistantOpen) return
        AppLog.i("ASSIST панель закрыта: $why", false)
        model.assistantOpen = false
        model.assistantHidden = false
        AliceVoice.stop()
        hiddenHandler.removeCallbacks(hiddenClose)
        com.yegorkapomidorka.headswap.dex.DesktopKeys.voiceStatus?.invoke(false)
        com.yegorkapomidorka.headswap.dex.PhoneAssistant.stopWatch()
        val ctx = model.context.applicationContext
        // сначала закрыть задачи панели, потом отпустить дисплей (иначе Яндекс переедет под лаунчер)
        Thread({
            com.yegorkapomidorka.headswap.dex.PhoneAssistant.clearDisplay(ctx, EmbedHost.aliceDisplayId())
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                // успели открыть снова: задачу мы только что закрыли - пусть слот перезапустит Алису
                if (!model.assistantOpen) EmbedHost.want(EmbedHost.alice, null, 0, 0) else EmbedHost.refresh(EmbedHost.alice)
            }
        }, "assist-close").start()
    }

    /**
     * Алиса открыла в своей панели другое приложение. Маршрут (Навигатор по yandexnavi://build_route_on_map) - как в AA:
     * задачу закрываем, панель тоже, навигатор на всю область и ACTION_NAVIGATE + geo: в его машинную часть. Навигатор
     * обычным окном - переносим задачу в его окно. Не маршрут - оставляем в панели. Главный поток.
     */
    internal fun assistantOpened(t: android.app.ActivityManager.RunningTaskInfo) {
        if (!model.assistantOpen) return
        val pkg = t.topActivity?.packageName ?: return
        val data = t.baseIntent.dataString
        val geo = com.yegorkapomidorka.headswap.carapp.RouteIntent.geoFor(data)
        if (geo == null && model.assistantHidden && pkg == model.navigatorPkg) {
            // «Открой навигатор» поднимает пустую задачу Навигатора; следующий build_route_on_map ушёл бы в неё же
            // (base MAIN, ловец маршрут не видит, стенд 07.11). Закрываем - маршрут создаст новую задачу.
            AppLog.i("ASSIST скрытая Алиса открыла $pkg без маршрута: задачу закрываем", false)
            val id = t.taskId
            Thread({ com.yegorkapomidorka.headswap.dex.PhoneAssistant.removeTask(id) }, "assist-navi").start()
            return
        }
        if (geo == null) { AppLog.i("ASSIST $pkg не маршрут ($data), остаётся в панели", false); return }
        routeFromAlice(t, geo)
    }

    private fun routeFromAlice(t: android.app.ActivityManager.RunningTaskInfo, geo: String) {
        val pkg = t.topActivity?.packageName ?: t.baseIntent.component?.packageName ?: return
        val navigate = android.content.Intent(com.yegorkapomidorka.headswap.carapp.RouteIntent.ACTION_NAVIGATE, android.net.Uri.parse(geo))
        val nav = model.navigatorPkg
        val car = com.yegorkapomidorka.headswap.carapp.CarAppHost.pkg?.takeIf { it == nav }
        AppLog.i("ASSIST маршрут от Алисы $geo -> ${car?.let { "машинная часть $it" } ?: "окно навигатора $nav"}", false)
        val taskId = t.taskId
        val ctx = model.context.applicationContext
        Thread({
            val assist = com.yegorkapomidorka.headswap.dex.PhoneAssistant
            assist.removeTask(taskId)
            // навигатор окном (Google Карты): маршрут его же intent'ом в его окно
            if (car == null && nav != null) assist.openRoute(ctx, nav, geo, EmbedHost.navDisplayId())
            // окном тот же пакет - его задачу не трогаем, иначе закроем само окно
            if (car != null || nav != pkg) assist.closePhoneTasks(ctx, pkg)
        }, "assist-route").start()
        closeAssistant("маршрут -> навигатор")
        if (VOICE_ONLY) AliceVoice.route()
        if (model.navigatorPkg != null && model.area != Area.Navigator) model.go(Area.Navigator)
        if (car != null) com.yegorkapomidorka.headswap.carapp.CarAppHost.newIntent(navigate)
    }

    /** Кнопка MEDIA ГУ: плеер на весь экран; плеер не выбран или не установлен - выбор плеера. */
    fun openMusic() {
        val pkg = MusicController.state.pkg ?: model.selectedPlayer
        if (pkg == null || model.catalog.none { it.packageName == pkg }) openPlayers() else openMusicApp()
    }

    /** Старт сессии с «Включать музыку автоматически»: играет активная сессия, иначе выбранный или свой плеер. Главный поток. */
    fun autoplay() {
        val display = DexState.displayId
        if (!model.autoplay || display < 0 || display == model.autoplayedDisplay) return
        model.autoplayedDisplay = display
        val st = MusicController.state
        val pkg = model.selectedPlayer
        AppLog.i("LAUNCHER автозапуск музыки: ${if (st.playing) "уже играет" else st.pkg ?: pkg ?: "плеера нет"}", false)
        if (st.playing) return
        if (st.hasSession) MusicController.playPause(model.context, null) else pkg?.let { MusicController.startPlayer(model.context, it) }
    }

    /** «Плеер телефона» на чипе: без выбранного приложения, играет любая активная сессия. */
    fun choosePhonePlayer() { model.chooseMusicPlayer(null) }

    /** Выбранный плеер запоминается и становится текущим: играет сразу, если у него есть сессия или MediaBrowserService. */
    fun choosePlayer(pkg: String) {
        rememberPlayer(pkg)
        MusicController.startPlayer(model.context, pkg) // главный поток: MediaBrowser создаёт Handler, connect асинхронный
        home()
    }

    /** Заиграл другой плеер чипа (включили на телефоне): выбор переключается на него без запуска и без смены экрана. */
    fun adoptPlayer(pkg: String) {
        AppLog.i("LAUNCHER плеер: заиграл $pkg - выбор с ${model.selectedPlayer ?: "нет"} на него", false)
        rememberPlayer(pkg)
    }

    private fun rememberPlayer(pkg: String) {
        model.chooseMusicPlayer(pkg)
        // свой плеер из списка всех плееров становится первым слотом чипа; закреплённый во втором слоте остаётся там
        if (pkg !in PlayerChip.ONLINE && pkg != model.onlinePlayer) model.chooseLocalPlayer(pkg)
    }

    /**
     * Блок навигации рейки и тап по карточке: навигатор на всю область справа от рейки. Повторное нажатие, когда он уже
     * развёрнут на весь экран, сворачивает его: на главный, как лого на не-главном экране ([logo]).
     */
    fun openNavigator() {
        if (!model.launchDebounce.allow(model.now())) return
        when {
            model.navigatorPkg == null -> openNavigatorChoice()
            model.area == Area.Navigator -> home()
            else -> openNavigatorWindow()
        }
    }

    /** Навигатор на всю область. Повторный тап, когда он уже развёрнут, заново проверяет его задачу (после Back она могла уйти). */
    private fun openNavigatorWindow() {
        if (model.area == Area.Navigator) EmbedHost.refresh(EmbedHost.nav) else model.go(Area.Navigator)
    }

    fun openNavigatorChoice() {
        model.settingsPage = SettingsPage.NAVIGATOR
        model.aboutLicense = null
        model.go(Area.Settings)
    }

    /**
     * Кнопка «Назад» рейки: Back в открытое окно (если приложение вышло из корня - на главный); с экрана лаунчера - на
     * предыдущий экран или главный (в «О приложении» сначала шаг внутри настроек); на главном ничего.
     */
    private var lastAppBackAt = 0L

    fun embeddedBack() {
        AppLog.i("LAUNCHER Назад на рейке: экран=${model.area}", false)
        // панель Алисы закрывается сама, Back в Яндекс не шлём
        if (model.assistantOpen && !model.assistantHidden) { closeAssistant("Назад"); return }
        when (model.area) {
            is Area.App -> {
                val now = android.os.SystemClock.uptimeMillis()
                if (DoubleBack.isDouble(lastAppBackAt, now)) {
                    lastAppBackAt = 0L
                    AppLog.i("LAUNCHER двойное Назад: на главный, приложение в фоне", false)
                    backClosed(EmbedHost.app)
                } else {
                    lastAppBackAt = now
                    EmbedHost.back(EmbedHost.app) { backClosed(EmbedHost.app) }
                }
            }
            Area.Navigator -> EmbedHost.back(EmbedHost.nav) { backClosed(EmbedHost.nav) }
            Area.Home -> Unit
            Area.Settings -> if (!model.settingsBack()) model.back()
            else -> model.back()
        }
    }

    /** Back вывел приложение из корня (задачи на дисплее нет): если оно ещё на экране - на главный. */
    private fun backClosed(slot: EmbedSlot) {
        val a = model.area
        val shown = (slot === EmbedHost.app && a is Area.App) || (slot === EmbedHost.nav && a == Area.Navigator)
        AppLog.i("LAUNCHER Back закрыл ${slot.name}, экран=$a${if (shown) ", возврат на главный" else ", экран уже другой"}", false)
        if (shown) { model.launchLock.finish(); model.starting = null; home() }
    }

    /** Слот сообщил, что задачи приложения больше нет (процесс убит, Back из корня, окно потеряно): слой убираем. */
    internal fun embedGone(slot: EmbedSlot) {
        if (slot === EmbedHost.alice) { closeAssistant("задача Алисы исчезла"); return }
        if (model.foreign != null) { if (slot === EmbedHost.app) ForeignActions.gone(); return }
        backClosed(slot)
    }

    /** Аппаратный Back ГУ - то же, что «Назад» на рейке (в режиме чужого лаунчера - ◀ панели). */
    fun hardwareBack() {
        AppLog.i("LAUNCHER аппаратный Back: экран=${model.area}", false)
        if (model.foreign != null) { ForeignActions.press(ForeignDesktop.NavKey.BACK); return }
        embeddedBack()
    }
}
