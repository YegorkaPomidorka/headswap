# Прошивка бокса smartBox (AK3918) — прозрачная libSdAuto

Своя прошивка для дешёвого бокса (замена UG007). Бокс в AA-режиме режет CarLife: оба насоса
данных в `libSdAuto.so` рефреймят поток по 4-байтному AA-заголовку. Патч делает их прозрачными —
бокс становится трубой `/dev/usb_accessory ↔ TCP`, а CarLife кодирует Headswap.

Исходников бокса нет → правим стоковую `.so` бинарно (11 слов в `.text`, обе функции-насоса):
- `dongle_usb_data_proc @0x6fb0` — USB(ГУ) → телефон
- насос `@0x5c7c` (из `dongle_wifi_data_proc`) — телефон → USB(ГУ)

Каждая: `readn(4-байт заголовок) + разбор длины + readn(тело) + writen(заг+тело)`
→ `read(до 32 КБ) + writen(ровно столько)`. Рукопожатие, подъём гаджета, Wi-Fi — не трогаем.

## Сборка пакета

```sh
# стоковые .so лежат в C:\Users\pomidorka\Downloads\smartbox-fw\x\ (сборка ak_202610081659)
python3 patch_libsdauto.py x/libSdAuto.so out/libSdAuto.so
python3 patch_libsdutils.py x/libSdUtils.so out/libSdUtils.so   # USB всегда peripheral
python3 patch_sddongle.py x/sdDongle out/sdDongle               # без фейкового AA-клиента (с hs-aaonly7)
# + 2 стоковых файла в тот же каталог, затем GNU tar (файлы в корне, как сток .swu):
tar --format=gnu --owner=0 --group=0 --mode=0777 -cf hs-transparent.swu \
    libSdAuto.so libSdCommon.so libSdSampleRate.so libSdUtils.so sdDongle
```

`patch_libsdauto.py` проверяет исходные байты каждого слова → на чужой сборке libSdAuto стоп.

## Заливка на бокс

ПК на Wi-Fi бокса (`WirelessDongle-54E2`), панель `192.168.1.101`. Локальный upload в панели
закомментирован → скрипт `smartbox/relay/flash.sh` (протокол панели):
`downfile.cgi` (куски 10 КБ, последний `<name>:<md5>.2`) → `submition.cgi?filename=<name>`
(распаковывает `tar -xvf /tmp/<name> -C /usr/data/lib/`) → `reboot.cgi`.

```sh
bash flash.sh /path/hs-transparent.swu hs-transparent.swu <md5>
```

## Откат

`/usr/data/lib` — слой-переопределение поверх read-only rootfs; панель (lighttpd) от него не
зависит. Сломали AA → заливаем сток `ak_202610081659.swu` тем же `flash.sh`, или `factoryreset.cgi`
чистит `/usr/data`. **Прищепка/дамп SPI не нужны, пока жива панель.**

## Не проверено (нужна машина)

- Прозрачность данных: на столе ГУ нет, видно лишь чистый ли старт бокса.
- Топология: бокс — Wi-Fi AP (телефон коннектится к боксу :6733), а Headswap-приёмник
  (`DongleListener`) слушает :7250 и ждёт, что к нему придёт свисток. Кто к кому коннектится и
  не мешает ли AA-рукопожатие CarLife-ГУ — решать на Vezel. Патч насосов — необходимая база, но не
  гарантия end-to-end.

## AX1800M (MIPS32r2) — порт патчей

Тот же бокс на чипе AX1800M: сборка `ax_202610081657.swu` (md5 `fa902131b3c7a11fdd00012b8baceb5a`), тот же
исходник, что `ak_202610081659`, но MIPS32r2 little-endian, PIC через `$gp`/GOT. Скрипты:
`patch_ax_libsdauto.py` (73 слова), `patch_ax_libsdutils.py` (1 слово), `patch_ax_sddongle.py` (1 слово),
сборка `build_ax.py`, стенды `../bench/mips_pump_test.py`, `../bench/mips_aaonly3_test.py`. Слова собраны keystone (`.set mips32r2`), скрипт сверяет каждое с
текстом инструкции через capstone и проверяет исходное слово (чужая сборка → стоп).

