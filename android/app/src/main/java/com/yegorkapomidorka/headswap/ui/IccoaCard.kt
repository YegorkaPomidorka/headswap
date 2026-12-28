package com.yegorkapomidorka.headswap.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.BridgeService
import com.yegorkapomidorka.headswap.CarLifeState
import com.yegorkapomidorka.headswap.MainActivity
import com.yegorkapomidorka.headswap.R
import com.yegorkapomidorka.headswap.iccoa.IccoaAuto
import com.yegorkapomidorka.headswap.iccoa.IccoaBleInfo
import com.yegorkapomidorka.headswap.iccoa.IccoaTrustPrefs
import com.yegorkapomidorka.headswap.link.car.CarAutoStart

/** Подключение к машине на главном экране издания ICCOA (ADR 0109): PIN с её экрана и кнопка. PIN не сохраняется. */
class IccoaCard(private val host: MainActivity) {
    private val c = host
    /** Ждём ответа на запрос разрешений, чтобы продолжить подключение. */
    private var awaiting = false
    /** Экран открыли, автоподключение ещё не пробовали: одна попытка на открытие. */
    private var armed = false

    private val pin = EditText(c).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(c.clr(R.color.on))
        setHintTextColor(c.clr(R.color.on2))
        background = c.shape(c.clr(R.color.surf2), 14)
        pad(c, 16, 0, 16, 0)
        isSingleLine = true
        hint = c.getString(R.string.iccoa_pin_hint)
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        typeface = c.sans(500)      // парольный inputType ставит моноширинный
        filters = arrayOf(InputFilter.LengthFilter(6))
    }
    private val status: TextView = c.text("", 14f, 500, c.clr(R.color.acc)).apply { lineHeight = c.dp(20) }

    val view: LinearLayout = c.vbox(10).apply {
        background = c.shape(c.clr(R.color.surf), 24)
        pad(c, 16, 14, 16, 14)
        addView(c.text(c.getString(R.string.iccoa_note), 14f, 400, c.clr(R.color.on2)).apply { lineHeight = c.dp(20) })
        addView(pin, lp(MATCH, c.dp(52)))
        addView(status, lp(MATCH, WRAP))
        addView(c.primaryButton(c.getString(R.string.iccoa_connect), R.drawable.ic_car_wifi).apply { setOnClickListener { connect() } })
    }

    fun onShow() {
        armed = true
    }

    /** [ready] — показывать есть что: сервер ГУ запущен или рабочий стол активирован. */
    private fun autoConnect(ready: Boolean) {
        if (!armed || !ready) return
        armed = false
        if (!IccoaAuto.wanted(IccoaTrustPrefs(c).knowsCar(), missing().isEmpty(), BridgeService.alive, SystemClock.elapsedRealtime())) return
        AppLog.i("ICCOA: автоподключение к знакомой машине")
        CarAutoStart.send(c, BridgeService.ACTION_ICCOA_AIR)
    }

    /** Карточка видна, пока сессии нет; ход подъёма и причину отказа пишет BridgeService в CarLifeState.status. */
    fun refresh(allowed: Boolean, ready: Boolean) {
        autoConnect(ready)
        val show = allowed && !CarLifeState.running
        if (!show && CarLifeState.running) pin.text.clear()
        view.visibility = if (show) View.VISIBLE else View.GONE
        val text = CarLifeState.status.takeIf { it.startsWith("ICCOA") }.orEmpty().removePrefix("ICCOA: ").replaceFirstChar(Char::uppercase)
        if (status.text.toString() != text) status.text = text
        status.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Чего не хватает: поиск по BLE (до Android 12 — геолокация) и локальная сеть на Android 17+. */
    private fun missing(): List<String> {
        val need = if (Build.VERSION.SDK_INT >= 31) mutableListOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            else mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 37) need += Manifest.permission.ACCESS_LOCAL_NETWORK
        return need.filter { c.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    private fun connect() {
        val code = pin.text.toString()
        if (code.isNotEmpty() && !IccoaBleInfo.validPin(code)) {
            Toast.makeText(c, c.getString(R.string.iccoa_pin_bad), Toast.LENGTH_SHORT).show()
            return
        }
        val ask = missing()
        if (ask.isNotEmpty()) {
            awaiting = true
            host.requestPermissions(ask.toTypedArray(), REQ_ICCOA)
            return
        }
        AppLog.i("кнопка «Подключить» ICCOA")
        IccoaAuto.stoppedAt = 0L
        c.startForegroundService(Intent(c, BridgeService::class.java).setAction(BridgeService.ACTION_ICCOA_AIR)
            .putExtra(BridgeService.EXTRA_ICCOA_PIN, code))
    }

    /** Разрешения выдали — подключаемся, нет — второй раз не спрашиваем. */
    fun onPermissionResult() {
        if (!awaiting) return
        awaiting = false
        if (missing().isEmpty()) connect()
        else Toast.makeText(c, c.getString(R.string.iccoa_no_permission), Toast.LENGTH_LONG).show()
    }

    private companion object {
        /** Коды 37–44 заняты (MainActivity, SettingsScreen, PhoneActivationBlock). */
        const val REQ_ICCOA = 45
    }
}
