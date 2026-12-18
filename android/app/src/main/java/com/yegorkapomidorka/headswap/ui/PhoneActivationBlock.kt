package com.yegorkapomidorka.headswap.ui

import android.Manifest
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.yegorkapomidorka.headswap.MainActivity
import com.yegorkapomidorka.headswap.R
import com.yegorkapomidorka.headswap.dex.AdbReason
import com.yegorkapomidorka.headswap.dex.DelegatedDesktopAccess
import com.yegorkapomidorka.headswap.dex.PhoneActivation
import com.yegorkapomidorka.headswap.dex.PhoneActivationPolicy
import com.yegorkapomidorka.headswap.dex.PhoneActivationState
import com.yegorkapomidorka.headswap.dex.VdmDesktop

/**
 * «Активация с телефона»: статус попытки, кнопка, ручной ввод портов и кода. Сама работа идёт в
 * PhoneActivationService (приложение при активации перезапускается), здесь только запуск и показ.
 * В разделе «Режим» (embedded = false) это карточка с тремя полями; в онбординге и на главном - старый вид.
 */
class PhoneActivationBlock(
    private val host: MainActivity,
    /** Пункты для несопряжённого телефона; null - pa_step_1..3 из «Режима». */
    private val unpairedSteps: List<String>? = null,
    private val hintRes: Int = R.string.pa_hint,
    /**
     * Шаг онбординга: заголовок ([titleView]) ставит экран на место заголовка шагов, кнопки «Активировать», «Отмена» и
     * «Ввести порт и код вручную» тоже на экране (внизу, как у остальных шагов), в блоке остаются статус, макет, пункты и поля ручного ввода.
     */
    private val embedded: Boolean = false,
) {
    private val c = host
    private val state = PhoneActivationState(c)
    val view: LinearLayout = c.vbox(8)
    /** «Активируйте Headswap», после активации - зелёное «Активировано». */
    private val title: TextView
    val titleView: TextView get() = title
    /** Ход попытки и ошибки; пусто, когда всё сказал заголовок. */
    private val status: TextView
    private val steps: LinearLayout
    private var stepsPaired: Boolean? = null
    private val activate: LinearLayout
    private val cancel: LinearLayout
    private val manualToggle: LinearLayout
    private val manualBox: LinearLayout
    private val forget: LinearLayout
    /** Только карточка «Режима»: «Активировать заново» вместо полей у активированного телефона, заголовок и сама карточка. */
    private val again: LinearLayout
    private val activationTitle: TextView
    private val card: LinearLayout
    /** «Активировать заново» нажато: поля снова на экране, пока не начнётся попытка. */
    private var editing = false
    /** С нажатия «Активировать заново» уже была попытка: её провал показываем и поля не прячем, успех - сбрасывает [editing]. */
    private var tried = false
    private val pairPort: EditText
    private val code: EditText
    private val connectPort: EditText
    private var awaitingPermission = false
    /** Доступ активирован и попытка не идёт: заголовок стал зелёным «Активировано». Обновляется в [refresh]. */
    var ready = false
        private set
    /** Подпись основной кнопки: «Активировать» или «Активировать снова». Обновляется в [refresh]. */
    var activateLabel: String = c.getString(R.string.pa_button)
        private set
    /** Номер попытки, для которой журнал уже запрошен в этой сессии экрана: тик идёт каждые 500 мс. */
    private var collected: String? = null

    init {
        title = c.text(c.getString(R.string.pa_title), 24f, 600).apply { letterSpacing = -0.01f; lineHeight = c.dp(30) }
        status = c.text("", 16f, 600)
        activate = if (embedded) c.primaryButton(c.getString(R.string.pa_button)) else c.primaryButton(c.getString(R.string.pa_button), heightDp = 52, sp = 16f)
        activate.setOnClickListener { if (embedded) onActivate() else onActivateCard() }
        cancel = c.tonalButton(c.getString(R.string.pa_cancel)).apply { setOnClickListener { PhoneActivation.cancel(c) } }
        manualToggle = c.containerButton(c.getString(R.string.pa_manual_toggle)).apply {
            setOnClickListener { manualBox.visibility = if (manualBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        }
        manualBox = c.vbox(if (embedded) 8 else 12)
        forget = c.linkButton(c.getString(R.string.pa_forget), 48, 15f).apply {
            setOnClickListener {
                PhoneActivation.forgetPairing(c)
                Toast.makeText(c, R.string.pa_forget_done, Toast.LENGTH_SHORT).show()
                refresh()
            }
        }
        again = c.outlineButton(c.getString(R.string.pa_again), heightDp = 52, sp = 16f).apply {
            setOnClickListener { editing = true; tried = false; refresh() }
        }
        activationTitle = c.sectionTitle(c.getString(R.string.pa_card_title))
        card = c.vbox(12).apply { background = c.shape(c.clr(R.color.surf), 20); pad(c, 16, 16, 16, 16) }
        if (embedded) {
            // та же раскладка, что у шагов онбординга (StepParts): заголовок, ход попытки, макет экрана, нумерованный список, пояснение, кнопки
            view.addView(status, lp(WRAP, WRAP).margins(c, 0, 0, 8, 8))
            view.addView(c.stepMockCard(Mocks.developerOptions(c), compact = true), lp(MATCH, WRAP))
            steps = c.vbox().also { view.addView(it, lp(MATCH, WRAP).margins(c, 0, 18, 0, 0)) }
            view.addView(c.stepHint(c.getString(hintRes)), lp(MATCH, WRAP))
            view.addView(activate, c.lpDp(MATCH, 64).margins(c, 0, 8, 0, 0))
            view.addView(cancel, c.lpDp(MATCH, 52))
            view.addView(manualToggle, c.lpDp(MATCH, 56))
            manualBox.visibility = View.GONE
            manualBox.addView(c.text(c.getString(R.string.pa_manual_hint), 13f, 400, c.clr(R.color.on2)), lp(WRAP, WRAP).margins(c, 8, 0, 8, 0))
            pairPort = field(c.getString(R.string.pa_field_pair_port))
            code = field(c.getString(R.string.pa_field_code))
            connectPort = field(c.getString(R.string.pa_field_connect_port))
            listOf(pairPort, code, connectPort).forEach { manualBox.addView(it, c.lpDp(MATCH, 52)) }
            manualBox.addView(c.tonalButton(c.getString(R.string.pa_manual_go)).apply { setOnClickListener { onManual() } }, c.lpDp(MATCH, 52))
            view.addView(manualBox, lp(MATCH, WRAP))
            view.addView(forget, c.lpDp(MATCH, 48))
        } else {
            // Названия полей заданы владельцем продукта и расходятся с терминами adb, привязка по окнам телефона:
            //  1) «Порт сопряжения» (основное окно «Отладки по Wi-Fi») - это порт adb connect  -> connectPort;
            //  2) «Код подключения» - код сопряжения из всплывающего окна                        -> code;
            //  3) «Порт подключения» (всплывающее окно с кодом) - это порт adb pair              -> pairPort.
            steps = c.vbox()
            connectPort = field("43313", true)
            code = field("278263", true)
            pairPort = field("43331", true)
            fun labeled(label: Int, f: EditText) = c.vbox(6).apply {
                addView(c.text(c.getString(label), 13f, 400, c.clr(R.color.on2)))
                addView(f, c.lpDp(MATCH, 48))
            }
            manualBox.addView(labeled(R.string.pa_card_port_main, connectPort), lp(MATCH, WRAP))
            manualBox.addView(View(c).apply { background = c.shape(c.clr(R.color.surf2), 1) }, c.lpDp(c.dp(64), 2).apply { gravity = Gravity.CENTER_HORIZONTAL })
            manualBox.addView(labeled(R.string.pa_card_code, code), lp(MATCH, WRAP))
            manualBox.addView(labeled(R.string.pa_card_port_popup, pairPort), lp(MATCH, WRAP))
            card.addView(manualBox, lp(MATCH, WRAP))
            card.addView(status, lp(MATCH, WRAP))
            card.addView(activate, c.lpDp(MATCH, 52))
            card.addView(cancel, c.lpDp(MATCH, 52))
            view.addView(activationTitle, lp(WRAP, WRAP))
            view.addView(card, lp(MATCH, WRAP))
            view.addView(again, c.lpDp(MATCH, 52).margins(c, 0, 8, 0, 0))
        }
        refresh()
    }

    /** Из тика экрана (500 мс) и onShow: все проверки дешёвые. */
    fun refresh() {
        val live = PhoneActivation.status
        val access = DelegatedDesktopAccess.status(c)
        val paired = state.paired
        val busy = PhoneActivation.busy
        val failed = !busy && live.step == PhoneActivation.Step.FAILED &&
            (access != DelegatedDesktopAccess.Status.READY || (!embedded && editing && tried))
        val (text, color) = when {
            busy -> c.getString(stepText(live.step)) to R.color.warn
            failed ->
                c.getString(R.string.pa_s_failed, live.detail ?: c.getString(live.reason?.messageRes ?: AdbReason.INTERNAL.messageRes)) to R.color.warn
            else -> attempt(access, state)
        }
        // заголовок и статус в одном: «Активировано» встаёт на место призыва, отдельная строка - только ход попытки и ошибки
        ready = !busy && access == DelegatedDesktopAccess.Status.READY
        title.text = c.getString(if (ready) R.string.bm_act_on else R.string.pa_title)
        title.setTextColor(c.clr(if (ready) R.color.ok else R.color.on))
        // в карточке «Режима» «доступ потерян» говорит плашка сверху (как «не активирован»), здесь только ход попытки и ошибки
        val plain = !failed && (ready || (!busy && (text == c.getString(R.string.bm_act_off) || (!embedded && text == c.getString(R.string.bm_act_lost)))))
        status.text = text
        status.setTextColor(c.clr(color))
        status.visibility = if (plain) View.GONE else View.VISIBLE
        if (embedded && stepsPaired != paired) {
            // сопряжённому телефону код не нужен: шаги 2 и 3 заменяет одна строка
            stepsPaired = paired
            steps.removeAllViews()
            val items = if (paired) listOf(c.getString(R.string.pa_step_paired))
                else unpairedSteps ?: listOf(R.string.pa_step_1, R.string.pa_step_2, R.string.pa_step_3).map { c.getString(it) }
            steps.addView(c.numberedList(items), lp(MATCH, WRAP))
        }
        activateLabel = c.getString(if (paired || access == DelegatedDesktopAccess.Status.READY) R.string.pa_button_again else R.string.pa_button)
        if (!embedded) {
            if (busy) tried = true
            else if (ready && tried && live.step != PhoneActivation.Step.FAILED) { editing = false; tried = false }
            // активированному телефону поля не нужны, пока не нажато «Активировать заново»
            val fields = busy || !ready || editing
            activationTitle.visibility = if (fields) View.VISIBLE else View.GONE
            card.visibility = if (fields) View.VISIBLE else View.GONE
            again.visibility = if (fields) View.GONE else View.VISIBLE
            activate.visibility = if (busy) View.GONE else View.VISIBLE
            cancel.visibility = if (busy) View.VISIBLE else View.GONE
            return
        }
        (activate.getChildAt(0) as TextView).text = activateLabel
        activate.visibility = View.GONE
        cancel.visibility = View.GONE
        manualToggle.visibility = View.GONE
        if (busy) manualBox.visibility = View.GONE
        forget.visibility = if (paired && !busy) View.VISIBLE else View.GONE
    }

    /** Итог последней попытки после перезапуска приложения: показываем по состоянию доступа, а не по сообщению. */
    private fun attempt(access: DelegatedDesktopAccess.Status, state: PhoneActivationState): Pair<String, Int> {
        val nonce = state.nonce
        if (nonce != null) {
            when (state.progress(access == DelegatedDesktopAccess.Status.READY)) {
                PhoneActivationPolicy.Progress.READY -> state.clear()
                PhoneActivationPolicy.Progress.PENDING ->
                    return c.getString(R.string.pa_s_pending) to R.color.warn
                PhoneActivationPolicy.Progress.EXPIRED -> {
                    // Перезапуск мог прервать чтение журнала: просим один раз, дальше показываем что есть.
                    if (!state.failureChecked && collected != nonce) {
                        collected = nonce
                        PhoneActivation.collectFailure(c)
                    }
                    val why = state.failure
                    if (access != DelegatedDesktopAccess.Status.READY) {
                        return (if (why != null) c.getString(R.string.pa_s_expired_why, why) else c.getString(R.string.pa_s_expired)) to R.color.warn
                    }
                    state.clear()
                }
            }
        }
        return when (access) {
            DelegatedDesktopAccess.Status.READY -> c.getString(R.string.bm_act_on) to R.color.ok
            DelegatedDesktopAccess.Status.PERMISSION_LOST -> c.getString(R.string.bm_act_lost) to R.color.warn
            DelegatedDesktopAccess.Status.INACTIVE -> c.getString(R.string.bm_act_off) to R.color.warn
        }
    }

    private fun stepText(step: PhoneActivation.Step): Int = when (step) {
        PhoneActivation.Step.WAIT_CODE -> R.string.pa_s_wait_code
        PhoneActivation.Step.PAIRING -> R.string.pa_s_pairing
        PhoneActivation.Step.CONNECTING -> R.string.pa_s_connecting
        PhoneActivation.Step.STARTING -> R.string.pa_s_starting
        else -> R.string.pa_s_searching
    }

    // --- запуск ---

    private fun missingPermissions(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            add(Manifest.permission.POST_NOTIFICATIONS)
        // Android 17: без разрешения mDNS-поиск портов режется молча, сам loopback к adbd его не требует
        if (Build.VERSION.SDK_INT >= 37 && c.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED)
            add(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }

    /** Кнопки шага онбординга: те же действия, что у кнопок блока. */
    fun activateNow() = onActivate()

    fun cancelNow() = PhoneActivation.cancel(c)

    fun toggleManual() {
        if (PhoneActivation.busy) return
        manualBox.visibility = if (manualBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun onActivate() {
        if (PhoneActivation.busy) return
        val ask = missingPermissions()
        if (ask.isNotEmpty()) {
            awaitingPermission = true
            host.requestPermissions(ask.toTypedArray(), REQ_PHONE_ACTIVATION)
            return
        }
        begin()
    }

    /** Результат системного запроса: отказ не блокирует, у человека остаётся ручной ввод. */
    fun onPermissionResult() {
        if (!awaitingPermission) return
        awaitingPermission = false
        begin()
    }

    private fun begin() {
        val needsCode = !state.paired
        com.yegorkapomidorka.headswap.AppLog.i("PHONE activate paired=${state.paired} ${VdmDesktop.debugSettingsRaw(c)} " +
            "usbMissing=${VdmDesktop.usbDebugMissing(c)} notif=${c.getSystemService(NotificationManager::class.java).areNotificationsEnabled()}")
        // Android сам гасит «Отладку по Wi-Fi» при смене сети и перезагрузке: сопряжённый телефон тогда стучится в
        // старый порт и за секунду падает с REFUSED (лог 2026-11-03) - ведём на экран отладки и говорим, что включить
        if (!needsCode && Settings.Global.getInt(c.contentResolver, ADB_WIFI_ENABLED, 1) == 0) {
            status.text = c.getString(R.string.pa_need_wifi_debug)
            status.setTextColor(c.clr(R.color.warn))
            status.visibility = View.VISIBLE
            if (!view.isAttachedToWindow) Toast.makeText(c, R.string.pa_need_wifi_debug, Toast.LENGTH_LONG).show()
            runCatching { c.startActivity(PhoneActivation.developerSettingsIntent()) }
            return
        }
        // Android 17: без отладки по USB Samsung останавливает adbd при подключении ГУ, и экран машины гаснет с телефоном
        if (VdmDesktop.usbDebugMissing(c)) {
            status.text = c.getString(R.string.pa_need_usb_debug)
            status.setTextColor(c.clr(R.color.warn))
            status.visibility = View.VISIBLE
            if (!view.isAttachedToWindow) Toast.makeText(c, R.string.pa_need_usb_debug, Toast.LENGTH_LONG).show()
            runCatching { c.startActivity(PhoneActivation.developerSettingsIntent()) }
            return
        }
        if (needsCode && !c.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            status.text = c.getString(R.string.pa_need_notif)
            status.setTextColor(c.clr(R.color.warn))
            manualBox.visibility = View.VISIBLE
            // блок без показа (кнопка на главном экране): статус никто не увидит, говорим всплывающей строкой
            if (!view.isAttachedToWindow) Toast.makeText(c, R.string.pa_need_notif, Toast.LENGTH_LONG).show()
            return
        }
        PhoneActivation.start(c)
        // код сопряжения вводят в уведомлении над системным окном: ведём человека на экран отладки
        if (needsCode) runCatching { c.startActivity(PhoneActivation.developerSettingsIntent()) }
        refresh()
    }

    /** Кнопка карточки: все поля пусты - обычная активация (код из уведомления), иначе ручная с введёнными значениями. */
    private fun onActivateCard() {
        if (listOf(pairPort, code, connectPort).all { it.text.isNullOrBlank() }) onActivate() else onManual()
    }

    private fun onManual() {
        if (PhoneActivation.busy) return
        val pair = pairPort.text.toString().toIntOrNull() ?: 0
        val connect = connectPort.text.toString().toIntOrNull() ?: 0
        val digits = code.text.toString().trim()
        if (!state.paired) {
            if (!PhoneActivationPolicy.isValidPort(pair)) { pairPort.error = c.getString(R.string.pa_field_bad_port); return }
            if (!PhoneActivationPolicy.isValidCode(digits)) { code.error = c.getString(R.string.pa_field_bad_code); return }
        } else if (!PhoneActivationPolicy.isValidPort(connect)) {
            connectPort.error = c.getString(R.string.pa_field_bad_port)
            return
        }
        if (connect != 0 && !PhoneActivationPolicy.isValidPort(connect)) { connectPort.error = c.getString(R.string.pa_field_bad_port); return }
        PhoneActivation.start(c, if (state.paired) 0 else pair, if (state.paired) null else digits, connect)
        code.text.clear()
        refresh()
    }

    private companion object {
        /** Уведомления (ввод кода) и локальная сеть (mDNS-поиск портов) перед активацией; 38-41 заняты в SettingsSectionScreen и CarPairing. */
        const val REQ_PHONE_ACTIVATION = 42

        /** Settings.Global.ADB_WIFI_ENABLED - скрытая константа, читать её приложению можно. */
        const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    }

    /** [outlined] - поле карточки «Режима»: рамка на фоне экрана; иначе плашка surf2 (онбординг). */
    private fun field(hint: String, outlined: Boolean = false): EditText = EditText(c).apply {
        this.hint = hint
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(c.clr(R.color.on))
        setHintTextColor(c.clr(R.color.on2))
        background = if (outlined) c.shape(c.clr(R.color.bg), 12, c.clr(R.color.line), 1) else c.shape(c.clr(R.color.surf2), 14)
        pad(c, if (outlined) 14 else 16, 0, if (outlined) 14 else 16, 0)
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_NUMBER
        typeface = c.sans(400)
    }
}
