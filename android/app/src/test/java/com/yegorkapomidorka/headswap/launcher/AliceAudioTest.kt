package com.yegorkapomidorka.headswap.launcher

import com.yegorkapomidorka.headswap.launcher.AliceAudio.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Куски реального `dumpsys audio` телефона Егора (Android 16, диалог с Алисой 26.11, h1292). */
class AliceAudioTest {
    private val pkgs = setOf("com.yandex.searchapp", "ru.yandex.searchplugin")
    private val press = AliceAudio.parseTs(11, 26, 14, 43, 50, 0, 2026)
    private val taken = press + 28_000

    private val during = """
Events log: Hardening enforcement
11-26 14:43:38:527 AudioHardening background playback would be muted for com.yandex.searchapp (10488), level: partial

MediaFocusControl dump time: 14:44:18

Audio Focus stack entries (last is top of stack):
  source:android.os.BinderProxy@99a2ce7 -- pack: ru.yandex.music -- client: android.media.AudioManager@8e7da82bj0@1d7d593 -- gain: GAIN -- flags: DELAY_OK -- loss: LOSS_TRANSIENT -- notified: true -- limbofalse -- uid: 10387
  source:android.os.BinderProxy@1fdb094 -- pack: com.yandex.searchapp -- client: android.media.AudioManager@94046b6qa1@cadbfb7 -- gain: GAIN_TRANSIENT_EXCLUSIVE -- flags:  -- loss: none -- notified: true -- limbofalse -- uid: 10488


No external focus policy

Events log: focus commands as seen by MediaFocusControl
11-26 14:43:37:830 requestAudioFocus() from uid/pid 10387/28569 AA=USAGE_MEDIA/CONTENT_TYPE_MUSIC clientId=android.media.AudioManager@8e7da82bj0@1d7d593 callingPack=ru.yandex.music req=1 flags=0x1 sdk=36
11-26 14:43:50:327 requestAudioFocus() from uid/pid 10488/26100 AA=USAGE_MEDIA/CONTENT_TYPE_UNKNOWN clientId=android.media.AudioManager@94046b6qa1@cadbfb7 callingPack=com.yandex.searchapp req=4 flags=0x0 sdk=37
11-26 14:43:50:337 focus owner: android.media.AudioManager@8e7da82bj0@1d7d593 in uid: 10387 pack: ru.yandex.music code: -2 event: handleLoss

Events log: player activity
11-26 14:43:19:236 new player piid:511 uid/pid:10488/26100 package:com.yandex.searchapp type:AAudio attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_UNKNOWN source=DEFAULT flags=0x0 tags= bundle=null session:-1
11-26 14:43:50:355 new player piid:543 uid/pid:10488/26100 package:com.yandex.searchapp type:android.media.AudioTrack attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_SPEECH flags=0x800 tags= bundle=null session:953
11-26 14:43:50:358 player piid:543 event:started
11-26 14:43:50:880 player piid:543 event:stopped
11-26 14:44:09:023 player piid:543 event:started
11-26 14:44:09:073 player piid:543 event:device updated deviceIds:[3]

Events log: recording activity
11-26 14:43:24:444 rec update riid:519 uid:10488 session:929 src:MIC not silenced pack:com.yandex.searchapp
11-26 14:43:32:658 rec stop riid:519 uid:10488 session:929 src:MIC not silenced pack:com.yandex.searchapp
11-26 14:43:50:290 rec start riid:535 uid:10488 session:945 src:MIC not silenced pack:com.yandex.searchapp
11-26 14:44:09:090 rec stop riid:535 uid:10488 session:945 src:MIC not silenced pack:com.yandex.searchapp
11-26 14:44:15:944 rec update riid:551 uid:10488 session:961 src:MIC not silenced pack:org.other.app
"""

