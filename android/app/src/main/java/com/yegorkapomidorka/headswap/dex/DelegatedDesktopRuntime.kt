// Ported from SadykovIV/headswap_desk (GPL-3.0), author Ildar Sadykov.
package com.yegorkapomidorka.headswap.dex

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.view.InputEvent
import android.view.Surface

/** Real app Context only: no shell attribution, app_process workarounds, commands or UiAutomation IPC. */
internal class DelegatedDesktopRuntime(private val context: Context, private val inputGateway: IDelegatedInputGateway) {
    private val displays = checkNotNull(context.getSystemService(DisplayManager::class.java))
    // TestApi input access is process-local. Only the instrumented main process may
    // set display/actionButton; this ordinary helper owns and releases the producers.
    private val inputLeases = HashMap<Int, IBinder>() // Worker only, just like the display leases.
    // 高德车机界面所在的子屏：id -> 父屏 id，以及最后一次成功下发的 screenMode。仅工作线程访问，与 leases 一致。
    private val carShellDisplays = HashMap<Int, Int>()
    private val carShellMode = HashMap<Int, Int>()

    // TRUSTED / DESTROY_CONTENT / SUPPORTS_TOUCH are permission-gated platform flags omitted by the public SDK IntDef.
    @SuppressLint("WrongConstant")
    fun createDisplay(surface: Surface, width: Int, height: Int, density: Int, mode: Int): OwnedDisplay {
        DelegatedDesktopPolicy.requireMode(mode)
        val name = "HeadSwap ${DesktopModePolicy.label(mode)}"
        if (mode == DesktopModePolicy.ANDROID_DESKTOP) deviceDisplay(surface, name, width, height, density,
            DesktopModePolicy.displayFlags(mode, Build.VERSION.SDK_INT, alwaysUnlocked = false))?.let { return it }
        return LocalDisplay(checkNotNull(displays.createVirtualDisplay(name, width, height, density, surface,
            DesktopModePolicy.displayFlags(mode, Build.VERSION.SDK_INT, DelegatedDesktopAccess.canKeepUnlocked(context)))) {
            "Android отклонил доверенный виртуальный экран"
        })
    }

    /**
     * Этап B: дисплей внутри VirtualDevice shell-хоста (своя группа на Android 17). Блокировку снимает
     * LOCK_STATE_ALWAYS_UNLOCKED устройства, OWN_DISPLAY_GROUP / ALWAYS_UNLOCKED хост снимает сам. null - обычный путь.
     */
    private fun deviceDisplay(surface: Surface, name: String, width: Int, height: Int, density: Int, flags: Int): OwnedDisplay? {
        if (!VdmDesktop.supported) return null
        val owner = Binder()
        val id = runCatching { inputGateway.createDeviceDisplay(surface, name, width, height, density, flags, owner) }.getOrDefault(-1)
        if (id <= 0) return null
        return runCatching { GatewayDisplay(inputGateway, id, owner, displays) }.getOrElse {
            android.util.Log.w("HeadSwap", "VDM display $id not visible in :delegated", it)
            runCatching { inputGateway.releaseDeviceDisplay(id) }
            null
        }
    }

    // TRUSTED / DESTROY_CONTENT / SUPPORTS_TOUCH are permission-gated platform flags
    // omitted by the public SDK IntDef. The shared engine verifies the returned display.
    @SuppressLint("WrongConstant")
    fun createChildDisplay(surface: Surface, width: Int, height: Int, density: Int): OwnedDisplay {
        val name = "HeadSwap navigator widget"
        deviceDisplay(surface, name, width, height, density, EmbeddedDisplayPolicy.displayFlags(Build.VERSION.SDK_INT, false))?.let { return it }
        return LocalDisplay(checkNotNull(displays.createVirtualDisplay(name, width, height, density,
            surface, EmbeddedDisplayPolicy.displayFlags(Build.VERSION.SDK_INT, DelegatedDesktopAccess.canKeepUnlocked(context)))) {
            "Android отклонил экран виджета"
        })
    }

    fun inject(event: InputEvent, id: Int, actionButton: Int = 0) {
        check(id > 0) { "Ввод на основной экран запрещён" }
        inputGateway.injectInput(id, checkNotNull(inputLeases[id]) { "Экран ввода уже закрыт" }, event, actionButton)
    }

