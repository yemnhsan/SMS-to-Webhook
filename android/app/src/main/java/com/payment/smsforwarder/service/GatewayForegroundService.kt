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
import com.payment.smsforwarder.data.model.WebsiteSlot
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
import java.util.concurrent.CopyOnWriteArrayList

class GatewayForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val listenerJobs = CopyOnWriteArrayList<Job>()
    private val activeSseCalls = CopyOnWriteArrayList<Call>()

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

        restartInboxRealtimeListeners()
        return START_STICKY
    }

    override fun onDestroy() {
        stopListeners()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun stopListeners() {
        activeSseCalls.forEach { it.cancel() }
        activeSseCalls.clear()
        listenerJobs.forEach { it.cancel() }
        listenerJobs.clear()
    }

    private fun restartInboxRealtimeListeners() {
        stopListeners()

        val app = application as GatewayApp
        if (!app.secureSettings.isWebInboxConfigured()) return

        val slots = app.secureSettings.configuredWebsites()
        // Deduplicate identical stream URLs so we don't open two SSE connections to the same server
        val seenStreamUrls = mutableSetOf<String>()

        for (slot in slots) {
            val streamUrl = slot.resolvedStreamUrl()
            val job = serviceScope.launch {
                if (streamUrl.isNotBlank() && seenStreamUrls.add(streamUrl)) {
                    runSseLoop(app, slot)
                } else if (streamUrl.isBlank()) {
                    runPollingLoop(app, slot)
                }
            }
            listenerJobs.add(job)
        }
    }

    private suspend fun runSseLoop(app: GatewayApp, slot: WebsiteSlot) {
        var backoffMs = 5_000L
        while (serviceScope.isActive && app.secureSettings.isWebInboxConfigured()) {
            val call = app.inboxClient.createSseCall(app.deviceId, slot)
            if (call == null) {
                delay(30_000L)
                continue
            }
            activeSseCalls.add(call)
            try {
                Log.i(TAG, "Connecting SSE for ${slot.displayName()}")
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
                Log.w(TAG, "SSE stream disconnected (${slot.displayName()}): ${e.message}")
                app.connectionState.markWebsiteError(e.message ?: "Live stream disconnected")
            } finally {
                activeSseCalls.remove(call)
            }
            if (serviceScope.isActive) {
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    private suspend fun runPollingLoop(app: GatewayApp, slot: WebsiteSlot) {
        Log.i(TAG, "Starting polling loop (45s) for ${slot.displayName()}")
        while (serviceScope.isActive && app.secureSettings.isWebInboxConfigured()) {
            try {
                val since = slot.lastSyncIso.takeIf { it.isNotBlank() }
                when (val res = app.inboxClient.fetchSubmissionsForSlot(app.deviceId, slot, since)) {
                    is InboxClient.FetchResult.Success -> {
                        val inserted = app.inboxRepository.insertNew(res.submissions)
                        if (!res.serverTimeIso.isNullOrBlank()) {
                            app.secureSettings.updateSlotLastSync(slot.slotIndex, res.serverTimeIso)
                        }
                        if (app.secureSettings.webInboxNotificationsEnabled) {
                            inserted.filter { !it.isRead }.take(5).forEach { sub ->
                                InboxNotifier.notifyNewSubmission(app, sub)
                            }
                        }
                    }
                    is InboxClient.FetchResult.Failure -> {
                        Log.w(TAG, "Foreground inbox poll failed (${slot.displayName()}): ${res.message}")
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
