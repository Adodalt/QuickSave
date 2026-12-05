package com.quicksave.app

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

            if (serviceEnabled) {
                Log.i("BootReceiver", "QuickSave service was enabled, restarting background service...")
                val serviceIntent = Intent(context, ClipboardMonitorService::class.java)
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(serviceIntent)
                    } else {
                        context.startService(serviceIntent)
                    }
                } catch (e: Exception) {
                    Log.e("BootReceiver", "Failed to auto-restart service after boot: ${e.message}")
                }
            } else {
                Log.i("BootReceiver", "QuickSave service was disabled, not restarting.")
            }
        }
    }
}
