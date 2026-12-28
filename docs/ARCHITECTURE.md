# Архитектура Headswap

Карта для того, кто открыл репо впервые (человек или Claude). Что где лежит, как идут данные, что нельзя ломать.
Почему сделано именно так — в [docs/adr/](adr/README.md). Протоколы — в `docs/carlife-protocol.md`,
`docs/carlife-v2-handshake.md`, `docs/aa-headunit.md`.

Ссылки на код даны по именам классов и функций, номера строк не пишем: они быстро устаревают. Искать грепом
или через LSP. `$P` = `android/app/src/main/java/com/yegorkapomidorka/headswap`.

## Что это

Телефон стоит между протоколом Baidu CarLife, на котором говорит ГУ, и Android Auto на этом же телефоне:

```
ГУ машины  ⇄  CarLife (USB AOA или Wi-Fi)  ⇄  Headswap  ⇄  TCP 127.0.0.1:5277  ⇄  Android Auto (сервер ГУ)
```

Для ГУ Headswap — телефон с Baidu CarLife (MD). Для AA — головное устройство («Desktop Head Unit»). Сервер ГУ
в AA пользователь включает сам в режиме разработчика AA (ADR 0001, 0002).

ГУ общается с Baidu CarLife, а не с AA, поэтому часть функций AA теряется: всё, что AA ждёт от машины, приходит
только если для этого есть аналог в CarLife. Сюда относятся тёмная/светлая тема карты (датчика фар в CarLife нет,
есть только CHANGE_MD_THEME), передача и задний ход, скорость и прочие события машины (данные машины CarLife
мы вслепую не запрашиваем, ADR 0010). Прежде чем обещать функцию AA, проверить, есть ли для неё сообщение в CarLife.

Второй протокол ГУ — ICCOA CarLink (ADR 0108, в работе, бета): `iccoa/IccoaSession` — та же роль,
что у `CarLifeSession` (`CarlifeLink` для ядра, `HuSession` для `BridgeService`). Телефон входит на машину (auth 57209), слушает
control 57219 / audio 57229 / sensor 57239 / RTSP 7236 / UIBC 4321 и после PLAY шлёт H.264 (+AAC) в MPEG-TS по RTP/TCP.
Экран машины известен только из RTSP M3, поэтому сессия стартует без ядра: `BridgeService.startIccoa` → `onIccoaScreen`
(`CustomVideoMode.fitCar`, хост рабочего стола или AA) → `IccoaSession.bind(core)`. Кнопки машины — `AaBridgeCore.onCarKey`.
Стенд: `pc-headunit/iccoa_hu.py` (роль машины), `stand.ps1 -Iccoa`, вход `cmd iccoa_debug` (только debug/smoke). В логе строки `IC`.
К настоящей машине — по воздуху (Э4): «Для разработчиков» → карточка «ICCOA CarLink (бета)» (PIN с экрана машины или пусто)
→ `BridgeService.ACTION_ICCOA_AIR` (работает и в release, мимо `DebugTransport`) → `startIccoaAir`: `iccoa/IccoaBle` (скан BLE
без фильтра, GATT, CLIENT_INFO → SERVER_INFO с Wi-Fi машины) → `CarNetwork.request(…, bssid)` → шлюз сети = машина →
`startIccoa` с сокетами, привязанными к этой сети. GATT держится до конца сессии, PIN нигде не хранится. Разрешения:
`BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT` (Android 12+), геолокация до Android 12, `ACCESS_LOCAL_NETWORK` на Android 17.
Строки лога: `IC ble`, `IC gatt`, `IC wifi`, `IC air`; правила диагностики `iccoa_*` в `tools/logdiag_rules.json`.

## Стек и сборка

- Один gradle-модуль `:app` (`android/`), minSdk 29, target 37, JDK 17.
- **Без AndroidX и Compose.** `MainActivity : android.app.Activity`, экраны строятся кодом (`ui/Kit.kt`, `ui/Screen.kt`).
  Строки: `res/values` (en), `values-ru`, `values-ar`, `values-fr`, `values-zh-rCN` — правятся вместе. Тексты, которые видит
  ГУ (заглушка моста, ошибки рабочего стола), тоже из ресурсов, не литералами в коде.
- Варианты: `debug`, `release`, `smoke` (buildType: debug с суффиксом `.smoke`, ставится рядом с release).
  Flavors нет. `-Pwlbeta=false` выключает воздух.
- Издания (ADR 0109): без параметра обычный Headswap, `-Pedition=iccoa` (`BuildConfig.ICCOA`), `-Pedition=legacy`
  (`BuildConfig.CARLIFE_ADB`: `AdbLink` принимает 6 сокетов от старой ГУ по `adb forward`, `AdbDiag` пишет в лог её шаги).
- Сертификаты AA (`assets/aa/{hur,jvc}`) в git нет. Задача `syncAaCerts` берёт их из основного checkout, release без них падает.
  Подпись release — `~/.android-keys/headswap-release.properties`.
- Тесты: `cd android; ./gradlew testDebugUnitTest` (JUnit4, `android/app/src/test/...`). Python: `pc-headunit/tests/`,
  `python -X utf8 -m unittest tools/test_logdiag.py`. UI на стенде ГУ (телефон по USB):
  `cd pc-headunit; python -m pytest autotest/scenarios --lang all` — README в `pc-headunit/autotest/`, ADR 0042.

## Пакеты