    fun registerParentDisplay(id: Int, token: IBinder, width: Int, height: Int) {
        check(id > 0 && !inputLeases.containsKey(id)) { "Неверный собственный экран ввода" }
        // Remember before IPC: if registration succeeded but its reply was lost, cleanup
        // must still revoke this exact token before releasing the producer.
        inputLeases[id] = token
        inputGateway.registerParent(id, token, width, height)
    }

    fun registerChildDisplay(parentId: Int, id: Int, token: IBinder, width: Int, height: Int) {
        EmbeddedDisplayPolicy.requireChildId(id, parentId)
        check(inputLeases.containsKey(parentId) && !inputLeases.containsKey(id)) { "Родительский экран ввода уже закрыт" }
        inputLeases[id] = token
        inputGateway.registerChild(parentId, id, token, width, height)
    }

    fun resizeRegisteredDisplay(id: Int, token: IBinder, width: Int, height: Int) {
        check(inputLeases[id] == token) { "Экран ввода уже закрыт" }
        inputGateway.resizeDisplay(id, token, width, height)
        // 高德车机界面的窗口尺寸变了：给它补发同一个 singleTask intent，带上新的 screenMode。
        // Activity 不重启，intent 进入 onActivityNewIntent，那里重读 screenMode 并调用 setScreenMode。
        carShellDisplays[id]?.let { parentId -> syncCarScreenMode(id, parentId, width, height) }
    }

    fun unregisterDisplay(id: Int, token: IBinder) {
        if (inputLeases[id] != token) return
        inputLeases.remove(id)
        carShellDisplays.remove(id)
        carShellMode.remove(id)
        inputGateway.unregisterDisplay(id, token)
    }

    fun launchDesktop(mode: Int, id: Int) {
        val component = DelegatedDesktopPolicy.desktopComponent(mode, id, context.packageName)
        launch(id, ComponentName(component.packageName, component.className), component.ownActivity, requireLauncher = false)
    }

    fun launchChild(parentId: Int, id: Int, packageName: String, className: String, carUi: Boolean) {
        // Reuse explicit component validation without executing the resulting shell arguments.
        EmbeddedDisplayPolicy.launchCommand(id, parentId, context.applicationInfo.uid / 100000, packageName, className)
        val fullClassName = if (className.startsWith('.')) packageName + className else className
        // Алиса - не LAUNCHER-activity: открывается по ASSIST, список запуска её не знает
        val assist = EmbeddedDisplayPolicy.assistLaunch(packageName, fullClassName)
        // 高德车机界面的显式组件。只有用户选了「车机版」、并且那个类真的存在时才改道；
        // 高德版本换了类名（getActivityInfo 失败）就原样走上游手机版路径，不会把导航搞挂。
        val carComp = carShellComponent(packageName, fullClassName, carUi)
        val carShell = carComp != null
        // 记住父屏和启动时的模式；之后每次 resize 在 1 / 2 之间切换，不重启 Activity。
        val carMode = if (carShell) carScreenModeFor(id, parentId) else UcarBind.MODE_FULL
        if (carShell) {
            carShellDisplays[id] = parentId
            carShellMode[id] = carMode
            android.util.Log.i("HeadSwap", "UCAR register display=$id parent=$parentId startMode=$carMode")
        } else if (carShellDisplays.remove(id) != null) {
            // 这块屏被复用了（导航槽）：现在启动的是别的包，高德的登记已失效。否则下一次 resize
            // 会把 UcarMapActivity 的 intent 发进这块屏，把别人的地图顶掉。
            carShellMode.remove(id)
            android.util.Log.i("HeadSwap", "UCAR unregister display=$id: now $packageName")
        }
        launch(id, carComp ?: ComponentName(packageName, fullClassName), ownActivity = false,
            requireLauncher = !assist && !carShell, assist = assist, carShell = carShell, carMode = carMode)
    }

    /** 只有在开关打开、且组件是高德、且 UcarMapActivity 确实存在时才返回它；否则 null（走上游手机版路径）。 */
    private fun carShellComponent(packageName: String, className: String, carUi: Boolean): ComponentName? {
        if (!carUi || !UcarBind.isAmap(ComponentName(packageName, className))) return null
        val comp = ComponentName(UcarBind.PKG, UcarBind.CAR_ACT)
        return runCatching { context.packageManager.getActivityInfo(comp, 0) }.getOrNull()?.let {
            comp
        }.also { found ->
            if (found == null) android.util.Log.i("HeadSwap", "UCAR нет ${UcarBind.CAR_ACT}: остаётся телефонный интерфейс Amap")
        }
    }

