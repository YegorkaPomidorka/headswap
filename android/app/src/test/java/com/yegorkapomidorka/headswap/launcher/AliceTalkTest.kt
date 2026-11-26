package com.yegorkapomidorka.headswap.launcher

import com.yegorkapomidorka.headswap.launcher.AliceAudio.Event
import com.yegorkapomidorka.headswap.launcher.AliceAudio.Kind
import com.yegorkapomidorka.headswap.launcher.AliceAudio.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AliceTalkTest {
    private val press = 1_000_000L
    private val logs = ArrayList<String>()
    private val talk = AliceTalk(press) { logs.add(it) }

    private fun ev(at: Long, kind: Kind, id: Int = 0) = Event(press + at, kind, id, "$at $kind $id")
    private fun snap(at: Long, focus: Boolean, speech: Boolean = false, vararg e: Event) =
        Snapshot(press + at, focus, speech, e.toList(), emptyList(), emptyList())

    private val req = ev(40, Kind.FOCUS_REQ, 4)
    private val mic = ev(0, Kind.MIC_START, 945)

    @Test fun focus_mode_ends_when_focus_gone_for_two_snapshots() {
        assertFalse(talk.update(snap(600, true, false, mic, req)))
        assertTrue(talk.focusSeen); assertEquals(true, talk.focusState)
        // долгий диалог: микрофон давно открыт, речи нет - не конец, пока фокус у Алисы
        assertFalse(talk.update(snap(30_000, true, false, mic, req)))
        val ab = ev(39_900, Kind.FOCUS_ABANDON)
        assertFalse(talk.update(snap(40_000, false, false, mic, req, ab))) // первый снимок без фокуса
        assertNull(talk.ended)
        assertTrue(talk.update(snap(40_600, false, false, mic, req, ab)))
        assertEquals("по фокусу", talk.ended); assertEquals(false, talk.focusState)
        assertTrue(logs.last().startsWith("ASSIST разговор окончен: по фокусу через 40600 мс"))
    }

    @Test fun focus_stolen_by_music_is_not_the_end() {
        // test5: ГУ дало AVRCP play, Яндекс Музыка взяла фокус, Алиса его не отпускала
        assertFalse(talk.update(snap(4_500, true, true, mic, req, ev(4_400, Kind.SPEECH_START, 7))))
        assertFalse(talk.update(snap(5_200, false, false, mic, req, ev(5_000, Kind.SPEECH_STOP, 7))))
        assertFalse(talk.update(snap(5_800, false, false, mic, req, ev(5_000, Kind.SPEECH_STOP, 7))))
        assertNull(talk.ended); assertNull(talk.focusState)
        // Алиса снова взяла фокус - снова по фокусу
        assertFalse(talk.update(snap(7_000, true, false, mic, req, ev(6_800, Kind.FOCUS_REQ, 5))))
        assertEquals(true, talk.focusState)
    }

    @Test fun focus_stolen_and_alice_silent_ends_by_quiet() {
        talk.update(snap(4_500, true, true, mic, req, ev(4_400, Kind.SPEECH_START, 7)))
        talk.update(snap(5_200, false, false, mic, req, ev(5_000, Kind.SPEECH_STOP, 7)))
        assertFalse(talk.update(snap(12_900, false, false, mic, req, ev(5_000, Kind.SPEECH_STOP, 7))))
        assertTrue(talk.update(snap(13_100, false, false, mic, req, ev(5_000, Kind.SPEECH_STOP, 7))))
        assertEquals("фолбэк без фокуса", talk.ended)
    }

    @Test fun focus_blink_between_replies_does_not_end() {
        talk.update(snap(600, true, false, req))
        assertFalse(talk.update(snap(5_000, false, false, req)))
        assertFalse(talk.update(snap(5_400, true, false, req)))
        assertFalse(talk.update(snap(6_000, false, false, req)))
        assertNull(talk.ended)
    }

    @Test fun stale_focus_from_before_press_is_not_a_dialog() {
        // фокус Алисы держится, но запроса после нажатия нет (прошлый диалог)
        assertFalse(talk.update(snap(600, true, false)))
        assertFalse(talk.focusSeen)
    }

    @Test fun snapshot_from_before_press_is_ignored() {
        assertFalse(talk.update(snap(-5_000, false, false, req)))
        assertFalse(talk.focusSeen)
    }

    @Test fun fallback_ends_8s_after_last_speech() {
        assertFalse(talk.update(snap(1_000, false, false, mic)))
        assertTrue(talk.micStarted)
        assertFalse(talk.update(snap(5_000, false, true, mic, ev(4_000, Kind.SPEECH_START, 543)))) // говорит
        assertFalse(talk.update(snap(12_000, false, false, mic, ev(4_000, Kind.SPEECH_START, 543), ev(6_000, Kind.SPEECH_STOP, 543))))
        assertTrue(talk.update(snap(14_100, false, false, mic, ev(6_000, Kind.SPEECH_STOP, 543))))
        assertEquals("фолбэк без фокуса", talk.ended)
    }

    @Test fun fallback_new_mic_start_postpones_end() {
        talk.update(snap(1_000, false, false, mic, ev(2_000, Kind.SPEECH_STOP, 543)))
        assertFalse(talk.update(snap(11_000, false, false, ev(10_000, Kind.MIC_START, 953), ev(2_000, Kind.SPEECH_STOP, 543))))
    }

    @Test fun fallback_alice_never_started() {
        assertFalse(talk.update(snap(VoiceHold.NO_START_MS - 1, false)))
        assertTrue(talk.update(snap(VoiceHold.NO_START_MS, false)))
    }

    @Test fun fallback_cap() {
        val m = ev(1_000, Kind.MIC_START, 1)
        assertFalse(talk.update(snap(VoiceHold.MAX_MS - 1, false, true, m)))
        assertTrue(talk.update(snap(VoiceHold.MAX_MS, false, true, m)))
    }

    @Test fun events_are_logged_once() {
        talk.update(snap(600, true, false, mic, req))
        talk.update(snap(1_200, true, false, mic, req))
        assertEquals(1, logs.count { it == "ASSIST Алиса фокус: взяла req=4" })
        assertEquals(1, logs.count { it == "ASSIST Алиса микрофон: старт session 945" })
        assertEquals(1, logs.count { it == "ASSIST разговор: режим по фокусу" })
    }
}
