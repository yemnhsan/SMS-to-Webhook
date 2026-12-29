package com.payment.smsforwarder.data.model

import com.payment.smsforwarder.util.AppConstants

/**
 * Represents one connected website slot (max 2 websites: slotIndex 0 and 1).
 */
data class WebsiteSlot(
    val slotIndex: Int,
    val siteName: String = "",
    val inboxUrl: String = "",
    val formEndpoint: String = "",
    val authMode: String = AppConstants.AUTH_MODE_HMAC,
    val authToken: String = "",
    val lastSyncIso: String = ""
) {
    fun isConfigured(): Boolean = inboxUrl.isNotBlank()

    fun displayName(): String {
        val custom = siteName.trim()
        if (custom.isNotEmpty()) {
            return if (custom.startsWith("http://", ignoreCase = true) ||
                custom.startsWith("https://", ignoreCase = true)
            ) {
                ConnectionStateStore.extractHost(custom)
            } else {
                custom
            }
        }
        val formHost = ConnectionStateStore.extractHost(formEndpoint)
        if (formHost.isNotEmpty()) return formHost
        val inboxHost = ConnectionStateStore.extractHost(inboxUrl)
        if (inboxHost.isNotEmpty()) return inboxHost
        return "Website ${slotIndex + 1}"
    }

    fun resolvedStreamUrl(): String {
        val url = inboxUrl.trimEnd('/')
        return if (url.endsWith("/inbox/submissions")) {
            url.removeSuffix("/submissions") + "/stream"
        } else {
            ""
        }
    }
}