| ARM (AK3918) | MIPS (AX1800M) | что |
|---|---|---|
| `dongle_usb_data_proc` 0x7018/0x7024 | 0x7250, 0x7258 | `read` (GOT −0x7f7c) до 0x8000 вместо `readn(4)`; буфер на стеке ровно 0x8000 |
| 0x704c/0x7050/0x7130 | 0x7278, 0x727c | `b 0x7310` (стоковый учёт: счётчик++, простой=0, таймер 2 с), `s0=n−4` → стоковый `writen(s0+4)` пишет n |
| 0x7030, 0x7054–0x70a8 | 0x7270, 0x7280–0x72e4 | ошибка чтения USB: fd=−1, close, usleep 0x30000, `open("/dev/usb_accessory", O_RDWR)`, лог `%s:%d fd=%d` с 9984, `b 0x7248` |
| насос телефон→USB 0x5c7c | 0x5b10 (0x5b48–0x5c14) | заголовок 8 Б отдельным `writen`, тело кусками ≤16384; fd USB=−1 не пишем; обрыв телефона −1; успех 0 (вызывающие 0x5de0/0x6804 ждут ≥0) |
| setsockopt 0x6374/0x6380 | 0x6400 | optname 6 (TCP_KEEPCNT) → 1 (TCP_NODELAY), level уже 6, значение 3 |
| сторож 0x6f34 | 0x7128 (`watchUsbAutoTimerProc` 0x70b8) | `bnez` → `b`: простой USB не ведёт к `exit(0)` |
| libSdUtils 0x7404 | 0x7484 (`mips_switch_usb_mode`) | `bnez $s2` (host) → nop: mode 3 тоже делает `echo device > …sw_switch_hsotg` |
| libSdUtils 0x757c (5b) | 0x74bc–0x74e0 | aaonly2: peripheral = `echo host` → `usleep(~1 с)` → `echo device` в sw_switch_hsotg (пересборка USB) |
| — | sdDongle 0x417818–0x41786c | aaonly2: обработчик «FA running» — событие 2 (телефон принят) зовёт `switch_board_mode(1,2)`; 3/5 — стоковый выход |
| литерал 0x7ae0 (ldr 0x7a50) | 0x7e1c | aaonly3: `start_timer(mWlAutoWatchTimer, 0, 20000)` → 60000 (`ori`, не `addiu`) |
| sdDongle 0x19b74 | sdDongle 0x417e28 | aaonly3: `bnez` флага `watchBtTimerProc` → nop, нет fork фейкового AA-клиента |

USB-ветка. `sdDongle` и `libSdCommon` (`sd_switch_usb_mode`) зовут `switch_board_mode` (libSdUtils 0x7b90),
та без выбора зовёт `mips_switch_usb_mode` (на ARM — `ak3918_switch_usb_mode`): платформа — константа сборки.
Mode 2 → peripheral, 3 → host. У mips-ветки нет configfs/UDC: роль переключает PHY
(`echo device|host > /sys/devices/platform/apb/10000000.otg_new_phy/sw_switch_hsotg`). Гаджет (normal android →
accessory) поднимают скрипты rootfs `/etc/start_auto_dev.sh` и `/etc/start_accessory.sh` из `AoaService`
(libSdCommon 0x6a10, 0x604c) — их в пакете нет, на AK так же.

### aaonly5: текущий пакет (18.12)