| Где | Что |
|---|---|
| `$P/` (корень) | Сторона CarLife и сервис. `BridgeService` — оркестратор. `CarLifeSession` — одна сессия с ГУ. `Handshake`, `HuAuth` — рукопожатие и HU_AUTHEN. `Protocol.kt` (`Ch`, `Msg`, `Wire`, `FrameParser`), `Proto.kt` (свой protobuf). `VideoSource` — заглушка до прихода AA. `AppLog`, `CrashLog`. |
| `$P/aa/` | Сторона AA и мозг моста. `AapSession` (TCP+TLS к 5277), `AapMessages` (SDR, каналы), `AaBridge.kt` (`AaBridgeCore` — всё связывание и флаги ГУ; `AaConnector` — переподключение), `BridgeHost` (держит AA между сессиями CarLife). Видео: `AaTranscoder`, `GlRelay`, `FeedQueue`, `IdrSplice`/`IdrIntra`/`RefDecoder`, `SpsCrop`, `VideoMode`, `CarPreset`, `BitratePolicy`, `IdrBitrateCeiling`, `ThermalThrottle`. Звук: `AaAudio`, `MusicResampler`, `Equalizer`, `TtsPreroll`, `NavChannel` (h1318: настройка «Подсказки навигатора» в «Звук и микрофон», три режима VR/TTS/MIX, по умолчанию TTS — ADR 0066, 0071; VR шлёт подсказки в CarLife-канал VR, MIX на рабочем столе оставляет голос в MEDIA; флаг `navVr` в `AaBridgeCore`). Микрофон: `AaMic`, `PhoneMicCapture`. Мета: `AaMeta` (`MetaRelay`). Тач: `TouchPacer`, `TouchDecimator`. Настройки: `AaSettings` (`AaPrefs`). Диагностика: `AaServerCheck`, `AaProbe`. |
| `$P/link/` | Транспорт к ГУ. `CarTransport` + `TransportCaps`, `StreamTransport` (USB и debug-TCP, один поток), `MultiSocketTransport` (воздух, 6 сокетов). `link/bt` — RFCOMM `carlife`, вход в Wi-Fi Direct (`CarlifeBtProbe`, `P2pJoin`). `link/car` — выбранная машина, автостарт по ACL, «Wi-Fi машины» (`CarProfile`, `CarAclReceiver`, `CarNetwork`, `CarLogic`); выбранный способ воздуха `WlMode`/`WlModePrefs`, этап для экрана `CarLifeState.wlStage` (`WlStage`), логика экрана «По воздуху» `WlScreenLogic`. `link/box` — бокс в USB: рукопожатие AA-wireless по RFCOMM (`BoxHandshake`), вход по TCP на адрес бокса (`BoxConnector`), прошивальщик бокса (`BoxFlasher` + чистый `BoxFlashProto`, ADR 0075). `link/wifi` — маяк `HotspotBeacon` (UDP 7999), `HotspotDetect`. `link/diag/WLog` — лог воздуха. |
| `$P/iccoa/` | Ядро ICCOA CarLink на чистой JVM, без сокетов и Android (ADR 0108; перенос из FT, Apache-2.0, см. `NOTICE`). `IccoaFrame` (кадр 20 Б, CRC-16/ARC, AES-GCM-конверты), `IccoaAuth` (P-256, HMAC от PIN, быстрый вход по ключу машины), `IccoaRtsp` (WFD-источник, экран машины из M3), `IccoaTs` (TS + RTP PT33 + RFC 4571, очередь с выбросом GOP), `IccoaUibc` (тач и кнопки JSON), `IccoaControl` (heartbeat, порты, конфиг, плеер) — без сокетов и Android. `IccoaSession` (сокеты, оркестрация, заглушка, энкодеры), `IccoaTrust` (свой ключ, MAC для BLE и ключи машин, prefs `iccoa_trust` вне бэкапа), `IccoaAacEncoder`. Подъём по воздуху: `IccoaBleInfo` (чистая: отбор машины в эфире, CLIENT_INFO, сборка SERVER_INFO), `IccoaBle` (скан и GATT). |
| `$P/ui/` | Экраны (`HomeScreen` с кнопкой помощи (?), `OnboardingScreen`, `SettingsScreen`, `DevScreen`, `DiagScreen`, `KnownScreen`, `FaqScreen`, `CarChooser`), чистая логика (`HeadswapState`/`HomeLogic`, `Readiness`), `LogShare` (zip логов). |
| `$P/carapp/` | Свой хост Car App Library для навигатора рабочего стола (ADR 0021). `CarAppCatalog` (поиск по CarAppService + NAVIGATION), `CarAppSession` (одна сессия: bind → handshake → create/start/resume, поверхность, области, Trip → `aa/DesktopNavHints`), `CarAppHost` (фасад для лаунчера), `CarUiMapper` + `CarUi` (шаблоны → модель для Compose), `CarAppLogic` (чистая: области, dpi, вердикты). Шаблоны рисует `launcher/NavHostUi.kt`. |
| `$P/diag/` | `LogDiag` — Kotlin-порт `tools/logdiag.py`, те же правила. `KnownIssues` — известные проблемы телефона и машины без лога (ключ `known` того же JSON, факты окружения + последняя ГУ из `AaPrefs`), FAQ — ключ `faq`. ADR 0103. |
| `$P/update/` | `UpdateLogic` (GitHub releases/latest, чистая), `Updater` (скачать, SHA-256, PackageInstaller). ADR 0012. |
| `src/debug`, `src/release` | `DebugTransport.kt`: в debug — TCP к эмулятору ГУ, в release — заглушка. |
| `pc-headunit/` | Python. `hu.py` — AA-ГУ для ПК (эталоны `golden.txt` для тестов). `carlife_hu.py` — эмулятор ГУ CarLife для проверки моста. `iccoa_hu.py` + `iccoa_wire.py` — эмулятор машины ICCOA. `stand.ps1` — стенд одной командой (smoke на телефоне + окно ГУ; `-PrepareOnly` — только подготовка телефона). `autotest/` — автотесты UI без LLM: `Stand` (тапы, кнопки ГУ, OCR Windows, сравнение с эталонами `refs/<hu>-<W>x<H>/<язык>/`), `strings.py` (строки по ключам из `res/values*`), сценарии pytest в `autotest/scenarios`. |
| `tools/` | `logdiag.py` + `logdiag_rules.json` (причина обрыва по логу; ключи `known` и `faq` — база экрана «Известное» и частые вопросы, их читает только приложение), `logdigest.py` (сводка лога). |

Три файла-ядра большие: `AaBridge.kt` (~3700 строк), `CarLifeSession.kt` (~1500), `BridgeService.kt` (~1100).
Читать по нужной функции, не целиком.

## Поток данных

**1. Старт.** USB: ГУ переводит телефон в аксессуар Baidu/CarLife → `USB_ACCESSORY_ATTACHED` в `MainActivity` →
`Actions.scan` → разрешение → `BridgeService.onStartCommand` → `command()` → `startSession(StreamTransport.fromPfd(...))`.
Воздух: кнопка (`ACTION_WIFI_B`), ACL выбранной машины (`CarAclReceiver` → `ACTION_WIFI_B_AUTO`) или открытие приложения без живого сервиса при машине рядом по BT (`CarAutoStart.onOpen` + `CarBtState.check`; после force stop ACL не приходит) → `startWifiB` → `startTcp6`.
Бокс: ACL выбранного бокса или открытие приложения без живого сервиса (`CarAutoStart.onOpen` из `MainActivity.onResume`; после force stop ACL не приходит) (оба - `ACTION_BOX_AUTO`) или сразу после выбора (`ACTION_BOX`) → `BoxConnector`.
Прошивка бокса (экран «По воздуху» → «Бокс в USB», пока бокс не прошит или нужен откат): `BoxFlasher` (синглтон, одна нить, поля `step`/`progress`/`boxName`/`wrong`,
экран опрашивает их в tick) качает `.swu` с GitHub pre-release `smartbox-fw-1` в `cacheDir/boxfw` (размер и md5 зашиты в `BoxFlashProto`), входит в Wi-Fi бокса через
`WifiNetworkSpecifier` (без `bindProcessToNetwork`; варианты сети `APS` — «Wireless»/12345678, «smartBox»/88888888: по скану, иначе по очереди, ADR 0102), спрашивает `getversion` (нужны `custom`=suding и `platform` из `BoxFlashProto.CHIPS`: AK3918AN или AX1800M; прошивки качаются под оба чипа, нужная выбирается по ответу, ADR 0094), по подтверждению льёт куски в `downfile.cgi`,
зовёт `submition.cgi` и `reboot.cgi`, ждёт возврата бокса. Флаг `WlModePrefs.boxFlashed` (+ `boxFlashedName`) задаёт ряд экрана: А (не прошит) / Б (прошит, не выбран) / В (выбран);
«Забыть» и смена режима его не сбрасывают, запомненный в режиме BOX бокс считается прошитым. Панель бокса - http, разрешено в `network_security_config.xml` только для 192.168.1.101.
Кабель побеждает воздух. После обрыва кабеля при машине рядом по BT — переход на воздух через 3 с. Хотспот телефона мост сам не поднимает.

