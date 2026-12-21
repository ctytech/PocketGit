package com.pocketgit.host.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.pocketgit.host.PocketGitApp
import com.pocketgit.host.data.SettingsKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Optional always-on behaviour for an old phone used as a home server:
 * after Android finishes booting, restart the foreground PocketGit service
 * when the user enabled "Resume after reboot".
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        val app = context.applicationContext as PocketGitApp
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val enabled = app.container.db.settings().get(SettingsKeys.AUTO_START)?.toBooleanStrictOrNull() == true
                if (enabled) {
                    val start = Intent(context, PocketGitService::class.java)
                    ContextCompat.startForegroundService(context, start)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
