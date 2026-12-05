package com.example.droidfileserver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!ServerPreferences.autoStartEnabled(context)) return

        if (!ServerNotificationAccess.canShow(context)) {
            ServerPreferences.setBootStartMessage(
                context,
                "Automatic start was skipped because server notifications are disabled. " +
                    "Allow notifications, then start the server manually.",
            )
            return
        }

        val serviceIntent = Intent(context, FileServerService::class.java)
            .putExtra(FileServerService.EXTRA_WAIT_FOR_WIFI, true)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
            ServerPreferences.setBootStartMessage(context, null)
        } catch (error: IllegalStateException) {
            recordStartFailure(context, error)
        } catch (error: SecurityException) {
            recordStartFailure(context, error)
        }
    }

    private fun recordStartFailure(context: Context, error: Exception) {
        Log.e(TAG, "The server could not be restored after reboot", error)
        ServerPreferences.setBootStartMessage(
            context,
            "Android blocked automatic server startup. Open the app and start the server manually.",
        )
    }

    private companion object {
        const val TAG = "DroidFileBoot"
    }
}