aaonly4 + одна правка в `libSdCommon.so` (`patch_ax_libsdcommon.py`, h1838, Chevrolet Monza). 1812992 Б,
md5 `c91f0117ef7a84c1aed105c24831c088`. ГУ через 40–50 мс после первого `ACCESSORY_START` повторяет запросы AOA
уже аксессуару, ядро шлёт второй uevent `ACCESSORY=START`. `AoaServicePrivate::ueventMsgProc` (0x5e70) в ветке
START состояние не проверял: снова звал `/etc/start_accessory.sh` (падает, гаджет уже собран) и взводил таймер
2,9 с; USB не переподключался, таймер срабатывал («switch aoa timeout!») и бокс разбирал аксессуар через 3,03 с,
по кругу. Правка (0x5fe8–0x600c, на месте отладочной печати «AOA start»): START при состоянии 2 (аксессуар
поднят) идёт сразу на выход. Состояние сбрасывают `build_normal_android` и `run`, первый START после возврата в
normal android работает как в стоке. Стенд: `python ../bench/mips_aaonly5_test.py ax/libSdCommon.so <патченая>`.
На Chevrolet Monza с aaonly5 заработало (h1838, со слов владельца). Не проверено: поздний повтор START при поднятом
аксессуаре (ГУ заново перечисляет бокс без отключения питания) - в логах других AX (h1787, h1867, h1882) повторов нет
вообще. Признак поломки в логе бокса: `receive aoa start msg` без `acc_start_work connected` следом. На AK (ARM) то же
место не смотрели.

### aaonly4 (13.12)

aaonly1 + сторож Wi-Fi 60 с (libSdAuto 0x7e1c) + без форка фейкового AA (sdDongle 0x417e28). 1812992 Б,
md5 `db2da6d681cb729ed467dd4bc7852854`. Импульс USB из aaonly2/3 убран: на VW Tharu (h1787) через 2,4 с после
прихода телефона по TCP бокс рвал Bluetooth, через 25 с - TCP, и так по кругу, ГУ не прислало ни байта.
Слова импульса (libSdUtils 0x74bc–0x74e0, sdDongle 0x417818–0x41786c) и стенд `mips_usb_reenum_test.py` -
в истории git. Разделы aaonly2 и aaonly3 ниже описывают эти убранные правки как историю.

### aaonly2: пересборка USB при подключении телефона (убрана в aaonly4)

Что показала машина (VW Tharu, aaonly1): TCP с телефоном есть, от ГУ ни байта. Почему (дизасм, машиной не подтверждено):
- AA-режим — FakeAutoStateMachine в sdDongle: idle → (ГУ сделало AOA: `aoaNotify(true)`, событие 4 →
  `start_source_auto`, насос USB→телефон) → running. ГУ опрашивает USB при включении, телефон приходит позже.
- Насос USB→телефон без телефона (fd −1, libSdAuto 0x7360) читает USB и выбрасывает прочитанное. Первый запрос ГУ
  (HU_PROTOCOL_VERSION) пропадает, ГУ ждёт ответа и молчит. Тот же эффект на AK лечила 5b.
- Телефон принят по TCP → код 3 → событие 2. В idle сток зовёт `stopAutoExtProcesss` → `switch_board_mode(1,2)`,
  в running — ничего. На AX peripheral = только `echo device` поверх device: линия не падает, ГУ сессию не
  перезапускает. (Сток в host-ветке `stopAutoExtProcesss`/`_ftext` дёргал `echo host`, 5a это превратила в device.)

Правка:
- libSdUtils 5b: peripheral после `access(sw_switch_hsotg)` делает `echo host`, ждёт ~1 с, `echo device`. Узла нет —
  не пишет ничего (как сток). Подтяжка D+ пропадает → ГУ видит отключение и перечисляет бокс заново; гаджет остаётся
  accessory, `AoaService` в состоянии 2 uevent'ы отключения/подключения игнорирует — второго насоса нет.
- sdDongle: в running событие 2 тоже зовёт `switch_board_mode(1,2)` и остаётся в running (возврат строго 2, иначе
  `StateMachine::run` выходит с «State Machine is wrong!»). Места нет — обработчик переписан в тех же 22 словах:
  `$gp` константой 0x56cf60 (ET_EXEC), без проверки a1 на NULL (run всегда передаёт свою копию события), `$ra` на
  время вызова в 8($sp) — домашней области аргументов вызывающего.