    /** 尺寸 -> 模式：几乎占满整屏是完整界面（1），否则是卡片（2）。 */
    private fun carScreenModeFor(id: Int, parentId: Int, width: Int = -1, height: Int = -1): Int {
        val parent = displays.getDisplay(parentId) ?: return UcarBind.MODE_FULL
        val child = displays.getDisplay(id) ?: return UcarBind.MODE_FULL
        val parentSize = android.graphics.Point().also { @Suppress("DEPRECATION") parent.getRealSize(it) }
        val childSize = android.graphics.Point().also { @Suppress("DEPRECATION") child.getRealSize(it) }
        val w = if (width > 0) width else childSize.x
        val h = if (height > 0) height else childSize.y
        if (parentSize.x <= 0 || parentSize.y <= 0 || w <= 0 || h <= 0) return UcarBind.MODE_FULL
        val percent = w.toLong() * h * 100 / (parentSize.x.toLong() * parentSize.y)
        return if (percent >= CAR_FULL_SCREEN_PERCENT) UcarBind.MODE_FULL else UcarBind.MODE_CARD
    }

    /**
     * 切窗补发。模式没变不发；同一块屏只有一个待发任务，新的 resize 覆盖旧的（不去抖，靠模式短路）。
     */
    private fun syncCarScreenMode(id: Int, parentId: Int, width: Int, height: Int) {
        val mode = carScreenModeFor(id, parentId, width, height)
        if (carShellMode[id] == mode) return
        pendingModeSync.remove(id)?.let { modeSyncHandler.removeCallbacks(it) }
        val task = Runnable {
            pendingModeSync.remove(id)
            if (carShellMode[id] != mode) sendCarScreenMode(id, parentId, width, height, mode)
        }
        pendingModeSync[id] = task
        modeSyncHandler.postDelayed(task, MODE_SYNC_SETTLE_MS)
    }

