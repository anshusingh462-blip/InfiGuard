package com.infiguard.app.screening

import android.content.Context
import java.util.Calendar

object QuietHoursHelper {
    private const val PREF_QUIET_HOURS = "quiet_hours_enabled"

    fun isEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE)
            .getBoolean(PREF_QUIET_HOURS, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_QUIET_HOURS, enabled).apply()
    }

    fun isCurrentlyQuietHours(context: Context): Boolean {
        if (!isEnabled(context)) return false
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return hour >= 22 || hour < 7
    }
}
