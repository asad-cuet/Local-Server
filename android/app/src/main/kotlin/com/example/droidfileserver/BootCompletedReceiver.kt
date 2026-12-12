package com.example.droidfileserver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        Log.i(TAG, "Broadcast received: action=$action")
        if (action != Intent.ACTION_BOOT_COMPLETED) return

        val autoStartEnabled = ServerPreferences.autoStartEnabled(context)
        val serverEnabled = ServerPreferences.serverEnabled(context)
        Log.i(
            TAG,
            "Boot preferences: autoStartEnabled=$autoStartEnabled serverEnabled=$serverEnabled",
        )
        if (!autoStartEnabled || !serverEnabled) {
            Log.i(TAG, "Skipping boot startup because automatic operation is disabled")
            return
        }

        val serviceIntent = Intent(context, HttpServerService::class.java)
            .setAction(HttpServerService.ACTION_BOOT_START)
        try {
            Log.i(TAG, "Requesting foreground server service after BOOT_COMPLETED")
            val component = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
            if (component == null) {
                recordStartFailure(context, IllegalStateException("startService returned null"))
                return
            }
            Log.i(TAG, "Boot service start accepted: ${component.flattenToShortString()}")
        } catch (error: IllegalStateException) {
            recordStartFailure(context, error)
        } catch (error: SecurityException) {
            recordStartFailure(context, error)
        } catch (error: RuntimeException) {
            recordStartFailure(context, error)
        }
    }

    private fun recordStartFailure(context: Context, error: Exception) {
        Log.e(TAG, "Boot service start failed: ${error.javaClass.simpleName}", error)
        ServerPreferences.setBootStartMessage(
            context,
            "Android blocked foreground-service startup. Allow Calculator to auto-launch and run in the background in device settings, then start the server manually.",
        )
    }

    private companion object {
        const val TAG = "CalculatorServer"
    }
}
