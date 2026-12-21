package com.skippy.adskipper.data

import android.content.Context
import android.content.SharedPreferences

class SkippyPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isAutoSkipEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SKIP_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SKIP_ENABLED, value).apply()

    var isMuteDuringAdsEnabled: Boolean
        get() = prefs.getBoolean(KEY_MUTE_DURING_ADS, false)
        set(value) = prefs.edit().putBoolean(KEY_MUTE_DURING_ADS, value).apply()

    var adsSkippedCount: Int
        get() = prefs.getInt(KEY_ADS_SKIPPED_COUNT, 0)
        private set(value) = prefs.edit().putInt(KEY_ADS_SKIPPED_COUNT, value).apply()

    var lastSkipTimestampMs: Long
        get() = prefs.getLong(KEY_LAST_SKIP_TIMESTAMP, 0L)
        private set(value) = prefs.edit().putLong(KEY_LAST_SKIP_TIMESTAMP, value).apply()

    fun recordAdSkipped(nowMs: Long = System.currentTimeMillis()) {
        prefs.edit()
            .putInt(KEY_ADS_SKIPPED_COUNT, adsSkippedCount + 1)
            .putLong(KEY_LAST_SKIP_TIMESTAMP, nowMs)
            .apply()
    }

    fun resetStats() {
        prefs.edit()
            .putInt(KEY_ADS_SKIPPED_COUNT, 0)
            .putLong(KEY_LAST_SKIP_TIMESTAMP, 0L)
            .apply()
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        private const val PREFS_NAME = "skippy_prefs"
        const val KEY_AUTO_SKIP_ENABLED = "auto_skip_enabled"
        const val KEY_MUTE_DURING_ADS = "mute_during_ads"
        const val KEY_ADS_SKIPPED_COUNT = "ads_skipped_count"
        const val KEY_LAST_SKIP_TIMESTAMP = "last_skip_timestamp"
    }
}