Где ещё дёргается USB (peripheral теперь = host/пауза/device): idle-ветка `stopAutoExtProcesss` (то же событие 2);
`build_normal_android` после таймаута AOA 2,9 с (ГУ заново перечислит normal android — и это к лучшему); выход
`_ftext` (mode 3 → 5a) перед `exit(0)`. На старте AA-режима peripheral не зовётся (`AoaService(0)`).
`echo host` в sdDongle 0x41bbec/0x41c98c — FakeCarplay, создаётся только при типе связи 0; AA (тип 1) их не
исполняет, смена режима — `destory_dev.sh` + reboot. Поэтому sdDongle в этих местах не трогаем.

Обрыв TCP через 53–158 с при молчащем ГУ (машина, aaonly1) — кандидаты, не подтверждены:
- running, события 3 или 5 → `_ftext`: `switch_board_mode(1,3)` + `exit(0)`, а `HeartBeat` libSdCommon перезагружает
  бокс, когда родитель умер. Событие 3 — коды 5/8 libSdAuto: EOF/ошибка сокета телефона (0x5e1c) или
  `AP-STA-DISCONNECTED` телефона в hostapd (0x6c1c). То есть это реакция на уход телефона с Wi-Fi/TCP, не на молчание ГУ.
- `watchWlAutoTimerProc` (0x6ffc, выход — ветка 0x7064) — `exit(0)` только при fd телефона −1, при живом TCP не
  срабатывает.
- сторож USB (`watchUsbAutoTimerProc`) выключен ещё в aaonly1.

### aaonly3: сторож Wi-Fi 60 с и без фейкового AA-клиента

Порт двух правок AK из ADR 0095 (машина Vezel 13.12, причины там же). Код AX собран из того же исходника, логика
обоих мест совпала с AK инструкция в инструкцию:
- libSdAuto 0x7e1c: `addiu $a2,$zero,0x4e20` → `ori $a2,$zero,0xea60`. Это аргумент
  `start_timer(h+0x34 mWlAutoWatchTimer, 0, ms)` сразу после `set_timer_timeout_callback(…, watchWlAutoTimerProc
  0x6ffc)`; на ARM то же число лежало литералом 0x7ae0. 60000 > 0x7fff, `addiu` расширил бы знак (−5536), поэтому
  `ori`. Другие три `start_timer` (0x716c, 0x7350, 0x8034) — USB-таймер h+0x38, 2 с. Выход сторожа оставлен.
- sdDongle 0x417e28: `bnez $v0,0x417e40` → nop. Поток FakeAutoImpl 0x417de8 (на AX без символа, на AK 0x19b4c)
  читает флаг h+0x40 (взводит `watchBtTimerProc` 0x417d98, сбрасывает ctor 0x41874c и сам поток). По флагу сток
  удаляет AoaService h+0x14 (`~AoaService` + delete) и делает fork в `new_auto_ext_handle_wrapper` 0x4193b4
  (libSdAutoExt.so). Отличие от AK — delay slot: 0x417e2c `lw $t9, GOT sleep` стоковый и нужен ветке без флага,
  с nop поток идёт в `sleep(1)` и по циклу. С 22 словами running (0x417818–0x41786c) не пересекается — другая функция.

Что остаётся после правки. AoaService основного процесса — `AoaService(0)` из ctor FakeAutoImpl 0x4187bc; кроме
пути fork удаляется только в деструкторе 0x417fac. Аргумент ctor (AoaServicePrivate+0x34) влияет лишь на то, зовут
ли `run()`/`build_normal_android` в начале `switch_board_mode(0,2)`; перевод в аксессуар по uevent (`ueventMsgProc`
0x604c: `system("/etc/start_accessory.sh")`, таймер 2,9 с) от него не зависит. `stopAutoExtProcesss` (событие 2 в idle)
при живом AoaService идёт по ветке `switch_board_mode(1,2)` (5b), стоковая ветка «kill потомка → mode 3 →
`AoaService(1)`» больше не нужна. `watchBtTimerProc` по-прежнему ставит `sys.auto.ext.showui=1` и зовёт `sync`; кто
ещё читает это свойство — не смотрели.

