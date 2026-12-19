package com.imu.pullup.task

import android.content.Context

/** [PrefsStore] on top of SharedPreferences. Never throws. */
class SharedPrefsStore(context: Context) : PrefsStore {
    private val prefs = context.applicationContext.getSharedPreferences("imu_app", Context.MODE_PRIVATE)

    override fun getString(key: String): String? = try {
        prefs.getString(key, null)
    } catch (_: Exception) {
        null
    }

    override fun putString(key: String, value: String) {
        try {
            prefs.edit().putString(key, value).apply()
        } catch (_: Exception) {
        }
    }
}
