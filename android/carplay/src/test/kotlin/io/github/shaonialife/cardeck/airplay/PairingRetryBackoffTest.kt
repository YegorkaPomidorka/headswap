package io.github.shaonialife.cardeck.airplay

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Выбор паузы перед повтором pairing (тест из PairingFallbackTest оригинала;
 * сам pairingFallback живёт в SessionController и сюда не переносился).
 */
class PairingRetryBackoffTest {
    @Test
    fun `重试退避 - 403 长 - 其余短`() {
        assertEquals(5_000L, pairingRetryBackoffMs("RTSP/1.0 403 Forbidden"))
        assertEquals(5_000L, pairingRetryBackoffMs("HTTP/1.1 403"))
        assertEquals(500L, pairingRetryBackoffMs("RTSP/1.0 500 Internal"))
        assertEquals(500L, pairingRetryBackoffMs("Connection reset"))
    }
}