    /**
     * 补发只带 NEW_TASK | SINGLE_TOP，**不带 CLEAR_TOP**：带它会 finish 掉压在高德车机主页之上的导航页，
     * 每切一次窗导航就断一次。清退只允许发生在用户主动重开导航（初次 launch）那一次。
     */
    private fun sendCarScreenMode(id: Int, parentId: Int, width: Int, height: Int, mode: Int) {
        val intent = Intent(Intent.ACTION_MAIN)
            .setComponent(ComponentName(UcarBind.PKG, UcarBind.CAR_ACT))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        UcarBind.apply(intent, mode)
        runCatching {
            check(context.getSystemService(ActivityManager::class.java).isActivityStartAllowedOnDisplay(context, id, intent)) {
                "Android не разрешил запуск приложения на собственном экране"
            }
            context.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle())
            carShellMode[id] = mode
            android.util.Log.i("HeadSwap", "UCAR screenMode=$mode display=$id ${width}x$height: intent sent")
        }.onFailure {
            android.util.Log.i("HeadSwap", "UCAR screenMode=$mode display=$id ${width}x$height: not sent, ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private val modeSyncHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private val pendingModeSync = java.util.concurrent.ConcurrentHashMap<Int, Runnable>()

    private fun launch(id: Int, component: ComponentName, ownActivity: Boolean, requireLauncher: Boolean,
                       assist: Boolean = false, carShell: Boolean = false, carMode: Int = UcarBind.MODE_FULL) {
        require(id > 0) { "Запуск на основном экране запрещён" }
        val pm = context.packageManager
        // выключенный компонент getActivityInfo без MATCH_DISABLED_COMPONENTS не найдёт; info.enabled - значение из манифеста,
        // у activity-alias, включённого на ходу (сменённая иконка Телеграма), там false
        val info = pm.getActivityInfo(component, 0)
        check(info.applicationInfo.enabled && (info.exported || ownActivity &&
            info.applicationInfo.uid == context.applicationInfo.uid && component.packageName == context.packageName)) {
            "Приложение рабочего стола отключено или не разрешает внешний запуск"
        }
        if (requireLauncher && !carShell) {
            val candidates = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(component.packageName), 0)
            check(candidates.any { it.activityInfo?.let { candidate ->
                candidate.packageName == component.packageName && candidate.name == component.className &&
                    candidate.exported && candidate.applicationInfo.enabled
            } == true }) { "Виджет принимает только доступное приложение из списка запуска" }
        }
        val action = if (assist) EmbeddedDisplayPolicy.assistAction(component.packageName, component.className) else Intent.ACTION_MAIN
        val intent = Intent(action).setComponent(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (requireLauncher && !carShell) intent.addCategory(Intent.CATEGORY_LAUNCHER)
        if (carShell) UcarBind.apply(intent, carMode)
        check(context.getSystemService(ActivityManager::class.java).isActivityStartAllowedOnDisplay(context, id, intent)) {
            "Android не разрешил запуск приложения на собственном экране"
        }
        val pkgOrientations = if (ownActivity) emptyList() else EmbeddedDisplayPolicy.packageOrientations(pm, component.packageName)
        val options = if (!ownActivity && EmbeddedDisplayPolicy.multiWindowLaunch(component.packageName, info.screenOrientation, pkgOrientations)) {
            // Без границ запуска: в многооконном режиме система держит их буквально, и окно не следует за размером плитки.
            ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle()
                .apply { putInt(EmbeddedDisplayPolicy.KEY_LAUNCH_WINDOWING_MODE, EmbeddedDisplayPolicy.WINDOWING_MULTI_WINDOW) }
        } else fullscreenOptions(id).toBundle()
        context.startActivity(intent, options)
    }

    /**
     * h658: с включёнными «окнами произвольной формы» / режимом рабочего стола (Sony, Android 14) система кладёт
     * лаунчер на наш дисплей портретным окном размером с телефон. Явно просим полноэкранный режим (hidden API,
     * WINDOWING_MODE_FULLSCREEN = 1) и, на случай отказа, границы на весь дисплей.
     */
    private fun fullscreenOptions(id: Int): ActivityOptions {
        val opts = ActivityOptions.makeBasic().setLaunchDisplayId(id)
        val mode = runCatching {
            ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType).invoke(opts, 1)
        }
        displays.getDisplay(id)?.let { d ->
            val size = android.graphics.Point().also { @Suppress("DEPRECATION") d.getRealSize(it) }
            if (size.x > 0 && size.y > 0) opts.setLaunchBounds(android.graphics.Rect(0, 0, size.x, size.y))
        }
        if (!fullscreenLogged) {
            fullscreenLogged = true
            android.util.Log.i("HeadSwap", "DESKTOP launch fullscreen windowingMode=${if (mode.isSuccess) "ok" else mode.exceptionOrNull()?.javaClass?.simpleName}")
        }
        return opts
    }
    @Volatile private var fullscreenLogged = false

    fun childTaskState(id: Int, packageName: String): Int {
        check(id > 0) { "Проверка основного экрана запрещена" }
        val token = inputLeases[id] ?: return -1
        return inputGateway.childTaskState(id, token, packageName)
    }

    /** Пакеты задач дочернего экрана, свежие первыми; null - Android не отдал или экран не опознан. */
    fun childTaskPackages(id: Int): List<String>? {
        check(id > 0) { "Проверка основного экрана запрещена" }
        val token = inputLeases[id] ?: return null
        return inputGateway.childTaskPackages(id, token)?.toList()
    }

    /** Приложение дочернего экрана прячет строку состояния: 1 да, 0 нет, -1 не удалось узнать. */
    fun childFullscreen(id: Int, packageName: String): Int {
        check(id > 0) { "Проверка основного экрана запрещена" }
        val token = inputLeases[id] ?: return -1
        return inputGateway.childFullscreen(id, token, packageName)
    }

    private companion object {
        /** 「窗口几乎占满整屏」的判定阈值，低于它按卡片处理（与库一 V114 一致）。 */
        const val CAR_FULL_SCREEN_PERCENT = 85L

        /** 切窗补发的合并窗口；0 = 不去抖（靠 carShellMode 短路，模式没变就不发）。 */
        const val MODE_SYNC_SETTLE_MS = 0L
    }
}
