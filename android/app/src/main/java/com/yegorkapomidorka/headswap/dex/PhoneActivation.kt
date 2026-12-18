package com.yegorkapomidorka.headswap.dex

import android.content.Context
import android.content.Intent
import com.yegorkapomidorka.headswap.AppLog
import com.yegorkapomidorka.headswap.aa.AaPrefs
import com.yegorkapomidorka.headswap.aa.BridgeMode

/** What the settings screen sees and asks of the on-phone activation (the work itself is [PhoneActivationService]). */
object PhoneActivation {
    enum class Step { IDLE, SEARCHING, WAIT_CODE, PAIRING, CONNECTING, STARTING, FAILED }

    /** [detail] is the launcher's own failure line when the phone reported one. */
    class Status(val step: Step, val reason: AdbReason? = null, val detail: String? = null)

    @Volatile
    var status: Status = Status(Step.IDLE)
        internal set

    val busy: Boolean get() = status.step.let { it != Step.IDLE && it != Step.FAILED }

    /** Manual values are optional: ports from the two wireless-debugging screens and the code from the pairing dialog. */
    fun start(context: Context, pairPort: Int = 0, code: String? = null, connectPort: Int = 0) {
        if (busy) return
        context.startForegroundService(PhoneActivationService.intent(context, PhoneActivationService.ACTION_START)
            .putExtra(PhoneActivationService.EXTRA_PAIR_PORT, pairPort)
            .putExtra(PhoneActivationService.EXTRA_CODE, code)
            .putExtra(PhoneActivationService.EXTRA_CONNECT_PORT, connectPort))
    }

    /**
     * Из MainActivity.onResume (на переднем плане: из фона startForegroundService запрещён). Активация слетела,
     * а пара сохранена - тихо активироваться заново, без кода и уведомления с полем ответа (issue #285).
     */
    fun maybeAutoReactivate(context: Context) {
        val state = PhoneActivationState(context)
        val ready = DelegatedDesktopAccess.isReady(context)
        val now = System.currentTimeMillis()
        // пауза нужна только против петли неудач: удачная активация её снимает, иначе второй слёт за 5 мин молчит
        if (ready && state.autoTriedMs != 0L) state.autoTriedMs = 0
        val go = PhoneActivationPolicy.shouldAutoReactivate(DexPrefs(context).autoReactivate,
            AaPrefs(context).bridgeMode == BridgeMode.DESKTOP, ready, state.paired && PhoneAdb.hasIdentity(context),
            busy, state.progress(ready, now) == PhoneActivationPolicy.Progress.PENDING, state.autoTriedMs, now)
        if (!go) return
        state.autoTriedMs = now
        AppLog.i("PHONE авто-переактивация: запуск")
        context.startForegroundService(PhoneActivationService.intent(context, PhoneActivationService.ACTION_AUTO))
    }

    fun cancel(context: Context) {
        if (!busy) return
        context.startService(PhoneActivationService.intent(context, PhoneActivationService.ACTION_CANCEL))
    }

    /** An expired attempt: ask the phone's launcher log why. Needs the saved key and wireless debugging. */
    fun collectFailure(context: Context) {
        if (busy) return
        context.startForegroundService(PhoneActivationService.intent(context, PhoneActivationService.ACTION_COLLECT))
    }

    /** Forget the saved key: the next activation asks for a new pairing code. */
    fun forgetPairing(context: Context) {
        PhoneAdb.forget(context)
        PhoneActivationState(context).apply { paired = false; clear() }
        status = Status(Step.IDLE)
    }

    /** Opens the wireless-debugging screen where the pairing dialog lives. */
    fun developerSettingsIntent(): Intent =
        Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