Сборка:

```sh
python build_ax.py ax_202610081657.swu hs-ax-aaonly5.swu   # сверяет md5 стока, патчит, пишет tar
python ../bench/mips_pump_test.py ax/libSdAuto.so <патченая libSdAuto.so>
python ../bench/mips_usb_reenum_test.py ax/ <распакованный пакет>
python ../bench/mips_aaonly3_test.py ax/ <распакованный пакет>
```

Tar пишется заголовками стока (GNU `ustar  `, 0777, 0/0, пустые uname/gname, mtime стока, 2 нулевых
блока в конце) — меняются только размер и контрольная сумма, md5 воспроизводим:
`hs-ax-aaonly1.swu` 1812992 Б, md5 `45618a34527ece227fd60807ce6b7cf2`; `hs-ax-aaonly2.swu` 1812992 Б,
md5 `f594d57da88a65acd25cf802f67bf981` (libSdAuto та же, что в aaonly1); `hs-ax-aaonly3.swu` 1812992 Б,
md5 `ae3a7c25c547b9863da5b8fd35cdfef8` (от aaonly2 отличается двумя словами: libSdAuto 0x7e1c, sdDongle 0x417e28).

Проверено стендом (unicorn, импорты — хуки, на стоке те же входы дают стоковое поведение):
- телефон→USB: склейка 4 сообщений (тела 12, 0, 20000, 100) → записи `8,12, 8, 8,16384,3616, 8,100`,
  байты потока целы, возвраты `0,0,0,0`, конец потока −1; при fd USB=−1 в USB не пишется. Сток режет
  по 4-байтному AA-заголовку.
- USB→телефон: каждое `read(…, 0x8000)` целиком в `writen` телефона, счётчик чтений растёт, ошибка чтения →
  `close(старый)` + `open("/dev/usb_accessory", 2)`, дальше читается новый fd, выход только по флагу работы.
  Сток не переоткрывает и выходит.
- сторож: 20 тиков без чтений — `exit` не зван; сток зовёт `exit(0)` на 16-м. На MIPS простой считается только
  при счётчике `0x13ac` ≥ 21 (на ARM этого условия нет); стенд выставляет его сам.
- `cmp` пакета со стоком: заголовки tar совпали, отличаются только байты внутри libSdAuto и libSdUtils
  (aaonly2: ещё sdDongle; libSdCommon и libSdSampleRate — сток).
- aaonly2 (`mips_usb_reenum_test.py`): `switch_board_mode(1,2)` и `(1,3)` → `echo host`, `usleep(0xf0000)`,
  `echo device` по порядку; без узла sw_switch_hsotg — ни одного `system`. Сток: 2 → device, 3 → host.
  sdDongle running: событие 2 → `switch_board_mode(1,2)` с `$gp`=0x56cf60, возврат 2, кадр вызывающего цел;
  3/5 → `_ftext`; 0/1/4 → 2 без вызовов. Сток на 2 ничего не делает. libSdAuto при fd телефона −1 читает USB
  и ничего не пишет (данные ГУ до телефона пропадают).
- aaonly3 (`mips_aaonly3_test.py`): участок 0x7dd8–0x7e30 зовёт `set_timer_timeout_callback(h+0x34, 0x6ffc)` и
  `start_timer(h+0x34, 0, 60000)` (сток — 20000); сторож 0x6ffc выходит при fd телефона −1 и молчит при живом.
  Поток 0x417de8 при флаге h+0x40=1: только `sleep(1)` по циклу, h+0x14 цел, fork нет, выход по флагу работы h+0x18.
  Сток на тех же входах: `~AoaService(h+0x14)`, delete, fork, pid в h+0x44.

Не проверено:
- живой бокс AX1800M и машина;
- путь распаковки `submition.cgi` на AX (на AK — `tar -xvf /tmp/<name> -C /usr/data/lib/`); `flash.sh`
  на AX не гоняли;
