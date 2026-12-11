package com.payment.smsforwarder.ui.dashboard

import androidx.lifecycle.LiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.data.database.FormSubmissionEntity
import com.payment.smsforwarder.data.database.PaymentEventEntity
import com.payment.smsforwarder.network.InboxClient
import com.payment.smsforwarder.network.WebhookClient
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

class DashboardViewModel(private val app: GatewayApp) : ViewModel() {

    val queueCount: LiveData<Int> = app.repository.observeQueueCount()
    val sentCount: LiveData<Int> = app.repository.observeSentCount()
    val failedCount: LiveData<Int> = app.repository.observeFailedCount()
    val latestEvent: LiveData<PaymentEventEntity?> = app.repository.observeLatest()

    val unreadSubmissionsCount: LiveData<Int> = app.inboxRepository.observeUnreadCount()
    val latestSubmission: LiveData<FormSubmissionEntity?> = app.inboxRepository.observeLatest()

    private val _toast = MutableSharedFlow<String>()
    val toast: SharedFlow<String> = _toast

    fun isOnlineConfigured(): Boolean =
        app.secureSettings.gatewayEnabled && app.secureSettings.isConfigured()

    fun isWebInboxConfigured(): Boolean =
        app.secureSettings.isWebInboxConfigured()

    fun securitySummary(): String {
        val parts = mutableListOf<String>()
        parts += if (app.secureSettings.requireHttps) "HTTPS Strict" else "HTTP Allowed"
        parts += if (app.secureSettings.isHardwareEncrypted) "AES-256 Keystore" else "Local Prefs"
        if (app.secureSettings.appLockEnabled) parts += "App Lock"
        return parts.joinToString(" · ")
    }

    fun deviceId(): String = app.deviceId

    fun testWebhook() {
        viewModelScope.launch {
            when (val result = app.webhookClient.testConnection(app.deviceId)) {
                is WebhookClient.Result.Success ->
                    _toast.emit("Webhook OK (HTTP ${result.httpCode})")
                is WebhookClient.Result.Failure ->
                    _toast.emit("Webhook failed: ${result.message}")
            }
        }
    }

    fun syncWebInbox() {
        viewModelScope.launch {
            if (!app.secureSettings.isWebInboxConfigured()) {
                _toast.emit("Configure Website Inbox URL in Settings first")
                return@launch
            }
            when (val res = app.inboxClient.fetchSubmissions(app.deviceId, null)) {
                is InboxClient.FetchResult.Success -> {
                    val inserted = app.inboxRepository.insertNew(res.submissions)
                    if (!res.serverTimeIso.isNullOrBlank()) {
                        app.secureSettings.webInboxLastSyncIso = res.serverTimeIso
                    }
                    if (app.secureSettings.webInboxNotificationsEnabled) {
                        inserted.filter { !it.isRead }.take(3).forEach { sub ->
                            com.payment.smsforwarder.util.InboxNotifier.notifyNewSubmission(app, sub)
                        }
                    }
                    _toast.emit("Inbox synced: ${res.submissions.size} total (${inserted.size} new)")
                }
                is InboxClient.FetchResult.Failure -> {
                    _toast.emit("Inbox sync failed: ${res.message}")
                }
            }
        }
    }

    class Factory(private val app: GatewayApp) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return DashboardViewModel(app) as T
        }
    }
}