    private val after = """
MediaFocusControl dump time: 14:45:01

Audio Focus stack entries (last is top of stack):
  source:android.os.BinderProxy@99a2ce7 -- pack: ru.yandex.music -- client: android.media.AudioManager@8e7da82bj0@1d7d593 -- gain: GAIN -- flags: DELAY_OK -- loss: none -- notified: true -- limbofalse -- uid: 10387


No external focus policy

Events log: focus commands as seen by MediaFocusControl
11-26 14:43:50:327 requestAudioFocus() from uid/pid 10488/26100 AA=USAGE_MEDIA/CONTENT_TYPE_UNKNOWN clientId=android.media.AudioManager@94046b6qa1@cadbfb7 callingPack=com.yandex.searchapp req=4 flags=0x0 sdk=37
11-26 14:43:50:337 focus owner: android.media.AudioManager@8e7da82bj0@1d7d593 in uid: 10387 pack: ru.yandex.music code: -2 event: handleLoss
11-26 14:44:33:823 abandonAudioFocus() from uid/pid 10488/26100 clientId=android.media.AudioManager@94046b6qa1@cadbfb7 callingPack=com.yandex.searchapp
11-26 14:44:33:847 focus owner: android.media.AudioManager@8e7da82bj0@1d7d593 in uid: 10387 pack: ru.yandex.music code: 1 event: handleGain
11-26 14:43:50:355 new player piid:543 uid/pid:10488/26100 package:com.yandex.searchapp type:android.media.AudioTrack attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_SPEECH flags=0x800 tags= bundle=null session:953
11-26 14:44:33:813 player piid:543 event:started
11-26 14:44:34:313 player piid:543 event:stopped
11-26 14:44:28:801 rec update riid:567 uid:10488 session:977 src:MIC not silenced pack:com.yandex.searchapp
"""

    private fun snap(text: String, at: Long = taken) = AliceAudio.parse(text, pkgs, press, 2026, at)

    @Test fun focus_held_during_dialog() {
        val s = snap(during)
        assertTrue(s.focusHeld)
        assertTrue(s.speechNow)
    }

    @Test fun focus_gone_after_dialog() {
        val s = snap(after)
        assertFalse(s.focusHeld)
        assertFalse(s.speechNow)
    }

    @Test fun music_in_stack_alone_is_not_alice() {
        val d = during.lines().filter { !it.contains("pack: com.yandex.searchapp") }.joinToString("\n")
        assertFalse(snap(d).focusHeld)
    }

    @Test fun events_after_press_only() {
        val s = snap(during)
        assertEquals(listOf(Kind.MIC_START, Kind.FOCUS_REQ, Kind.SPEECH_START, Kind.SPEECH_STOP, Kind.SPEECH_START, Kind.MIC_STOP),
            s.events.map { it.kind })
        assertEquals(4, s.events.first { it.kind == Kind.FOCUS_REQ }.id)
        assertEquals(945, s.events.first { it.kind == Kind.MIC_START }.id)
    }

    @Test fun other_package_recording_ignored() {
        assertTrue(snap(during).events.none { it.id == 961 })
    }

    @Test fun abandon_event_and_speech_players_only() {
        val s = snap(after)
        assertTrue(s.events.any { it.kind == Kind.FOCUS_ABANDON && it.ts == AliceAudio.parseTs(11, 26, 14, 44, 33, 823, 2026) })
        // piid 511 (CONTENT_TYPE_UNKNOWN) не речь
        assertTrue(snap(during).events.none { it.id == 511 })
    }

    @Test fun hardening_line_is_kept() {
        assertTrue(snap(during).hardening.single().contains("AudioHardening background playback would be muted for com.yandex.searchapp"))
    }

    @Test fun denied_focus_line_is_kept() {
        val d = during + "\n11-26 14:43:50:400 requestAudioFocus() denied for com.yandex.searchapp focus failed\n"
        assertEquals(1, snap(d).denied.size)
    }

    @Test fun garbage_gives_empty_snapshot() {
        val s = snap("пусто")
        assertFalse(s.focusHeld)
        assertTrue(s.events.isEmpty())
    }

    /** Живой дамп: ALICE_DUMP_DIR=<папка с audio*.txt>; без переменной пропускается. */
    @Test fun live_dumps_from_phone() {
        val dir = System.getenv("ALICE_DUMP_DIR")
        assumeTrue(dir != null)
        val files = File(dir!!).listFiles { f -> f.name.matches(Regex("audio\\d+\\.txt")) }!!.sortedBy { it.name }
        assertTrue(files.isNotEmpty())
        for (f in files) {
            val s = AliceAudio.parse(f.readText(), pkgs, press, 2026, taken)
            println("LIVE ${f.name}: focusHeld=${s.focusHeld} speechNow=${s.speechNow} events=${s.events.size} " +
                "hardening=${s.hardening.size} denied=${s.denied.size} kinds=${s.events.groupBy { it.kind }.mapValues { it.value.size }}")
            assertNotNull(s.events.firstOrNull { it.kind == Kind.FOCUS_REQ })
            assertTrue(s.events.any { it.kind == Kind.MIC_START && it.id == 945 })
        }
        // audio1/2 - во время диалога, audio3 - после
        assertTrue(AliceAudio.parse(files[0].readText(), pkgs, press, 2026, taken).focusHeld)
        val last = AliceAudio.parse(files.last().readText(), pkgs, press, 2026, taken)
        assertFalse(last.focusHeld)
    }
}
