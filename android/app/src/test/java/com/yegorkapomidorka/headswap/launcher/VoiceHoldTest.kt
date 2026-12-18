package com.yegorkapomidorka.headswap.launcher

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceHoldTest {
    @Test fun alice_slow_start_keeps_status() {
        // h1292: панель стартовала 12 с, Алиса ещё не слушала - VR=0 через 10 с включал BT-музыку
        assertFalse(VoiceHold.release(12_000, active = false, quietMs = 12_000))
    }

    @Test fun alice_listening_keeps_status() {
        assertFalse(VoiceHold.release(15_000, active = true, quietMs = 0))
    }

    @Test fun short_gap_before_follow_up_keeps_status() {
        assertFalse(VoiceHold.release(20_000, active = true, quietMs = 1_700))
    }

    @Test fun quiet_after_answer_releases() {
        assertTrue(VoiceHold.release(20_000, active = true, quietMs = VoiceHold.QUIET_MS))
    }

    @Test fun never_started_releases_after_timeout() {
        assertTrue(VoiceHold.release(VoiceHold.NO_START_MS, active = false, quietMs = VoiceHold.NO_START_MS))
    }

    @Test fun hard_cap() {
        assertTrue(VoiceHold.release(VoiceHold.MAX_MS, active = true, quietMs = 0))
    }

    @Test fun short_hold_releases_vr_when_alice_starts() {
        assertTrue(VoiceHold.releaseVr(6_000, active = true, quietMs = 0, shortHold = true))
        assertFalse(VoiceHold.releaseVr(VoiceHold.SHORT_VR_MS - 1, active = false, quietMs = 0, shortHold = true))
        assertTrue(VoiceHold.releaseVr(VoiceHold.SHORT_VR_MS, active = false, quietMs = 0, shortHold = true))
        assertTrue(VoiceHold.releaseVr(VoiceHold.NO_START_MS, active = false, quietMs = VoiceHold.NO_START_MS, shortHold = true))
    }

    @Test fun regular_hu_drops_vr_after_10_s_as_before() {
        assertFalse(VoiceHold.releaseVr(6_000, active = true, quietMs = 0, shortHold = false))
        assertTrue(VoiceHold.releaseVr(VoiceHold.LEGACY_VR_MS, active = true, quietMs = 0, shortHold = false))
    }

    @Test fun early_repeat_press_is_ignored_until_alice_starts_or_timeout() {
        assertTrue(VoiceHold.ignoreRepeat(5_000, active = false))
        assertFalse(VoiceHold.ignoreRepeat(5_000, active = true))
        assertFalse(VoiceHold.ignoreRepeat(VoiceHold.NO_START_MS, active = false))
    }
}
