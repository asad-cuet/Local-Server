package com.example.droidfileserver

import android.content.Context
import android.provider.Settings
import android.util.Log

internal object ServerPreferences {
    private const val PREFERENCES = "droidfile_server"
    private const val AUTO_START_ENABLED = "auto_start_enabled"
    private const val BOOT_START_MESSAGE = "boot_start_message"
    private const val SERVER_ENABLED = "server_enabled"
    private const val KEEP_BACKGROUND_ENABLED = "keep_background_enabled"
    private const val WIFI_RECOVERY_ENABLED = "wifi_recovery_enabled"
    private const val LAST_BOOT_COUNT = "last_boot_count"

    fun serverEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(SERVER_ENABLED, true)

    fun setServerEnabled(context: Context, enabled: Boolean): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(SERVER_ENABLED, enabled)
            .commit()

    fun autoStartEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(AUTO_START_ENABLED, false)

    fun setAutoStartEnabled(context: Context, enabled: Boolean): Boolean {
        val editor = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(AUTO_START_ENABLED, enabled)
            .remove(BOOT_START_MESSAGE)
        currentBootCount(context)?.let { editor.putInt(LAST_BOOT_COUNT, it) }
        return editor.commit()
    }

    fun detectMissedBootStart(context: Context): Boolean {
        val bootCount = currentBootCount(context) ?: return false
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val previousBootCount = preferences.getInt(LAST_BOOT_COUNT, -1)
        if (previousBootCount == -1) {
            if (!preferences.edit().putInt(LAST_BOOT_COUNT, bootCount).commit()) {
                Log.e(TAG, "Could not persist the initial boot count")
            }
            return false
        }
        if (previousBootCount == bootCount) return false

        val shouldHaveStarted = preferences.getBoolean(AUTO_START_ENABLED, false) &&
            preferences.getBoolean(SERVER_ENABLED, true)
        val editor = preferences.edit().putInt(LAST_BOOT_COUNT, bootCount)
        if (shouldHaveStarted && preferences.getString(BOOT_START_MESSAGE, null) == null) {
            editor.putString(
                BOOT_START_MESSAGE,
                "The server has not been observed yet after reboot. The device may delay or block automatic startup. Allow Calculator to auto-launch and run in the background in device settings. Force-stop also blocks boot startup.",
            )
        }
        if (!editor.commit()) Log.e(TAG, "Could not persist the latest boot count")
        return shouldHaveStarted
    }

    fun recordBootStart(context: Context) {
        val bootCount = currentBootCount(context) ?: return
        if (!context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit()
                .putInt(LAST_BOOT_COUNT, bootCount)
                .remove(BOOT_START_MESSAGE)
                .commit()
        ) {
            Log.e(TAG, "Could not persist successful boot-service startup")
        }
    }

    fun keepBackgroundEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(KEEP_BACKGROUND_ENABLED, true)

    fun setKeepBackgroundEnabled(context: Context, enabled: Boolean): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEEP_BACKGROUND_ENABLED, enabled)
            .commit()

    fun wifiRecoveryEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(WIFI_RECOVERY_ENABLED, true)

    fun setWifiRecoveryEnabled(context: Context, enabled: Boolean): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(WIFI_RECOVERY_ENABLED, enabled)
            .commit()

    fun bootStartMessage(context: Context): String? =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getString(BOOT_START_MESSAGE, null)

    fun setBootStartMessage(context: Context, message: String?) {
        val editor = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
        if (message == null) editor.remove(BOOT_START_MESSAGE)
        else editor.putString(BOOT_START_MESSAGE, message)
        editor.apply()
    }

    private fun currentBootCount(context: Context): Int? =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            .takeIf { it >= 0 }

    private const val TAG = "CalculatorServer"
}
