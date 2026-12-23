package com.yegorkapomidorka.headswap.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class MusicGuardTest {
    private val skip = setOf("com.yandex.searchapp", "ru.yandex.searchplugin")

    @Test fun pauses_players_but_not_alice_or_self() {
        val playing = listOf("com.yandex.searchapp", "ru.yandex.music", "com.yegorkapomidorka.headswap", "org.telegram.messenger")
        assertEquals(listOf("ru.yandex.music", "org.telegram.messenger"), MusicGuard.toPause(playing, "com.yegorkapomidorka.headswap", skip))
    }

    @Test fun only_alice_playing_means_nothing_to_pause() {
        assertEquals(emptyList<String>(), MusicGuard.toPause(listOf("ru.yandex.searchplugin"), "x", skip))
    }
}