**2. Транспорт воздуха.** Телефон слушает 6 портов (CMD 7240, VIDEO 8240, MEDIA 9240, TTS 9241, VR 9242, TOUCH 9340),
ГУ подключается клиентом. Как телефон и ГУ оказываются в одной сети:
(a) BT RFCOMM `carlife` + вход в P2P-группу ГУ (Mazda G6S); (b) хотспот телефона + маяк `HotspotBeacon`;
(c) «Wi-Fi машины» — телефон входит в сеть ГУ (`CarNetwork`, VW). Если он уже в подсети прошлой сессии,
сеть держим без specifier: второе подключение меняет MAC и ГУ заводит новый девайс (ADR 0053). Мгновенный отказ «сети нет»
у уже знакомой сети повторяем через 5, 10, дальше 20 с (`CarNetPolicy.retryMs`, ADR 0079); (d) «бокс в USB» — адаптер в порту машины
показывает себя Bluetooth-устройством; телефон делает рукопожатие AA-wireless по RFCOMM, входит в Wi-Fi бокса и подключается
по TCP (`link/box`). Человек один раз выбирает способ из четырёх (a–d, в настройках «По воздуху», `WlMode`); бокс выбирается
как Bluetooth-устройство, как машина в (a) и (c): в (c) она нужна только для автостарта (ADR 0106). ADR 0014, 0070.

**3. Сессия CarLife** (`CarLifeSession.onCmd`):
HU_PROTOCOL_VERSION → стартовая пачка (`Handshake.startBatch`) → HU_INFO и STATISTIC_INFO (тут определяется ГУ, см. ниже) →
HU_AUTHEN → `HuAuth` → FEATURE_CONFIG (AUDIO_TRANSMISSION_MODE=1 — звук по BT, по USB не шлём) →
VIDEO_ENCODER_INIT (размер берём из видео-режима, а не у ГУ; размер ГУ только запоминаем в lastHuW/H, «Видео» и главный показывают его и предупреждают о несовпадении, ADR 0100) → START
(нет за 1,5 с — стартуем сами) → PAUSE/START/RESET по ходу → MD_EXIT.

**4. Сторона AA** (`BridgeService.createHost` → `AaConnector` → `AapSession`): TCP 127.0.0.1:5277 → VERSION → TLS
(сертификаты jvc/hur) → AUTH_COMPLETE → SDR (`head_unit_make/model` всегда «Google / Desktop Head Unit», выбранная марка машины — только в поле `make`; ADR 0015) → каналы
CONTROL0, SENSOR1, VIDEO2, INPUT3, SPEECH4, SYSTEM5, MEDIA6, MIC7, BT8, MEDIA_PLAYBACK9, NAVIGATION10.
Закрытие всегда ByeBye → shutdownOutput → дочитать EOF → close.

**5. Видео** (`AaBridgeCore.onFrame` → `aaFrame`):
- *Перекодирование* (включается вручную, ADR 0004): `feedTranscoder` → `AaTranscoder` (декодер → `GlRelay` → энкодер,
  повтор кадра каждые 100 мс, нить `aa-trans-feed` через `FeedQueue` — ADR 0011) → `onEncoderFrame` → ГУ.
- *Прямой проброс* (по умолчанию с 3.0, ADR 0018): `passthroughFrame`; поля режет `SpsCrop` правкой SPS; раз в 2 с свой IDR (`IdrSplice`, ADR 0005; выключается галкой для разработчиков `AaPrefs.ownIdr`).
- *Свой IDR* (`IdrSplice`) перед отправкой смотрит `link.videoStats()`: при бэклоге > 200 мс или очереди > 10
  кадров IDR откладывается; при отказе `sendVideo` пауза растёт (10/20/30 с) и вставка продолжает пробовать,
  без выключения до конца сессии (ADR 0039).
- В ГУ: `CarLifeSession.sendVideo` → `AnnexB.fixSps` → `sendVideoData`. Очередь переполнилась (>30 кадров или
  ~500 мс) — кадры выбрасываются до следующего IDR.
- *Очередь в USB* (`StreamTransport`): видео в своей очереди, всё остальное (звук, команды, тач) писатель берёт
  первым. `MEDIA_DATA`, пролежавший дольше 300 мс, при записи выбрасывается; тумблер «Выбрасывать опоздавший звук» в «Для разработчиков» (`dropStaleMedia`, с h1751 по умолчанию выкл.) включает дроп; выключенный — счётный лимит `MAX_AUDIO_QUEUE`. Раз в секунду строка лога «звук: за … мс»
  (`AudioWriteStats`). ADR 0088.
- *Задержка видео при воспроизведении* (лаунчер, ADR 0088): пока приложение в слоте app играет
  (`DesktopMediaMeta.videoPlaying`) и экран не трогают 2,5 с, `onEncoderFrame` придерживает кадры в `VideoHold`
  на `AaPrefs.videoDelayMs` (500 мс). Касание или конец воспроизведения — линия сбрасывается, запрашивается IDR.
- *Свой лаунчер*: телефон кодирует Surface один раз; у пресетов CR-V 2026 потолок битрейта — `VideoGeometry.bitrate`
  (WIDE_HD 6 Мбит/с) и на Wi-Fi старт с потолка без подъёма; у остальных машин прежняя политика 8 Мбит/с (ADR 0039).
- Где решается «проброс или перекодирование» — в четырёх местах: `AaPrefs.transcode`, `VideoGeometry.effective()`,
  `BridgeService.startSession` (режим не кропается — принудительно перекодирование), рантайм-флаги ГУ (Pioneer, Mobis; `onHuStatistic` принуждает перекодирование для LGE Pivi и по тумблеру «Лимит кадра 15 КБ»).

**6. Звук.** AA MEDIA(6) → CarLife MEDIA(3), AA SPEECH(4) → CarLife TTS(4), SYSTEM(5) не пересылается.
Музыка 48 кГц стерео (ресэмпл `MusicResampler` для 44,1/32/24/22), TTS 16 кГц моно. Порядок как у Baidu:
перед TTS MODULE_STATUS NAVI=1, TTS_STOP с задержкой 1,5 с.

**7. Микрофон.** ГУ шлёт VR_MIC_DATA (PCM16 16 кГц) → `AaMicRouter` → `AapSession.sendMicPcm`.
Режим car/phone/auto (auto: при тишине от ГУ 2 с — микрофон телефона).

**8. Тач.** `CarLifeSession.onTouch` → `AaBridgeCore.onCarlifeTouch` → `TouchDecimator` → `dispatchTouch` →
`VideoGeometry.mapTouch` → `AapSession.sendTouch`. Кнопки руля — `onCarlifeHardKey`.
На рабочем столе перед прореживателем стоит `VolumeSwipe`: два пальца у правого края двигают громкость медиа
телефона (`DesktopMedia.adjustVolume`), на Vezel всегда, иначе по `AaPrefs.volumeSwipe` (ADR 0038).
За ним `RailSwipe`: один палец, горизонтальный свайп из коридора 10–35% (возврат 0–35%) × 30–70% кадра прячет/возвращает левую рейку
лаунчера (`DesktopKeys.Rail` → `LauncherModel.railHidden`); касание не задерживается, CANCEL после опознания (ADR 0062).

