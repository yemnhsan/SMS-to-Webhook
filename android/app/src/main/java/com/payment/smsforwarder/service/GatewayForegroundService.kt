package com.payment.smsforwarder.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.network.InboxClient
import com.payment.smsforwarder.ui.dashboard.DashboardActivity
import com.payment.smsforwarder.util.AppConstants
import com.payment.smsforwarder.util.InboxNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call

class GatewayForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var sseJob: Job? = null
    @Volatile
    private var activeSseCall: Call? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                AppConstants.NOTIFICATION_ID_FOREGROUND,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(AppConstants.NOTIFICATION_ID_FOREGROUND, notification)
        }

        restartInboxRealtimeListener()
        return START_STICKY
    }

    override fun onDestroy() {
        activeSseCall?.cancel()
        sseJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun restartInboxRealtimeListener() {
        activeSseCall?.cancel()
        sseJob?.cancel()

        val app = application as GatewayApp
        if (!app.secureSettings.isWebInboxConfigured()) return

        val streamUrl = app.secureSettings.resolvedInboxStreamUrl()

        sseJob = serviceScope.launch {
            if (streamUrl.isNotBlank()) {
                runSseLoop(app)
            } else {
                // Custom website API without SSE: poll gently every 45s while foreground service is active
                runPollingLoop(app)
            }
        }
    }

    private suspend fun runSseLoop(app: GatewayApp) {
        var backoffMs = 5_000L
        while (serviceScope.isActive && app.secureSettings.isWebInboxConfigured()) {
            val call = app.inboxClient.createSseCall(app.deviceId)
            if (call == null) {
                delay(30_000L)
                continue
            }
            activeSseCall = call
            try {
                Log.i(TAG, "Connecting to Website Inbox SSE stream")
                app.connectionState.markWebsiteConnecting()
                backoffMs = 5_000L
                app.inboxClient.readSseLoop(call) { submission ->
                    serviceScope.launch {
                        val inserted = app.inboxRepository.insertNew(listOf(submission))
                        if (inserted.isNotEmpty() && app.secureSettings.webInboxNotificationsEnabled) {
                            InboxNotifier.notifyNewSubmission(app, inserted.first())
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "SSE stream disconnected: ${e.message}")
                app.connectionState.markWebsiteError(e.message ?: "Live stream disconnected")
            } finally {
                activeSseCall = null
            }
            if (serviceScope.isActive) {
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    private suspend fun runPollingLoop(app: GatewayApp) {
        Log.i(TAG, "Starting Website Inbox foreground polling loop (45s)")
        while (serviceScope.isActive && app.secureSettings.isWebInboxConfigured()) {
            try {
                val since = app.secureSettings.webInboxLastSyncIso.takeIf { it.isNotBlank() }
                when (val res = app.inboxClient.fetchSubmissions(app.deviceId, since)) {
                    is InboxClient.FetchResult.Success -> {
                        val inserted = app.inboxRepository.insertNew(res.submissions)
                        if (!res.serverTimeIso.isNullOrBlank()) {
                            app.secureSettings.webInboxLastSyncIso = res.serverTimeIso
                        }
                        if (app.secureSettings.webInboxNotificationsEnabled) {
                            inserted.filter { !it.isRead }.take(5).forEach { sub ->
                                InboxNotifier.notifyNewSubmission(app, sub)
                            }
                        }
                    }
                    is InboxClient.FetchResult.Failure -> {
                        Log.w(TAG, "Foreground inbox poll failed: ${res.message}")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Foreground inbox poll exception: ${e.message}")
            }
            delay(45_000L)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, DashboardActivity::class.java)
        val pending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val app = application as GatewayApp
        val desc = if (app.secureSettings.isWebInboxConfigured()) {
            getString(R.string.foreground_service_desc_both)
        } else {
            getString(R.string.foreground_service_desc)
        }
        return NotificationCompat.Builder(this, AppConstants.NOTIFICATION_CHANNEL_ID)
            .setContentTitle(getString(R.string.foreground_service_title))
            .setContentText(desc)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(pending)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val TAG = "GatewayFgService"

        fun start(context: Context) {
            val intent = Intent(context, GatewayForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GatewayForegroundService::class.java))
        }
    }
}
