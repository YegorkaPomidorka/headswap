package com.yegorkapomidorka.headswap.dex

import android.content.AttributionSource
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import java.io.File
import kotlin.system.exitProcess

/**
 * Общая часть shell-хостов uid 2000 ([VdmHostMain], [UinputHostMain]): передача binder приложению через его провайдер
 * (getContentProviderExternal -> call -> remove, как Shizuku) и выход, когда приложение умерло.
 * [callerTag] - метка хоста для AMS, [note] - лог хоста.
 */
internal class ShellHostLink(
    private val args: VdmHostPolicy.Args,
    private val callerTag: String,
    private val note: (String) -> Unit,
) {
    val user = Process.myUid() / 100000

    /** uid приложения, известен после первого [providerCall]. */
    var appUid = -1
        private set

    /** Прокси приложения держим в поле: linkToDeath снимается сам, когда прокси собрал GC, и хост пережил бы приложение. */
    private var client: IBinder? = null

    /** Отдаёт [host] приложению; когда приложение умрёт, зовёт [onAppDied] и завершает процесс. */
    fun deliver(method: String, host: IBinder, status: String, onAppDied: () -> Unit): Boolean {
        if (!appAlive()) { note("процесс приложения ${args.appPid} уже завершён"); return false }
        return try {
            val reply = providerCall(method, Bundle().apply {
                putBinder(VdmDesktop.EXTRA_HOST, host)
                putString(VdmDesktop.EXTRA_STATUS, status)
            })
            val app = reply?.getBinder(VdmDesktop.EXTRA_CLIENT)
            if (reply?.getBoolean(VdmDesktop.EXTRA_ACCEPTED) != true || app == null) { note("приложение отказало"); return false }
            client = app
            app.linkToDeath({
                note("приложение завершилось, выхожу")
                onAppDied()
                exitProcess(0)
            }, 0)
            note("binder отдан приложению uid=$appUid")
            true
        } catch (e: Throwable) {
            note("передача не удалась: ${e.describe()}")
            false
        }
    }

    /** Вызов нашего провайдера только у живого проверенного процесса (иначе AMS поднял бы приложение без активации). */
    fun providerCall(method: String, extras: Bundle): Bundle? {
        check(appAlive()) { "процесс приложения ${args.appPid} завершён" }
        val authority = args.packageName + ".vdmhost"
        val am = Class.forName("android.app.IActivityManager\$Stub").getMethod("asInterface", IBinder::class.java)
            .invoke(null, shellService("activity"))!!
        try {
            val holder = am.javaClass.getMethod("getContentProviderExternal", String::class.java, Int::class.javaPrimitiveType,
                IBinder::class.java, String::class.java).invoke(am, authority, user, null, callerTag)
                ?: error("провайдер $authority не найден")
            val info = holder.javaClass.getField("info").get(holder) as android.content.pm.ProviderInfo
            check(info.packageName == args.packageName) { "провайдер чужого пакета ${info.packageName}" }
            appUid = info.applicationInfo.uid
            val provider = checkNotNull(holder.javaClass.getField("provider").get(holder)) { "провайдер не ответил" }
            val call = Class.forName("android.content.IContentProvider").getMethod("call", AttributionSource::class.java,
                String::class.java, String::class.java, String::class.java, Bundle::class.java)
            return call.invoke(provider, AttributionSource.Builder(Process.myUid()).setPackageName(SHELL_PACKAGE).build(),
                authority, method, null, extras) as Bundle?
        } finally {
            runCatching {
                am.javaClass.getMethod("removeContentProviderExternalAsUser", String::class.java, IBinder::class.java,
                    Int::class.javaPrimitiveType).invoke(am, authority, null, user)
            }
        }
    }

    private fun appAlive(): Boolean = runCatching {
        File("/proc/${args.appPid}/cmdline").readBytes().takeWhile { it != 0.toByte() }.toByteArray()
            .toString(Charsets.UTF_8) == args.packageName
    }.getOrDefault(false)

    companion object {
        const val SHELL_PACKAGE = "com.android.shell"
    }
}

internal fun shellService(name: String): IBinder = checkNotNull(Class.forName("android.os.ServiceManager")
    .getMethod("getService", String::class.java).invoke(null, name) as IBinder?) { "нет сервиса $name" }

internal fun Throwable.describe(): String {
    val cause = (this as? java.lang.reflect.InvocationTargetException)?.targetException ?: this
    return "${cause.javaClass.simpleName}: ${cause.message}".take(300)
}