**9. Навигация и приборка.** AA NAVIGATION(10) → `MetaRelay` → `sendNaviTurn` (NAVI_NEXT_TURN_INFO), только после
подписки ГУ. Honda: `HondaClusterRoad` ужимает название улицы под приборку.

**10. Метаданные медиа.** AA MEDIA_PLAYBACK(9) → `MetaRelay` → `sendMediaInfo` (обложка JPEG < 30 КБ).

**11. Конец.** Обрыв USB/EOF → `BridgeService.onSessionClosed` → `BridgeHost` держит AA живой 8 с и отдаёт её новой сессии.

## Обходы под конкретные ГУ

Правило: обход включается только на том ГУ, где найден, флагом (ADR 0006). Исключение из `CLAUDE.md`: фиксы по марке
действуют на все модели и каналы марки (Honda определяется по префиксу канала 2077/2083).

ГУ определяется в `AaBridgeCore.onHuInfo` (manufacturer/model/product/board из HU_INFO) и `onHuStatistic`
(`STATISTIC_INFO.channel` — по сути прошивка ГУ). Флаги — `@Volatile var hu*` в `AaBridgeCore`, константы каналов
в его companion.

| Флаг | ГУ | Что делает |
|---|---|---|
| `huDesayG6S` | Mazda CX-5 Desay G6S, ch 20622116 | без маршрутного NAVI=1; на PAUSE пустой VIDEO_DATA (USB) / heartbeat (воздух) |
| `huHonda` | ch 2077xxxx/2083xxxx | roadName под приборку, ждать подписку, перевзвод NAVI |
| `huVw20082120` | ch 20082120/22/34/41/14, 21290002 | **по смыслу «heartbeat на PAUSE каждые 100 мс»**, имя историческое (ADR 0007); переопределяется в «Для разработчиков» (`PauseHeartbeat`, ADR 0085) |
| `huIdleVideoHeartbeat` | 20082114, 21290002 | heartbeat и без PAUSE после 1 с без кадров |
| `huVwCns2Delphi` | 20082114 | речь в канал VR, пейсер тача, свои кнопки звонка |
| `huNavInMedia` | 20022191 (Hyundai Elantra, плата «IX35») | TTS не играет: речь AA подмешивается в MEDIA через `NavMediaMixer`, без музыки уходит как MEDIA сама; при MUSIC=0 — TTS (ADR 0093) |
| `huVwCns3_20082122` | 20082122 (Tharu XR) | вместе с Delphi (`huReportsCalls`): по флажку «Сообщать ГУ о звонках» MODULE_STATUS PHONE + TELE_STATE и пауза MEDIA (ADR 0045) |
| `huVwBt1420` | «VW BT 1420» | воздух: heartbeat на PAUSE, тёплое возобновление |
| `huVw20082138` | VW ID (20082138, 20082128+«VW BT 9491», пресет ID. UNYX) | потолок битрейта по IDR (ADR 0008) |
| `huHyundaiCn7` | product `wp_cn7cpe_cn` | музыка 32 кГц; рабочий стол после HFP-звонка ждёт MUSIC=1 от ГУ до 5 с (`BT_HFP_INDICATION`, ADR 0044); на FRAME_RATE_CHANGE (после камеры) следующий IDR с SPS/PPS, заглушка рабочего стола с SPS энкодера (ADR 0059) |
| `huToyotaDesay` | Toyota Desay G6SA, ch 21050015/16/23 | после нашей паузы на MUSIC=0 (звонок) play по MUSIC=1 от ГУ, как Mazda G6S/Vezel (ADR 0057) |
| `huPioneerRm56` | Pioneer RM56E8B | перекодирование, 800 кбит/с, ≤10 fps, музыка 22 кГц |
| `huMazda20622111` | ch 20622111 | VIDEO_DATA ≤ 15000 Б, 1,5 Мбит/с, обложка ≤ 12 КБ (ADR 0009) |
| `huSemidriveX9` | Honda CR-V 6 SEMIDRIVE X9, ch 21580005 | MEDIA_INFO повторяется через 0,7 с, обложка ≤ 16 КБ (ADR 0067) |
| `huHonda20772122` | Honda XR-V 2022, ch 20772122 | потолок 6 Мбит/с, срез потолка по IDR > 450 КБ (ADR 0056); IDR > 580 КБ в ГУ не шлём (`IdrSizeGuard`), QP I-кадра ≥ 30, пол 1,5 Мбит/с, выученный потолок до конца процесса (ADR 0069) |
| `huBonAuto20362105` | Bon-Auto (Outlander), ch 20362105 | как Mazda: VIDEO_DATA ≤ 15000 Б, обложка ≤ 12 КБ; потолок 1 Мбит/с (ADR 0047) |
| `huLgePivi21110001` | LGE Pivi (Range Rover Evoque), ch 21110001, h582/h1721; также тумблер «Лимит кадра 15 КБ» в «Для разработчиков» (`AaPrefs.frameLimit15k`) | кадр > 15000 Б выбрасывается (ждём IDR), принудительное перекодирование, потолок 500 кбит/с с автоснижением ×0,7 до 150 кбит/с, iqpmin 46 (ADR 0092) |
| `huMobisNx4c` | board/model CCNC, ch 20022188 | «режим Baidu»: AOA одним write, 20 fps, свой потолок IDR |

**Добавить ГУ:**
1. Константа канала/имени в companion `AaBridgeCore`.
2. `@Volatile var huXxx` с `private set` рядом с остальными.
3. **Сброс в `attach()`.** `AaBridgeCore` живёт дольше сессии CarLife (grace 8 с), без сброса флаг утечёт на следующую ГУ.
4. Установка в `onHuInfo`/`onHuStatistic`.
5. Поведение — в `CarLifeSession` (потолки, нарезка, heartbeat) или в ядре.
6. Тест в `aa/AaBridgeTest.kt`.
7. По желанию пресет `CarPreset` и строки en/ru.

Пресеты разрешений — enum `VideoMode` (R720 по умолчанию, R800, R1024, R1080, WIDE*, WIDE_2_1, WIDE_640, WIDE_976).
Машины — enum `CarPreset`: выбор разом пишет transcode/videoMode/DPI/fps/musicRate. **Enum хранятся в prefs по имени —
не переименовывать.**

## Логи

- `AppLog`: logcat `Headswap` + файл `headswap-<дата>.log` в external files. `AppLog.msg` пишет `RX|TX <КАНАЛ> 0x… ИМЯ len=…`.
  Hexdump (`outer:`, `RAW rx`) и SLEEPDIAG только при «Расширенном логировании» (`AaPrefs.verboseLog`); без него файл режется по 4 МиБ,
  на диске остаются свежие логи на 20 МБ (ADR 0099).
  `WLog`: строки `WL <фаза> <событие> k=v`. `CrashLog`: краши и причины прошлых смертей процесса (`low_memory`).
