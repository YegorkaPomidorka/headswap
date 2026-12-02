# NOTICE

Модуль `:carplay` содержит протокольное ядро CarPlay (AirPlay, iAP2) из проекта cardeck.

- Источник: https://github.com/shaonialife/cardeck
- Версия: тег v0.1.13, коммит 09eebb0
- Лицензия: MIT, Copyright (c) lizhihua (текст в `LICENSE` рядом)

Что изменено относительно оригинала:

- в комментариях удалены упоминания стороннего проекта (комментарии переписаны нейтрально, логика не тронута);
- `BinaryPlist`: перестановка корня на смещение 8 после кодирования заменена собственной реализацией, энкодер сразу пишет корневой объект первым; добавлен тест;
- добавлен `build.gradle.kts` (чистый Kotlin/JVM, BouncyCastle, JUnit 4);
- классы с зависимостью от Android (`Iap2SenderSession`, `MfiLengthMemory`, `AudioProfileMemory`, `ReceiverProfile`, `VirtualIap2Link`, `AirPlayClient`, `AudioSender`, `VideoSender`, `ConsumerKeys`, `CarPlayCtrlAdvertiser`) перенесены с вынесением платформы в интерфейсы пакета `com.yegorkapomidorka.headswap.carplay` (`KeyValueStore`, `NetBinding`, `MdnsRegistrar`, `PcmSource`, `AacEncoder`, источник BT-MAC как лямбда); `Context`/`SharedPreferences`/`SystemClock`/`NsdManager` заменены на них, `ConsumerKeys` отдаёт собственный `enum Key` вместо `KeyEvent`;
- удалены части на MediaCodec, AudioRecord/MediaProjection, AudioManager и Shizuku: в `VideoSender` вместо энкодера входы `sendConfig`/`sendFrame` (готовый H.264 Annex-B), в `AudioSender` вместо захвата `PcmSource`, AAC-кодер приходит снаружи; `AacLcEncoder` не переносился;
- `TimingServer` принимает `NetBinding` (по умолчанию обычные сокеты).

Остальной код и тесты без изменений (логика протокола не тронута, заменены только зависимости на платформу).
