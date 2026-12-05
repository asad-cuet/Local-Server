package com.example.droidfileserver

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

internal const val SERVER_NOTIFICATION_CHANNEL_ID = "droidfile_server"

internal object ServerPreferences {
    private const val PREFERENCES = "droidfile_server"
    private const val AUTO_START_ENABLED = "auto_start_enabled"
    private const val BOOT_START_MESSAGE = "boot_start_message"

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

internal object ServerNotificationAccess {
    fun canShow(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = manager.getNotificationChannel(SERVER_NOTIFICATION_CHANNEL_ID)
            if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) {
                return false
            }
        }
        return true
    }
}
