package com.yegorkapomidorka.headswap.carplay

import androidx.annotation.StringRes
import com.yegorkapomidorka.headswap.R

/** Русский (локализованный) текст шага и ошибки: уведомление и экраны берут его отсюда, строки ядра до UI не доходят. */
object CarPlayText {
    @StringRes
    fun step(step: CarPlayStep): Int = when (step) {
        CarPlayStep.IDLE -> R.string.carplay_waiting
        CarPlayStep.BT -> R.string.carplay_step_bt
        CarPlayStep.WIFI -> R.string.carplay_step_wifi
        CarPlayStep.PAIRING -> R.string.carplay_step_pairing
        CarPlayStep.DESKTOP -> R.string.home_desk_sub_starting
        CarPlayStep.RUNNING -> R.string.carplay_step_running
    }

    @StringRes
    fun fault(fault: CarPlayFault): Int = when (fault) {
        CarPlayFault.BT_UNAVAILABLE -> R.string.carplay_err_bt
        CarPlayFault.WIFI_JOIN_FAILED -> R.string.carplay_err_wifi_join
        CarPlayFault.WIFI_LOST -> R.string.carplay_err_wifi_lost
        CarPlayFault.NOT_IN_CAR_WIFI -> R.string.carplay_err_not_in_wifi
        CarPlayFault.SETUP_REJECTED -> R.string.carplay_err_setup_rejected
        CarPlayFault.SCREEN_FAILED -> R.string.carplay_err_screen_failed
        CarPlayFault.SCREEN_LOST -> R.string.carplay_err_screen_lost
        CarPlayFault.STREAM_ENDED -> R.string.carplay_err_stream_ended
        CarPlayFault.AUDIO_INCOMPATIBLE -> R.string.carplay_err_audio
        CarPlayFault.NEED_ACTIVATION -> R.string.carplay_need_activation
        CarPlayFault.DESKTOP_BUSY -> R.string.carplay_desktop_busy
        CarPlayFault.NO_MAC -> R.string.carplay_no_mac
    }
}
