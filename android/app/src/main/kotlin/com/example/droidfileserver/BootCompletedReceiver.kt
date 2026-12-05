package com.example.droidfileserver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!ServerPreferences.autoStartEnabled(context)) return

        val serviceIntent = Intent(context, HttpServerService::class.java)
            .putExtra(HttpServerService.EXTRA_WAIT_FOR_WIFI, true)
        try {
            if (context.startService(serviceIntent) == null) {
                recordStartFailure(context, IllegalStateException("startService returned null"))
                return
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
            "Android blocked notification-free startup. Open the app and start the server manually.",
        )
    }

    private companion object {
        const val TAG = "DroidFileBoot"
    }
}
