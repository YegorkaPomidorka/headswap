package com.yegorkapomidorka.headswap.launcher

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceSearchLogicTest {
    @Test fun phrase_goes_as_geo_query() {
        assertEquals("geo:0,0?q=%D0%B7%D0%B0%D0%BF%D1%80%D0%B0%D0%B2%D0%BA%D0%B0%20%D0%BB%D1%83%D0%BA%D0%BE%D0%B9%D0%BB",
            VoiceSearchLogic.navigateUri("  заправка лукойл "))
    }

    @Test fun address_with_comma_and_number_is_escaped() {
        assertEquals("geo:0,0?q=Gaidara%2C%2093%26x", VoiceSearchLogic.navigateUri("Gaidara, 93&x"))
    }

    @Test fun errors_map_to_what_the_driver_sees() {
        assertEquals(VoiceSearchPhase.NO_MIC, VoiceSearchLogic.phaseFor(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertEquals(VoiceSearchPhase.NO_SPEECH, VoiceSearchLogic.phaseFor(SpeechRecognizer.ERROR_NO_MATCH))
        assertEquals(VoiceSearchPhase.NO_SPEECH, VoiceSearchLogic.phaseFor(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertEquals(VoiceSearchPhase.UNAVAILABLE, VoiceSearchLogic.phaseFor(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE))
    }
}
