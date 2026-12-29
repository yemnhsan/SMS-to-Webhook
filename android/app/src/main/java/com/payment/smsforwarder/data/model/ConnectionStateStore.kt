package com.payment.smsforwarder.data.model

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.payment.smsforwarder.data.prefs.SecureSettings
import java.net.URI

enum class ConnectionPhase {
    NOT_CONFIGURED,
    PAUSED,
    UNVERIFIED,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class EndpointConnectionState(
    val phase: ConnectionPhase,
    val targetLabel: String,
    val detail: String,
    val verifiedAtMs: Long? = null,
    val isLiveStream: Boolean = false
)

/**
 * Single source of truth for REAL verified connection state for both:
 *  1) Payment Webhook (Phone -> Server)
 *  2) Website Form Inbox (Website -> Phone)
 *
 * Neither ever shows CONNECTED unless an actual HTTP 2xx handshake/delivery/sync
 * or live SSE connection succeeded for the currently saved endpoint.
 */
class ConnectionStateStore(private val settings: SecureSettings) {

    private val _paymentState = MutableLiveData<EndpointConnectionState>()
    val paymentState: LiveData<EndpointConnectionState> = _paymentState

    private val _websiteState = MutableLiveData<EndpointConnectionState>()
    val websiteState: LiveData<EndpointConnectionState> = _websiteState

    init {
        refreshFromSettings()
    }

    fun refreshFromSettings() {
        _paymentState.postValue(computeInitialPaymentState())
        _websiteState.postValue(computeInitialWebsiteState())
    }

    private fun computeInitialPaymentState(): EndpointConnectionState {
        if (!settings.isConfigured()) {
            return EndpointConnectionState(
                phase = ConnectionPhase.NOT_CONFIGURED,
                targetLabel = "No server configured",
                detail = "Set Webhook URL, API Token & HMAC Secret"
            )
        }
        val host = extractHost(settings.webhookUrl)
        if (!settings.gatewayEnabled) {
            return EndpointConnectionState(
                phase = ConnectionPhase.PAUSED,
                targetLabel = host,
                detail = "SMS forwarding is paused"
            )
        }
        val verifiedAt = settings.paymentLastVerifiedAtMs
        val verifiedTarget = settings.paymentVerifiedUrl
        return if (verifiedAt > 0L && verifiedTarget == settings.webhookUrl) {
            EndpointConnectionState(
                phase = ConnectionPhase.CONNECTED,
                targetLabel = host,
                detail = "Verified connection",
                verifiedAtMs = verifiedAt
            )
        } else {
            EndpointConnectionState(
                phase = ConnectionPhase.UNVERIFIED,
                targetLabel = host,
                detail = "Saved — tap Test to verify connection"
            )
        }
    }

    private fun computeInitialWebsiteState(): EndpointConnectionState {
        if (!settings.webInboxEnabled) {
            return EndpointConnectionState(
                phase = ConnectionPhase.PAUSED,
                targetLabel = resolveWebsiteDisplayName(settings),
                detail = "Website inbox is paused"
            )
        }
        if (settings.webInboxUrl.isBlank()) {
            return EndpointConnectionState(
                phase = ConnectionPhase.NOT_CONFIGURED,
                targetLabel = "No website connected",
                detail = "Add your website inbox URL to receive forms"
            )
        }
        val siteLabel = resolveWebsiteDisplayName(settings)
        val verifiedAt = settings.webInboxLastVerifiedAtMs
        val verifiedTarget = settings.webInboxVerifiedUrl
        return if (verifiedAt > 0L && verifiedTarget == settings.webInboxUrl) {
            EndpointConnectionState(
                phase = ConnectionPhase.CONNECTED,
                targetLabel = siteLabel,
                detail = "Synced with website",
                verifiedAtMs = verifiedAt,
                isLiveStream = false
            )
        } else {
            EndpointConnectionState(
                phase = ConnectionPhase.UNVERIFIED,
                targetLabel = siteLabel,
                detail = "Saved — tap Sync / Test to connect"
            )
        }
    }

