package com.continuum.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.continuum.android.data.ContinuumStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = ContinuumStore(context.applicationContext).preferencesFlow.first()
                if (prefs.pairedPC != null && prefs.persistentServiceEnabled) {
                    ContinuumForegroundService.start(context.applicationContext)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