- откат на AX (залить сток `ax_202610081657.swu` или `factoryreset.cgi`) — по аналогии с AK, не проверен;
- aaonly2: что ГУ после `echo host` на ~1 с действительно видит отключение и перечисляет бокс заново (поведение
  PHY/dwc2 AX и ГУ); что `/etc/start_*.sh` вообще поднимают гаджет (скриптов нет в пакете). Если ГУ не видит бокс и
  после подключения телефона — дело не в потере первого запроса, а в гаджете/роли до нас;
- в host-режиме PHY может включить VBUS навстречу ГУ (сток делает `echo host` на том же порту в CarPlay-ветке и в
  `_ftext`, так что не новое);
- `$ra` в 8($sp) вызывающего: по o32 вызываемая функция вправе писать туда a2; switch_board_mode/mips_switch_usb_mode
  этого не делают (проверено дизасмом), ленивый резолвер ld.so пишет в свой кадр;
- setsockopt проверен только дизасмом;
- aaonly3: что на AX без fork гаджет переводит в аксессуар именно AoaService основного процесса (на AK проверено
  машиной, на AX — только дизасм); что `/etc/start_accessory.sh` есть в rootfs AX.

## HW501 (Allwinner V821, RISC-V 32-bit, Flyound)

Под тем же SSID `smartBox-XXXX` (пароль `88888888`, пример: `https://aliexpress.ru/item/1005011873493108.html`)
встречаются боксы `hwtype: 501` на Allwinner V821 (RV32IMAC + AndeStar v5). Панель `index_cptowlcp.html`
(`/getboxinfos`, `/uploadappdatas`, `/requestupdate`, `/getupdatestatus`), прошивка — обычный `tar` с `app.img`
(Squashfs 4.0, xz, блок 256 КиБ) и `appmd5sum.txt`, без подписи.

Скрипты: `patch_hw501_cpaaproxy.py` (патчит только `bin/CPAAProxyEx`, стандартный RV32IMAC, сверяет исходные байты),
`build_hw501.py` (собирает воспроизводимый `hs-hw501-aaonly1.tar` из стока `hw501_v131.tar`, md5 стока
`ef101896b519cbdcb74e5636bee1396a`), заливка `../relay/flash_hw501.py`.

| Адрес в `CPAAProxyEx` | Что делает патч |
|---|---|
| `0x3bf30`, `0x3c1b8`, `0x3c1e8` | `onRecvIODatas`: сырой `read(fd, buf, 0x4000)` → `writeAOADatas` (без разбора 4-байтного AA-заголовка); `EAGAIN`/`EINTR` без сброса |
| `0x37d88` | сторож простоя: `j 0x37838`, активная сессия не рвётся по 6 с / 10 с тишины |
| `0x355a8` | `switch_android`: `nop` вместо запуска фейкового `GalProxy` |
| `0x39500`, `0x39524` | инициализация режима: всегда AA-only (`mode=2`) |
| `0x642a8` → `0x3c218` | `ACCESSORY=START`: игнор повторного `START`, если `/dev/usb_accessory` уже открыт |
| `0x3a344` → `0x3c228`, `0x3ba5e`, `0x3bfda` | RFCOMM: сразу после `type=4` шлёт `type=1` и `type=3`, порог длины кадра снижен с 5 до 4 байт (`T_INFO_REQUEST`) |

Сборка: `python3 build_hw501.py hw501_v131.tar hs-hw501-aaonly1.tar` → 4 475 392 Б, md5 `0f3e4201295f65c705e2748cf099264d`
(`app.img` 4 472 832 Б, как у стока; `UpdateServer`, `web/` и `blueware` не тронуты).

Проверено на живом боксе и в машине (Citroën C5 X, 2026-12-30): прошивка через `flash_hw501.py`, ребут,
RFCOMM + Wi-Fi + TCP с обычным `headswap`, стабильные 30,0 fps (бэклог 0 мс, слив до 6,9 МиБ/с, видео + аудио).

