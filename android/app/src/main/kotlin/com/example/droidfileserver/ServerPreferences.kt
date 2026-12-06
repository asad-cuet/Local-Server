package com.example.droidfileserver

import android.content.Context

internal object ServerPreferences {
    private const val PREFERENCES = "droidfile_server"
    private const val AUTO_START_ENABLED = "auto_start_enabled"
    private const val BOOT_START_MESSAGE = "boot_start_message"
    private const val SERVER_ENABLED = "server_enabled"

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
        return editor.commit()
    }

    fun bootStartMessage(context: Context): String? =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getString(BOOT_START_MESSAGE, null)

    fun setBootStartMessage(context: Context, message: String?) {
        val editor = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
        if (message == null) editor.remove(BOOT_START_MESSAGE)
        else editor.putString(BOOT_START_MESSAGE, message)
        editor.apply()
    }
}
