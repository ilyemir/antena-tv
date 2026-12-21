package com.ilyemir.antena.data

import android.content.Context

/** Ultra hafif SharedPreferences sarmalayıcısı (DataStore yerine 0 ms başlangıç). */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    var lastChannelNumber: Int
        get() = sp.getInt(KEY_LAST_CHANNEL, 1)
        set(value) {
            sp.edit().putInt(KEY_LAST_CHANNEL, value).apply()
        }

    var lastSyncMs: Long
        get() = sp.getLong(KEY_LAST_SYNC, 0L)
        set(value) {
            sp.edit().putLong(KEY_LAST_SYNC, value).apply()
        }

    private companion object {
        const val NAME = "antena_prefs"
        const val KEY_LAST_CHANNEL = "last_channel"
        const val KEY_LAST_SYNC = "last_sync_ms"
    }
}
