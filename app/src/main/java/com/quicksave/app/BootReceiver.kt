package com.quicksave.app

import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            Log.i("BootReceiver", "Device boot completed, checking service state...")

            val sharedPreferences = context.getSharedPreferences("quicksave_prefs", Context.MODE_PRIVATE)
            val serviceEnabled = sharedPreferences.getBoolean("service_enabled", false)

            if (!serviceEnabled) {
                Log.i("BootReceiver", "QuickSave service was disabled, not restarting.")
                return
            }

            // Android 15 (API 35+) forbids launching dataSync/mediaProcessing foreground services
            // from BOOT_COMPLETED receivers. QuickSave starts on demand via share sheet or app open.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                Log.i("BootReceiver", "Skipping auto-start on boot on Android 15+; service starts on demand.")
                return
            }

            Log.i("BootReceiver", "QuickSave service was enabled, restarting background service...")
            val serviceIntent = Intent(context, ClipboardMonitorService::class.java).apply {
                action = ClipboardMonitorService.ACTION_START_MONITOR
            }
            try {
                context.startForegroundService(serviceIntent)
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is ForegroundServiceStartNotAllowedException
                ) {
                    Log.w("BootReceiver", "OS blocked foreground service start from BOOT_COMPLETED: ${e.message}")
                } else {
                    Log.e("BootReceiver", "Failed to auto-restart service after boot: ${e.message}")
                }
            }
        }
    }
}
