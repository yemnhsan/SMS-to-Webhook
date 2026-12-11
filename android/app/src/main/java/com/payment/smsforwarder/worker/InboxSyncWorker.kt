package com.payment.smsforwarder.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.network.InboxClient

class InboxSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as GatewayApp
        if (!app.secureSettings.isWebInboxConfigured()) {
            return Result.success()
        }

        val since = app.secureSettings.webInboxLastSyncIso.takeIf { it.isNotBlank() }
        return when (val res = app.inboxClient.fetchSubmissions(app.deviceId, since)) {
            is InboxClient.FetchResult.Success -> {
                val newlyInserted = app.inboxRepository.insertNew(res.submissions)
                if (!res.serverTimeIso.isNullOrBlank()) {
                    app.secureSettings.webInboxLastSyncIso = res.serverTimeIso
                }
                if (app.secureSettings.webInboxNotificationsEnabled) {
                    newlyInserted.filter { !it.isRead }.take(5).forEach { sub ->
                        com.payment.smsforwarder.util.InboxNotifier.notifyNewSubmission(app, sub)
                    }
                }
                Log.i(TAG, "Synced ${res.submissions.size} submissions (${newlyInserted.size} new)")
                Result.success()
            }
            is InboxClient.FetchResult.Failure -> {
                Log.w(TAG, "Inbox sync failed: ${res.message}")
                if (res.httpCode != null && res.httpCode in 400..499 && res.httpCode != 429) {
                    Result.failure()
                } else {
                    Result.retry()
                }
            }
        }
    }

    companion object {
        private const val TAG = "InboxSyncWorker"
    }
}
