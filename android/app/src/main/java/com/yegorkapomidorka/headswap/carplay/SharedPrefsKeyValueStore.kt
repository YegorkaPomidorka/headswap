package com.yegorkapomidorka.headswap.carplay

import android.content.Context
import android.content.SharedPreferences

/**
 * [KeyValueStore] поверх SharedPreferences. Корень = файл [base], [scope] = файл `${base}_$name`.
 * Ключ pairing (Ed25519 в scope [IDENTITY_SCOPE]) пишется через commit(): потеря ключа = новое сопряжение с ГУ.
 * Остальное (память MFi и аудиопрофилей) - apply().
 */
class SharedPrefsKeyValueStore private constructor(
    private val context: Context,
    private val base: String,
    private val name: String,
    private val sync: Boolean,
) : KeyValueStore {
    constructor(context: Context, base: String = "carplay") : this(context.applicationContext, base, base, false)

    private val prefs: SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun scope(name: String): KeyValueStore =
        SharedPrefsKeyValueStore(context, base, "${base}_$name", sync = name == IDENTITY_SCOPE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun getInt(key: String, default: Int): Int = prefs.getInt(key, default)

    override fun getBoolean(key: String, default: Boolean): Boolean = prefs.getBoolean(key, default)

    override fun putString(key: String, value: String) = write { putString(key, value) }

    override fun putInt(key: String, value: Int) = write { putInt(key, value) }

    override fun putBoolean(key: String, value: Boolean) = write { putBoolean(key, value) }

    override fun remove(key: String) = write { remove(key) }

    override fun clear() = write { clear() }

    override fun all(): Map<String, Any?> = prefs.all

    private fun write(edit: SharedPreferences.Editor.() -> Unit) {
        val e = prefs.edit().apply(edit)
        if (sync) e.commit() else e.apply()
    }

    private companion object {
        /** Имя scope, в который AirPlayClient кладёт pairingId и privateKey. */
        const val IDENTITY_SCOPE = "airplay_identity"
    }
}
