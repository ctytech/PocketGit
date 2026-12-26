package com.pocketgit.host.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.app.PendingIntent
import android.os.Build
import android.util.Log
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.pocketgit.host.PocketGitApp
import com.pocketgit.host.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * Foreground service owning the embedded Ktor + sshd server.
 * Started/stopped from the Compose GUI; the notification is ongoing.
 */
class PocketGitService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val channelId = "pocketgit-server"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "PocketGit server", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("PocketGit server")
            .setContentText("Server is running")
            .setOngoing(true)
            // Tapping the notification opens the console.
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0,
                    Intent(this, com.pocketgit.host.MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(1001, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1001, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i("PocketGit", "PocketGitService.onStartCommand")
        val container = (application as PocketGitApp).container
        scope.launch {
            // start() logs why it failed; the console shows it.
            val up = try {
                container.server.start()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("PocketGit", "PocketGitServer.start() failed", e)
                container.logBuffer.log("ERROR", "Server start failed: ${e.message ?: e.javaClass.simpleName}")
                false
            }
            if (!up) {
                // A foreground service with nothing to serve would only claim
                // "Server is running" in its notification.
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        val container = runCatching { (application as PocketGitApp).container }.getOrNull()
        runCatching { container?.server?.stop() }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
