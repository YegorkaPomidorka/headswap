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
# + 4 стоковых файла в тот же каталог, затем GNU tar (файлы в корне, как сток .swu):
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
`patch_ax_libsdauto.py` (72 слова), `patch_ax_libsdutils.py` (1 слово), сборка `build_ax.py`,
стенд `../bench/mips_pump_test.py`. Слова собраны keystone (`.set mips32r2`), скрипт сверяет каждое с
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
| libSdUtils 0x757c | — | **не портировано**, см. ниже |

USB-ветка. `sdDongle` и `libSdCommon` (`sd_switch_usb_mode`) зовут `switch_board_mode` (libSdUtils 0x7b90),
та без выбора зовёт `mips_switch_usb_mode` (на ARM — `ak3918_switch_usb_mode`): платформа — константа сборки.
Mode 2 → peripheral, 3 → host. У mips-ветки нет configfs/UDC: роль переключает PHY
(`echo device|host > /sys/devices/platform/apb/10000000.otg_new_phy/sw_switch_hsotg`). Поэтому правка 5b
(«echo > UDC» перед bind = пересборка USB при подключении телефона) аналога не имеет и выключена: придумывать
host→device-дёрганье PHY без железа не стали.

Сборка:

```sh
python build_ax.py ax_202610081657.swu hs-ax-aaonly1.swu   # сверяет md5 стока, патчит, пишет tar
python ../bench/mips_pump_test.py ax/libSdAuto.so <патченая libSdAuto.so>
```

Tar пишется заголовками стока (GNU `ustar  `, 0777, 0/0, пустые uname/gname, mtime стока, 2 нулевых
блока в конце) — меняются только размер и контрольная сумма, md5 воспроизводим:
`hs-ax-aaonly1.swu` 1812992 Б, md5 `45618a34527ece227fd60807ce6b7cf2`.

Проверено стендом (unicorn, импорты — хуки, на стоке те же входы дают стоковое поведение):
- телефон→USB: склейка 4 сообщений (тела 12, 0, 20000, 100) → записи `8,12, 8, 8,16384,3616, 8,100`,
  байты потока целы, возвраты `0,0,0,0`, конец потока −1; при fd USB=−1 в USB не пишется. Сток режет
  по 4-байтному AA-заголовку.
- USB→телефон: каждое `read(…, 0x8000)` целиком в `writen` телефона, счётчик чтений растёт, ошибка чтения →
  `close(старый)` + `open("/dev/usb_accessory", 2)`, дальше читается новый fd, выход только по флагу работы.
  Сток не переоткрывает и выходит.
- сторож: 20 тиков без чтений — `exit` не зван; сток зовёт `exit(0)` на 16-м. На MIPS простой считается только
  при счётчике `0x13ac` ≥ 21 (на ARM этого условия нет); стенд выставляет его сам.
- `cmp` пакета со стоком: заголовки tar совпали, отличаются только байты внутри libSdAuto и libSdUtils.

Не проверено:
- живой бокс AX1800M и машина;
- путь распаковки `submition.cgi` на AX (на AK — `tar -xvf /tmp/<name> -C /usr/data/lib/`); `flash.sh`
  на AX не гоняли;
- откат на AX (залить сток `ax_202610081657.swu` или `factoryreset.cgi`) — по аналогии с AK, не проверен;
- без 5b Vezel может не начать свежую сессию, если телефон подключится позже ГУ (на AK это лечила пересборка USB);
- `sdDongle` сам переключает роль мимо libSdUtils: AX — `echo host > …sw_switch_hsotg` в 0x41bbec
  (`CarplayReverseSessionNotifyStatus`) и 0x41c98c (`FakeCarplay::init`). На ARM такие же места есть
  (0x1c3d4 «usb switch host!» + `echo > UDC`, 0x1d09c), hs-aaonly6 их не трогала и в машине работала. Имена
  функций ARM sdDongle ненадёжны (в нём 81 символ). `sdDongle` не патчим; остаточный риск, если AX попадёт в эти ветки.
- libSdUtils стендом не гонялась (одно слово, проверено дизасмом), setsockopt — тоже только дизасмом.