- Отчёт пользователя — zip из `LogShare` (`device.txt`, свежие логи на 20 МБ, в расширенном режиме до 5, каждый до 4 МиБ с конца, `wireless.log`). Где брать полные логи — память `headswap-logs`.
- Ориентиры в логе: `== USB_ACCESSORY_ATTACHED`, `сессия: старт`, `== РЕЗЮМЕ СЕССИИ (N с, причина: …)`, `== HU_INFO:`,
  `== STATISTIC_INFO:`, `== ГУ ПРОСИТ РАЗРЕШЕНИЕ`, `VIDEO_ENCODER_PAUSE`, `шлю пустой VIDEO_HEARTBEAT`, `BRIDGE IDR -> CarLife`,
  `AA сессия установлена`, `AA нет VERSION_RESPONSE`, `EOF (ГУ закрыла сокет)`. EIO — системный текст IOException из
  `StreamTransport` («ошибка чтения/записи: …»).
- На старте каждой сессии `SettingsDump` пишет все SharedPreferences приложения: строка `НАСТРОЙКИ <файл>: ключ=значение, …`
  на файл; ключа нет — значение по умолчанию. Видео отдельной строкой всегда, с умолчаниями: `НАСТРОЙКИ видео: videoMode=…,
  customRes=…, transcode=…, итог=…`. Ключи с pass/ssid/token/nonce пишутся как `(задан)`/`(пусто)`; `crashlog`, `diag_feedback`
  и `update` пропускаются (h1806).
- **Разбор лога начинать с `tools/logdiag.py`**, потом `logdigest.py`. Правила общие с приложением (`tools/logdiag_rules.json`
  → assets через `copyLogdiagRules`). **Формат строк лога — контракт:** поменял строку — поправь маркеры в JSON (ADR 0016).
  Новая причина = правило в JSON + кейс в `tools/logdiag_cases/` из реального лога; Python и Kotlin дают одинаковый
  результат (`tools/test_logdiag.py`, `diag/LogDiagTest.kt`).

## Инварианты (не ломать)

- **Сервер AA 5277 одноразовый.** Грязный обрыв или голый TCP connect/close его глушат, перезапустить его приложение не может.
  Закрывать только через ByeBye; новую AA-сессию — после полного закрытия старой; живую AA не рвать из-за смены режима/DPI
  (новый режим — после ручного перезапуска сервера). `AaServerCheck`/`AaProbe` не запускать при живом мосте. Теневая AA
  перед новым подключением к 5277 ждёт конца прошлой сессии (`AaShadowNav.awaitStopped`). ADR 0003.
- **Потеряли видеокадр — P-кадры не слать**, ждать IDR (запрос IDR не чаще раза в 1,5 с).
- **Весь H.264 в ГУ — через `AnnexB.fixSps`**: SPS от Exynos ГУ не принимают.
- **CAR_DATA_START не слать вслепую.** В коде его сейчас нет вообще; слепой START вешал видео на Vezel. Только по RSP
  и только объявленным модулям (ADR 0010).
- **Пакеты в ГУ ≤ 16 КиБ** (`Wire.CHUNK`), у части ГУ ещё меньше (ADR 0009).
- **Флаги `hu*` сбрасываются в `attach()`.**
- **Состояние `BridgeService` трогает только главная нить**, колбэки с других нитей — через `main.post`.
- Кроп-режимы в пробросе работают только через SPS-кроп (`spsCropable`), иначе откат на R720.
- **Окно приложения запускается, только когда его слой показали в этом подключении.** Текстура прошлого рабочего стола
  (`EmbedSlot.textureDisplay`) не годится: по ней стартовали приложения скрытых слоёв (h2001). ADR 0104.
- **Свой хост Car App: visible ≠ stable** (иначе 2ГИС прячет лимит, камеры, мини-карту), одна полноэкранная поверхность
  с вырезкой, сначала onSurfaceDestroyed, потом отвязка. ADR 0021. В хост идёт только навигатор с включёнными
  «Подсказками на приборке», иначе окном; теневая AA - тоже только при них. ADR 0028.
- **Хосту нужен свой `android.car.permission.TEMPLATE_RENDERER`** в манифесте (объявить и запросить), иначе навигаторы
  со списком хостов (Яндекс) отвечают «Unknown host» на рукопожатии. ADR 0022.
- **Android 17: экран рабочего стола создаёт shell-хост VirtualDevice** (`dex/VdmHostMain`, uid 2000) через
  `VdmHostLink`; без хоста экран уходит в группу 0 и гаснет с телефоном. Хост живёт в группе adbd и гибнет при каждой смене
  USB-режима; `VdmHostRestart` поднимает его через свою беспроводную отладку, для этого на 17 нужна «Отладка по USB» (требуем только на Samsung). ADR 0033.
  На Android 16 хост включается вручную тумблером в «Для разработчиков» на любом телефоне (`VdmHostPolicy.optInAvailable`, ADR 0074).
  Смерть хоста при открытом столе: `VdmHostLink` помнит потерянные дисплеи, `requireTrustedDisplay`/`resize` кидают
  `VdmHostLink.HOST_RESTARTING`, на vivo и Samsung (`VdmHostRestart.restartsAdbdOnUsb`, h1525) `DelegatedDexConnector.failureKind` даёт `VDM_HOST_RESTARTING` (без проверок USB/экрана в `canRecoverDesktop`), `DesktopRecoveryPolicy` (бюджет
  2 попытки, после 30 с жизни стола заново) пересоздаёт стол; новый дисплей ждёт хост (`awaitHost`), на ГУ «Восстанавливаю рабочий стол…» (`desk_ph_recovering`). ADR 0083.
  Смерть процесса `:delegated` (`HELPER_UNAVAILABLE`, HyperOS убивает его при нехватке памяти) восстанавливается на любом
  транспорте при включённом и разблокированном экране; аксессуар проверяется только у `USB_AOA` (ADR 0083, дополнение 12.12).
  Первого кадра нет 30 с (`NO_FIRST_FRAME`) - восстановление на тех же условиях; пока ГУ держит видео на PAUSE
  (`AaBridgeCore.videoPaused`, JLR шлёт её сразу после START), отсчёт стоит (ADR 0083, дополнение 24.12, h1867).
- **Активация рабочего стола живёт в главном процессе** (`DelegatedDesktopInstrumentation`): процесс убит — активации нет.
  Сам стол — в процессе `:delegated` (`DelegatedDesktopService`), коннектор биндится с `BIND_IMPORTANT | BIND_ABOVE_CLIENT`:
  без них HyperOS держала его в cached (adj 705) и убивала при нехватке памяти посреди сессии.
  Против смахивания — «Скрыть Headswap из Недавних» (ADR 0072). «Восстанавливать активацию»: `PhoneActivation.maybeAutoReactivate`
  из `MainActivity.onResume`, без кода, не чаще раза в 5 минут; после активации с телефона `VdmHostRestart.pinAfterActivation`
  закрепляет 5555 на любом бренде (ADR 0073).
- Пароли, SSID, ключи в лог не пишутся. Логи пользователей в репо не класть: репо публичный.
- **Входящие кадры от ГУ ≤ `Wire.MAX_RX_LEN` (1 МиБ):** длина из заголовка аллоцируется сразу, больше — разрыв.
- **Отладочные команды `cmd` в `MainActivity` работают только в debug/smoke**, в release — allowlist `MainActivity.RELEASE_CMDS`
  (команды, которые приложение шлёт само себе). ADR 0064.