    // ---- Payment Webhook transitions ----

    fun markPaymentConnecting() {
        val host = extractHost(settings.webhookUrl)
        _paymentState.postValue(
            EndpointConnectionState(
                phase = ConnectionPhase.CONNECTING,
                targetLabel = host,
                detail = "Testing connection..."
            )
        )
    }

    fun markPaymentConnected(httpCode: Int) {
        val now = System.currentTimeMillis()
        settings.paymentLastVerifiedAtMs = now
        settings.paymentVerifiedUrl = settings.webhookUrl
        val host = extractHost(settings.webhookUrl)
        _paymentState.postValue(
            EndpointConnectionState(
                phase = if (settings.gatewayEnabled) ConnectionPhase.CONNECTED else ConnectionPhase.PAUSED,
                targetLabel = host,
                detail = "Connected (HTTP $httpCode)",
                verifiedAtMs = now
            )
        )
    }

    fun markPaymentError(errorMessage: String) {
        val host = extractHost(settings.webhookUrl).ifBlank { "Webhook" }
        settings.paymentLastVerifiedAtMs = 0L
        _paymentState.postValue(
            EndpointConnectionState(
                phase = ConnectionPhase.ERROR,
                targetLabel = host,
                detail = errorMessage.take(120)
            )
        )
    }

    // ---- Website Inbox transitions ----

    fun markWebsiteConnecting() {
        val label = resolveWebsiteDisplayName(settings)
        _websiteState.postValue(
            EndpointConnectionState(
                phase = ConnectionPhase.CONNECTING,
                targetLabel = label,
                detail = "Connecting to $label..."
            )
        )
    }

    fun markWebsiteConnected(isLiveStream: Boolean = false, extraDetail: String? = null) {
        val now = System.currentTimeMillis()
        settings.webInboxLastVerifiedAtMs = now
        settings.webInboxVerifiedUrl = settings.webInboxUrl
        val label = resolveWebsiteDisplayName(settings)
        val detail = extraDetail ?: if (isLiveStream) "Live stream active" else "Connected & synced"
        _websiteState.postValue(
            EndpointConnectionState(
                phase = if (settings.webInboxEnabled) ConnectionPhase.CONNECTED else ConnectionPhase.PAUSED,
                targetLabel = label,
                detail = detail,
                verifiedAtMs = now,
                isLiveStream = isLiveStream
            )
        )
    }

    fun markWebsiteError(errorMessage: String) {
        val label = resolveWebsiteDisplayName(settings)
        settings.webInboxLastVerifiedAtMs = 0L
        _websiteState.postValue(
            EndpointConnectionState(
                phase = ConnectionPhase.ERROR,
                targetLabel = label,
                detail = errorMessage.take(120)
            )
        )
    }

    companion object {
        fun extractHost(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return ""
            return try {
                val uri = URI(trimmed)
                val host = uri.host ?: return trimmed.take(40)
                if (uri.port != -1 && uri.port != 80 && uri.port != 443) {
                    "$host:${uri.port}"
                } else {
                    host
                }
            } catch (_: Exception) {
                trimmed.removePrefix("https://").removePrefix("http://").substringBefore("/").take(40)
            }
        }

        fun resolveWebsiteDisplayName(settings: SecureSettings): String {
            val customName = settings.webInboxSiteName.trim()
            if (customName.isNotEmpty()) {
                return if (customName.startsWith("http://", ignoreCase = true) ||
                    customName.startsWith("https://", ignoreCase = true)
                ) {
                    extractHost(customName)
                } else {
                    customName
                }
            }
            val formHost = extractHost(settings.webInboxFormEndpoint)
            if (formHost.isNotEmpty()) return formHost
            val inboxHost = extractHost(settings.webInboxUrl)
            if (inboxHost.isNotEmpty()) return inboxHost
            return "No website connected"
        }
    }
}