## Симптом → куда смотреть

| Симптом | Куда |
|---|---|
| EIO через секунды после PAUSE | heartbeat на PAUSE: `CarLifeSession.pauseHeartbeat`, флаг `huVw20082120`, настройка `PauseHeartbeat`; ADR 0007, 0085 |
| «Подключено», картинка замерла, помогает только передёрнуть кабель | ГУ перестала читать USB: `StreamTransport.checkWriteStall` закрывает сессию через 15 с, в логе `запись в ГУ висит`; ADR 0085 |
| ГУ перестаёт читать USB через 1–2 с после `NAVI_NEXT_TURN_INFO` (Toyota Desay, кольцо) | код манёвра: на `huToyotaDesay` кольцо (9, 10) уходит как «направо» — `AaMeta.toyotaDesayTurn` в `CarLifeSession.sendNaviTurn`. Вес иконки ни при чём; настройка `NaviIconCap` («Лимит иконки поворота») осталась для проб; ADR 0107 |
| EIO или EOF сразу после крупного IDR | `IdrBitrateCeiling`, потолки по каналу; ADR 0008. Для ГУ без своего флага — настройка `IdrCap` («Для разработчиков» › «Лимит веса ключевого кадра»): `IdrSizeGuard` + `CarLifeSession.idrCapKeyFrame`, в логе `IDR cap:`; ADR 0086 |
| Рабочий стол: кнопка голоса молчит / Алиса не в панели | `AaBridgeCore.phoneAssistant` → `DesktopKeys.voice` → `LauncherActions.toggleAssistant`, слот `EmbedHost.alice`; запасной `dex/PhoneAssistant`; в логе `ASSIST`, `EMBED alice`; ADR 0026 |
| Маршрут от Алисы не в плитке / висит на телефоне | `LauncherActions.assistantOpened`, `carapp/RouteIntent`, `CarAppSession.newIntent` (повторный getTemplate), `PhoneAssistant.closePhoneTasks`; в логе `ASSIST маршрут`, `CARAPP onNewIntent`; ADR 0026 |
| Машинный вид навигатора: микрофон / руль не ищут, плашка «Голосовой поиск недоступен» | `LauncherActions.toggleAssistant` (`carNavVisible`), `launcher/VoiceSearch` (SpeechRecognizer → `CarAppHost.newIntent` NAVIGATE `geo:0,0?q=`), `VoiceSearchPill` в `AliceVoiceUi`; в логе `VOICE поиск`, `CARAPP onNewIntent`; ADR 0090 |
| Плеер над навигатором: нет плашки / не там / кнопки жмут карту | `launcher/NavPlayerPlateUi.kt` (слой над `EmbedLayers`, под шторкой уведомлений), `NavPlayerPlate` в `LauncherLogic` (видимость, место по умолчанию, доли перетаскивания), место по пакету `nav_player_pos:<pkg>` (на хосте Car App `<pkg>@car`) в `LauncherPrefs`, опрос `MusicPolling`; на паузе не сворачивается; на хосте Car App - только экран маршрута, мера и место над прибытием из `CarNavPlate` (`NavHostUi.kt`); ADR 0063, 0068 |
| «Алиса только голосом»: молчит на блокировке / плашка врёт | `LauncherActions.voiceOnly` (скрытый слот `alice`, слой 1×1, `assistantHidden`), `PhoneAssistant.watch` (перенос MainActivity Яндекса), `launcher/AliceVoice` (состояния по микрофону, речи и `DesktopAudioState.level`), `AliceVoiceUi`; в логе `ASSIST скрытая`, `ASSIST плашка`; ADR 0034 |
| Civic 20772104, звук по BT: музыка перебивает скрытую Алису / Алисы не слышно | `DesktopKeys.voiceShortHold` (только канал 20772104 + realme RMX3921), `launcher/VoiceHold` (VR=0 через 0,5 с), `MusicGuard`, `AliceAudio` (`dump audio`), `AliceTalk`; в логе `ASSIST значок голоса`, `страж музыки`, `разговор окончен`; ADR 0087; конец разговора по фокусу при звуке по BT — на всех ГУ (`DesktopKeys.voiceFocusTrack`), ADR 0089 |
| Gemini голосом: молчит / маршрут или музыка не туда | `LauncherActions.voiceOnly` (`gemini()`: нет Яндекса → KEYCODE_VOICE_ASSIST через `DesktopKeys.injectKey`), `PhoneAssistant.watchPhone` (Google Карты → `RouteIntent.googleMapsDir`, YouTube Music → `musicFromGemini`), голос USAGE_ASSISTANT в `DesktopAudioLoopback`; в логе `ASSIST Gemini`, `ASSIST YouTube Music`, `ASSIST маршрут`; ADR 0035 |
| Рабочий стол: голос навигатора лаунчера смешан с музыкой / крутилка ГУ не отдельно (h1318) | `DesktopAudioLoopback` (два микса одной политики: медиа без навигаторов и звук приложений-навигаторов по uid (`NavigatorPick.KNOWN`+`KNOWN_ZH`; Яндекс говорит как USAGE_MEDIA, не NAVIGATION_GUIDANCE); нет nav-микса → один как раньше, `navRecord` = null; при `NavChannel.MIX` nav-микс не открывается (`withNav = false`), голос в MEDIA, как в 4.3.0, ADR 0071), Яндекс Про (`ru.yandex.taximeter`, `AaPrefs.proToNav`) тоже в nav-миксе, при `proGain` ≠ 100 — третьим миксом, `NavProMix` подмешивает его с усилением, ADR 0098; нить `headswap-nav-audio` в `DesktopAudioCapture.runNav` → (`NavProMix`) → `NavPcmDownmix` (стерео 48 кГц → моно 16 кГц) → `core.onAudio*(CH_AUDIO_SPEECH)` → `navChannelProvider` (VR/TTS), `desktopVoiceStatus` держит VR=1 панели Алисы; в логе `DESKTOP h1318`, `BRIDGE h1318` |
| USB встаёт после большого пакета | нарезка `Wire.CHUNK`, `huMazda20622111`, `huBonAuto20362105`; ADR 0009, 0047 |
| USB рвётся через ~12 с, перед этим кадр > 16 КиБ и слив 0 | тумблер «Лимит кадра 15 КБ» / флаг `huLgePivi21110001`; ADR 0092 |
| Чёрный экран после камеры заднего хода | свой IDR (`IdrSplice`); ADR 0005 |
| Поля, растянуто, не тот размер | `VideoMode`, `SpsCrop`, VIDEO_ENCODER_INIT в логе |
| AA не подключается, `нет VERSION_RESPONSE` | сервер 5277 заглох: ADR 0003; база кейсов (память `hu/`) |
| Бокс в USB не подключается / «Нет Wi-Fi бокса» | `BoxConnector` (перед RFCOMM до 15 с ждёт HFP бокса, `box-hfp`, ADR 0095; рукопожатие `BoxHandshake`, прямой TCP с повтором 30 с, перевзвод после сессии 2 с и после неудачи 10 с), `WlStage.NO_LINK`; в логе `box-*`; ADR 0070 |
| Прошивка бокса не идёт / «Бокс не подходит» / «Бокс не вернулся» | `BoxFlasher` (шаги `Step`), `BoxFlashProto` (проверка `getversion`, имена кусков), лог `box-flash-*`; ADR 0075 |
| Обрывы по воздуху | `MultiSocketTransport`, `P2pJoin`, `CarNetwork`, строки `WL`; VPN рвёт сокеты |
| Звук молчит / приглушён | `AaAudio`, AUDIO_TRANSMISSION_MODE, TTS_STOP; источник на ГУ |
| Рабочий стол: после выключения машины / выдёргивания шнура музыка пару секунд играет в телефоне | пауза при обрыве `dex/DesktopMusicPlayback.linkClosed` (до снятия захвата, USB и Wi-Fi tcp6) и `physicalDetach` (USB detach), допуск `DesktopMusicUsbLink.pauseOnClose`, play после реконнекта `DesktopMusicResumePolicy`; в логе `DESKTOP MUSIC: paused current session on …` / `no pause on … (причина)`; ADR 0061 |
| Звук по BT (AA или рабочий стол): музыка не встаёт на паузу на помощнике / подсказке VR | `aa/AssistantMusicHold` в `AaBridgeCore.assistantActive` (микрофон AA, `AliceVoice.onActive`) и `onPhoneSpeech` (`AudioDiag.onSpeech`), «через Headswap» — `audioViaHuProvider`; в логе `BRIDGE … звук не через Headswap`, `BRIDGE голос договорил`, `AUDIO плееры`; ADR 0077 |
| Нет подсказок на приборке | подписка ГУ, `MetaRelay.sendNaviTurn`, `HondaClusterRoad` |
| Текст на ГУ не на языке интерфейса | заглушка: `DelegatedDexConnector.text()` (`desk_ph_*`, `desk_err_*`), режим AA — тексты `AaBridgeCore` из `BridgeService` (`aa_ph_*`); язык — `AppLocale` |
| Автотест стенда падает | `out/autotest-*/<язык>/`: `steps/`, `fail/*-diff.png`, `actions.log`; «обрезан многоточием» — баг вёрстки; README `pc-headunit/autotest` |
| Главный: стекло/сплошной не там, карточка «Телефон» не так рисует звонок | `LauncherModel.railStyle` (настройка «Стиль») → `homeGlassStyle`; `PhoneCard.kt` (`phoneSurface`, `homeGlass`, `homeGlassEdge`, `homeGlassPanel`), `HomeScreen.QuickAppsCard`, шторка `NotificationsUi`, строка статуса `LauncherRoot`; обои под стеклом - `WallpaperLayer` (следующая строка), ADR 0052; ADR 0049 |
| В «Телефоне» нет имени звонящего / номер виден при «Скрывать номера» | `LauncherModel.hideCaller` (pref `hide_caller`, «Система») → `PhoneCard.phoneView` подменяет `name`; «Вызовы» не трогает; ADR 0065 |
| Клавиатура на ГУ разделена пополам | плотность рабочего стола `DesktopGeometryPolicy.density` (короткая сторона < 600 dp), ADR 0023 |
| Навигатор или приложение из «Слоёв» само запускается при подключении, хотя выбран другой слой | `EmbedHost.reconcileInternal` / `adoptable`: текстура слота с прошлого дисплея; в логе `EMBED nav: запуск` сразу после подключения (h2001) |
| Главный: не та раскладка, плашка не листается «Слоями», ⇄ не там | prefs `home_layout`/`card_view`/`small_view` → `LauncherModel.tiles`, что листают «Слои» - prefs `layer_list` (`Layer`/`LayerList` в `HomeTilesLogic.kt`, настройки «Экран» → `LayersCard` и выбор по «+» `LayerPickerScreen` в `LayersUi.kt`; приложение плашки - prefs `tile_app`, окно по `appCardRect`, ADR 0030), правила в `HomeTilesLogic`, окна плашек в `EmbedUi.EmbedLayers` (плашка-приложение - слот app по `appCardRect`), ⇄ и «Слои» ленты - `HomeTileButtons`, ADR 0027 |
| Рейка: стекло/сплошная, линза навигации не там, повторный тап навигатора, «Вид», формат даты | prefs `rail_style` (`RailStyle`) → `LauncherModel.railStyle`, `Rail(glass)`/`NavLens`/`glassRail` в `LauncherRoot.kt`, геометрия линзы и черты - `LauncherSpec.lensCenterY`/`dividerY`; в портрете - `BottomRail(glass)`/`glassBottom` (ADR 0054); повторный тап навигатора - `LauncherActions.openNavigator` (на весь экран → домой); «Вид» - `SettingsPage.LOOK` (`LookRow`/`Segmented`), 12 ч (`clock_12h`) и дата `date_mdy` - в «Вид › Часы» (`SettingsPage.CLOCK`) → `StatusReader.formatDate`, ADR 0043 |
| Рабочий стол не того цвета / золото там, где должен быть свой акцент | prefs `colors_night`/`colors_day` → `LauncherModel.palette` → `LauncherColors.palette` (набор по умолчанию = `Palettes.DARK/LIGHT`), акцент - `LocalAccent` = `LauncherPalette.accent`; страница `SettingsPage.COLORS`; ADR 0036 |
| Плитка «Часы»: вид не тот, цифры мимо кольца или солнца, подпись не влезла, картинки нет | pref `clock_face` (`ClockFaceId`) → `LauncherModel.clockFace`, выбор - «Вид › Часы» (`SettingsPage.CLOCK`, там же 12 ч и дата); место картинки и цифр - `ClockFaceLayout` (`ClockFaceLogic.kt`), рисование, цвета и подписи - `SceneClock`/`STYLES` (`ClockFaces.kt`), «Простые» - `EmbedUi.ClockFace`; картинки `drawable-nodpi/clock_*.webp`; на стенде `--es clock neon`; ADR 0101 |
| Новогоднее: гирлянда не рисуется/не гаснет, пресеты, отсчёт и поздравление в плитке «Часы» | «Пресеты» - `ColorPreset` (`GarlandLogic.kt`) и `LauncherSettings.PresetsCard` → `LauncherModel.applyPreset`; prefs `garland` → `LauncherModel.garland` → `Garland(spec)` в `GarlandUi.kt` (рисуется в `LauncherRoot` над окнами плиток, под `NotificationsOverlay`; геометрия и цвета - `GarlandLogic`, разрыв над полоской уведомлений считается тем же `NotifGeom`); отсчёт 31.12 с 23:00 и поздравление 01-05.01 - `NewYearMode` (`NewYearLogic.kt`) в `EmbedUi.ClockFace`; праздничные обои - `ColorPreset.wallpaper`, pref `festive_preset` → `LauncherModel.festiveWallpaper` подменяет первую плитку «Без обоев» в `LauncherSettings.WallpaperThumbs`; время подменяет только `LauncherDebug` (`--es now`); ADR 0063 |
| Обоев не видно / видны не те / выбор «Галереи» не появился | обои только в `RailStyle.GLASS`: prefs `wallpaper`/`wallpaper_blur`/`wallpaper_dim`/`wallpaper_ver` → `LauncherModel.wallpaper*`; слой `WallpaperLayer` ставит `LauncherRoot` первым в корне, когда `rememberWallpaper` вернул картинку (иначе область справа от рейки красится `bgSolid`); картинки читает `WallpaperLoader` (встроенные `wallpaper_*` из drawable-nodpi, своё фото - `filesDir/launcher_wallpaper.jpg`); «Галерея» → `LauncherActions.openWallpaperPicker` → `MainActivity` cmd `wallpaper_pick` → `WallpaperImport` → `LauncherModel.setCustomWallpaper`; настройки - `SettingsPage.COLORS` (`WallpaperCard`, в портрете тоже отдельная страница, ADR 0054); размытие от короткой стороны; в логе `LAUNCHER обои`; ADR 0052 |
| Карточка музыки: Play/обложка ведут не в тот плеер, Play не запускает выбранный | выбор - `LauncherModel.selectedPlayer` (чип `PlayerChip.slots`), подбор сессии `MusicLogic.pickSession(chosenOnly, chip)` в `MusicController.refresh` - только плееры чипа; заигравший плеер чипа становится выбором (`LauncherActions.adoptPlayer`); запуск - `MusicController.startPlayer` (MediaBrowser + MEDIA_BUTTON, через 4 с `openPlayerApp`); в логе `MUSIC`, `LAUNCHER плеер`; ADR 0046 |
| Шайба/кнопки ГУ не действуют в своём лаунчере | `DelegatedDexConnector.sendRotary/sendKey` → `DesktopKeys.sink` → `launcher/LauncherKnob` (фокус в `Pressable`), коды в `KnobLogic`, ADR 0024; в окне на всю область - `LauncherKnob.toWindow` → `EmbedHost.key` → `injectChildKey`, в логе `LAUNCHER шайба: клавиши идут в окно`, ADR 0037; два «Домой» за 700 мс - меню ГУ (`KnobLogic.doubleHome` → `LauncherActions.huDesktop`, в логе `HOME дважды`), ADR 0048 |
| Рабочий стол: громкость двумя пальцами не работает | `VolumeSwipe` (зона 30% справа, шаг 1/12 высоты) в `AaBridgeCore.onCarlifeTouch`, тумблер `AaPrefs.volumeSwipe` / `huHondaVezel`, `DesktopMediaControl.adjustVolume`; в логе `жест громкости`, `BRIDGE громкость`; ADR 0038 |
| Рабочий стол: рейка пропала / не скрывается свайпом | `RailSwipe` (коридор старта, пороги) в `AaBridgeCore.onCarlifeTouch`, `DesktopKeys.Rail` → `LauncherKnob.hidden/setHidden`, `LauncherModel.railHidden` (не сохраняется), `LauncherRoot`; в логе `свайп рейки`, `рейка лаунчера`; ADR 0062 |
| 2ГИС на рабочем столе: нет лимита/камер, заставка висит, «Перезапустите 2ГИС» | `carapp/CarAppSession` (области, порядок stop), кнопка «Перезапустить навигатор»; ADR 0021 |
| Навигатор окном вместо хоста, в логе `handshake: отказ ... Unknown host` | TEMPLATE_RENDERER в манифесте; ADR 0022 |
| Огромная жёлтая стрелка и значки, мало подписей у Я.Навигатора/Я.Карт в окне | буфер дочернего дисплея крупнее окна: `launcher/EmbedRenderPolicy.geometry` (400 / DPI, пакеты `MAP_PACKAGES`) в `EmbedHost.reconcileInternal`; в логе `EMBED ... крупнее для карты`; ADR 0050 |
| Приложение (Яндекс Про, Звук) в окне узким портретным столбиком; в окне приложения Gboard разделена пополам | плотность окна ниже стола, чтобы оно было не уже 600 dp: `launcher/EmbedRenderPolicy.wideDensity` в `EmbedHost.reconcileInternal`; в логе `EMBED ... окно создано ... dpi=131 (стол 200, окну ниже: 611 dp)`; столбик остаётся в окне ниже 366 px; ADR 0051 |
| Приложение в окне открылось поверх лаунчера на весь экран, рейка не возвращается свайпом (h1635, vivo A16) | заставка уходит с дочернего дисплея на дисплей стола: `PhoneAssistant.pullBackApp` (8 с после запуска слота app, из `EmbedHost.reconcileInternal`) и чистый `dex/TaskPullback`; в логе `LAUNCHER активность ушла с экрана (onPause)` сразу после `EMBED app: запуск`, `EMBED app: возврат ...` (перенос), `EMBED app: задача N ... дисплей=` (диагностика +100 мс/1 с/3 с: новая задача или старая на столе); ADR 0084 |
| Карта и кнопки навигатора в окне мелкие / крупные; «Масштаб карты» не меняет окно | навигаторам (`NavigatorPick.KNOWN`, `KNOWN_ZH`) плотность стола × ступень: `EmbedRenderPolicy.geometry(step=)` ← `EmbedHost.mapScaleFor` ← prefs `map_scale:<пакет>`; смена в `LauncherModel.chooseMapScale` → `EmbedHost.refresh`; в логе `EMBED nav: размер ... dpi=200 -> ... dpi=240`; Яндекс - суперсэмплинг ADR 0050, ступень только множит плотность; ADR 0055 |
| Я.Карты/Навигатор просят Плюс, или навигатор окном без подсказок | настройка «Подсказки на приборке» (prefs `nav_hints:<pkg>`, по умолчанию выкл у всех) → `CarAppHost.allowFor` в `EmbedHost.carTargetFor`; теневая AA - `NavigatorPick.shadowWanted`; ADR 0028 |
| Android 17: экран ГУ гаснет с телефоном, в логе `группа=0`, `VDM хост завершился` | отладка по USB (`adb_enabled=0`), `VdmHostLink`/`VdmHostRestart`, строки `VDM` и `VDMHOST`; ADR 0033; хост умер при открытом столе (h1598 vivo, h1525 Samsung) - `DESKTOP: VDM-хост перезапускается`, ADR 0083 |
| Навигатор в хосте: голая карта, нет кнопок/списка | шаблон не разобран (`CarUi.Unknown`): `carapp/CarUiMapper.map`, `cmd car_dump` |
| Мерцание яркости/контраста, «дышит» картинка | `BitratePolicy`/`DesktopVideoQuality` (8 Мбит/с на Wi-Fi), `IdrSplice` (очередь), ADR 0039; в логе `битрейт энкодера`, `бэклог`, `свой IDR ... не принят` |
| Тач мимо / рывками | `VideoGeometry.mapTouch`, `TouchDecimator`, `TouchPacer` |
| Карточка «Известного» не показывается / не та | `diag/KnownIssues` (факты: `maker` нижним регистром, `channel` строкой, `car_make` из `CAR_MAKES`), запись в `known` `tools/logdiag_rules.json`; последняя ГУ — `AaPrefs.lastHu*`; `fixed_in` ≤ версии → справка без шагов (ADR 0103) |

Конкретные машины и прошлые разборы — база кейсов ГУ в памяти Claude (`memory/hu/INDEX.md`, вне репо: там данные
пользователей).
