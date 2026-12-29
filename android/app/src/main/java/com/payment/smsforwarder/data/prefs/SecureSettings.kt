package com.payment.smsforwarder.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.payment.smsforwarder.data.model.WebsiteSlot
import com.payment.smsforwarder.util.AppConstants

class SecureSettings(context: Context) {

    val isHardwareEncrypted: Boolean

    private val prefs: SharedPreferences

    init {
        var encrypted = false
        prefs = try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            val encPrefs = EncryptedSharedPreferences.create(
                context,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            encrypted = true
            encPrefs
        } catch (_: Exception) {
            // Fallback for emulators / keystore issues during development
            context.getSharedPreferences(PREFS_NAME_FALLBACK, Context.MODE_PRIVATE)
        }
        isHardwareEncrypted = encrypted
    }

    // ---- Outbound SMS Webhook Settings ----

    var webhookUrl: String
        get() = prefs.getString(KEY_WEBHOOK_URL, "") ?: ""
        set(value) {
            val trimmed = value.trim()
            if (trimmed != webhookUrl) resetPaymentVerification()
            prefs.edit().putString(KEY_WEBHOOK_URL, trimmed).apply()
        }

    var apiToken: String
        get() = prefs.getString(KEY_API_TOKEN, "") ?: ""
        set(value) {
            val trimmed = value.trim()
            if (trimmed != apiToken) resetPaymentVerification()
            prefs.edit().putString(KEY_API_TOKEN, trimmed).apply()
        }

    var hmacSecret: String
        get() = prefs.getString(KEY_HMAC_SECRET, "") ?: ""
        set(value) {
            val trimmed = value.trim()
            if (trimmed != hmacSecret) resetPaymentVerification()
            prefs.edit().putString(KEY_HMAC_SECRET, trimmed).apply()
        }

    var deviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, "SMS Gateway") ?: "SMS Gateway"
        set(value) = prefs.edit().putString(KEY_DEVICE_NAME, value.trim()).apply()

    var gatewayEnabled: Boolean
        get() = prefs.getBoolean(KEY_GATEWAY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_GATEWAY_ENABLED, value).apply()

    var foregroundServiceEnabled: Boolean
        get() = prefs.getBoolean(KEY_FOREGROUND_SERVICE, true)
        set(value) = prefs.edit().putBoolean(KEY_FOREGROUND_SERVICE, value).apply()

    var filterSenders: String
        get() = prefs.getString(KEY_FILTER_SENDERS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_FILTER_SENDERS, value.trim()).apply()

    var filterKeywords: String
        get() = prefs.getString(KEY_FILTER_KEYWORDS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_FILTER_KEYWORDS, value.trim()).apply()

    var forwardAllSms: Boolean
        get() = prefs.getBoolean(KEY_FORWARD_ALL_SMS, false)
        set(value) = prefs.edit().putBoolean(KEY_FORWARD_ALL_SMS, value).apply()

    var minAmount: Double
        get() = prefs.getString(KEY_MIN_AMOUNT, "0")?.toDoubleOrNull() ?: 0.0
        set(value) = prefs.edit().putString(KEY_MIN_AMOUNT, value.coerceAtLeast(0.0).toString()).apply()

    // ---- Security Settings ----

    var requireHttps: Boolean
        get() = prefs.getBoolean(KEY_REQUIRE_HTTPS, true)
        set(value) = prefs.edit().putBoolean(KEY_REQUIRE_HTTPS, value).apply()

    var appLockEnabled: Boolean
        get() = prefs.getBoolean(KEY_APP_LOCK, false)
        set(value) = prefs.edit().putBoolean(KEY_APP_LOCK, value).apply()

    var screenSecurityEnabled: Boolean
        get() = prefs.getBoolean(KEY_SCREEN_SECURITY, true)
        set(value) = prefs.edit().putBoolean(KEY_SCREEN_SECURITY, value).apply()

    var notifyOnPaymentFailed: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY_PAYMENT_FAILED, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFY_PAYMENT_FAILED, value).apply()

    // ---- Inbound Website Form Inbox Settings (Website -> Phone) ----

    var webInboxEnabled: Boolean
        get() = prefs.getBoolean(KEY_WEB_INBOX_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_WEB_INBOX_ENABLED, value).apply()

    var webInboxSiteName: String
        get() = prefs.getString(KEY_WEB_INBOX_SITE_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WEB_INBOX_SITE_NAME, value.trim()).apply()

    /**
     * Endpoint where the phone fetches website form submissions (GET).
     * Works with the included server (/inbox/submissions) OR any custom website JSON API.
     */
    var webInboxUrl: String
        get() = prefs.getString(KEY_WEB_INBOX_URL, "") ?: ""
        set(value) {
            val trimmed = value.trim()
            if (trimmed != webInboxUrl) resetWebsiteVerification()
            prefs.edit().putString(KEY_WEB_INBOX_URL, trimmed).apply()
        }

    /**
     * Optional SSE real-time stream URL. If blank and webInboxUrl ends with /inbox/submissions,
     * it is automatically derived as /inbox/stream.
     */
    var webInboxStreamUrl: String
        get() = prefs.getString(KEY_WEB_INBOX_STREAM_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WEB_INBOX_STREAM_URL, value.trim()).apply()

    /**
     * Public form submission URL shown in the Integration Snippet Helper
     * (e.g., https://your-server.com/forms/submit/<channelKey>).
     */
    var webInboxFormEndpoint: String
        get() = prefs.getString(KEY_WEB_INBOX_FORM_ENDPOINT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WEB_INBOX_FORM_ENDPOINT, value.trim()).apply()

    /**
     * One of: HMAC (uses device apiToken + hmacSecret), BEARER, API_KEY, NONE
     */
    var webInboxAuthMode: String
        get() = prefs.getString(KEY_WEB_INBOX_AUTH_MODE, AppConstants.AUTH_MODE_HMAC)
            ?: AppConstants.AUTH_MODE_HMAC
        set(value) {
            val normalized = value.trim().uppercase()
            if (normalized != webInboxAuthMode) resetWebsiteVerification()
            prefs.edit().putString(KEY_WEB_INBOX_AUTH_MODE, normalized).apply()
        }

    /**
     * Optional token for BEARER or API_KEY mode when connecting directly to a custom website API.
     */
    var webInboxAuthToken: String
        get() = prefs.getString(KEY_WEB_INBOX_AUTH_TOKEN, "") ?: ""
        set(value) {
            val trimmed = value.trim()
            if (trimmed != webInboxAuthToken) resetWebsiteVerification()
            prefs.edit().putString(KEY_WEB_INBOX_AUTH_TOKEN, trimmed).apply()
        }

    var webInboxNotificationsEnabled: Boolean
        get() = prefs.getBoolean(KEY_WEB_INBOX_NOTIFICATIONS, true)
        set(value) = prefs.edit().putBoolean(KEY_WEB_INBOX_NOTIFICATIONS, value).apply()

    var webInboxLastSyncIso: String
        get() = prefs.getString(KEY_WEB_INBOX_LAST_SYNC, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WEB_INBOX_LAST_SYNC, value.trim()).apply()

    // ---- Real Connection Verification Metadata ----

    var paymentLastVerifiedAtMs: Long
        get() = prefs.getLong(KEY_PAYMENT_VERIFIED_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_PAYMENT_VERIFIED_AT, value).apply()

    var paymentVerifiedUrl: String
        get() = prefs.getString(KEY_PAYMENT_VERIFIED_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_PAYMENT_VERIFIED_URL, value).apply()

    var webInboxLastVerifiedAtMs: Long
        get() = prefs.getLong(KEY_WEB_INBOX_VERIFIED_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_WEB_INBOX_VERIFIED_AT, value).apply()

    var webInboxVerifiedUrl: String
        get() = prefs.getString(KEY_WEB_INBOX_VERIFIED_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WEB_INBOX_VERIFIED_URL, value).apply()

    fun resetPaymentVerification() {
        prefs.edit()
            .putLong(KEY_PAYMENT_VERIFIED_AT, 0L)
            .putString(KEY_PAYMENT_VERIFIED_URL, "")
            .apply()
    }

    fun resetWebsiteVerification() {
        prefs.edit()
            .putLong(KEY_WEB_INBOX_VERIFIED_AT, 0L)
            .putString(KEY_WEB_INBOX_VERIFIED_URL, "")
            .apply()
    }

    fun isConfigured(): Boolean =
        webhookUrl.isNotBlank() && apiToken.isNotBlank() && hmacSecret.isNotBlank()

    fun isWebInboxConfigured(): Boolean =
        webInboxEnabled && configuredWebsiteCount() > 0

    // ---- Multi-Website Support (Maximum 2 Websites: Slot 0 & Slot 1) ----

    fun getWebsiteSlot(slotIndex: Int): WebsiteSlot {
        return if (slotIndex == 0) {
            WebsiteSlot(
                slotIndex = 0,
                siteName = webInboxSiteName,
                inboxUrl = webInboxUrl,
                formEndpoint = webInboxFormEndpoint,
                authMode = webInboxAuthMode,
                authToken = webInboxAuthToken,
                lastSyncIso = webInboxLastSyncIso
            )
        } else {
            WebsiteSlot(
                slotIndex = 1,
                siteName = prefs.getString(KEY_WEB2_SITE_NAME, "") ?: "",
                inboxUrl = prefs.getString(KEY_WEB2_INBOX_URL, "") ?: "",
                formEndpoint = prefs.getString(KEY_WEB2_FORM_ENDPOINT, "") ?: "",
                authMode = prefs.getString(KEY_WEB2_AUTH_MODE, AppConstants.AUTH_MODE_HMAC)
                    ?: AppConstants.AUTH_MODE_HMAC,
                authToken = prefs.getString(KEY_WEB2_AUTH_TOKEN, "") ?: "",
                lastSyncIso = prefs.getString(KEY_WEB2_LAST_SYNC, "") ?: ""
            )
        }
    }

    fun saveWebsiteSlot(slot: WebsiteSlot) {
        if (slot.slotIndex == 0) {
            webInboxSiteName = slot.siteName
            webInboxUrl = slot.inboxUrl
            webInboxFormEndpoint = slot.formEndpoint
            webInboxAuthMode = slot.authMode
            webInboxAuthToken = slot.authToken
            if (slot.lastSyncIso.isNotBlank()) webInboxLastSyncIso = slot.lastSyncIso
        } else {
            val prevUrl = prefs.getString(KEY_WEB2_INBOX_URL, "") ?: ""
            val prevMode = prefs.getString(KEY_WEB2_AUTH_MODE, AppConstants.AUTH_MODE_HMAC) ?: AppConstants.AUTH_MODE_HMAC
            val prevTok = prefs.getString(KEY_WEB2_AUTH_TOKEN, "") ?: ""
            val trimmedUrl = slot.inboxUrl.trim()
            val normMode = slot.authMode.trim().uppercase()
            val trimmedTok = slot.authToken.trim()
            if (trimmedUrl != prevUrl || normMode != prevMode || trimmedTok != prevTok) {
                resetWebsiteVerification()
            }
            prefs.edit()
                .putString(KEY_WEB2_SITE_NAME, slot.siteName.trim())
                .putString(KEY_WEB2_INBOX_URL, trimmedUrl)
                .putString(KEY_WEB2_FORM_ENDPOINT, slot.formEndpoint.trim())
                .putString(KEY_WEB2_AUTH_MODE, normMode)
                .putString(KEY_WEB2_AUTH_TOKEN, trimmedTok)
                .apply()
            if (slot.lastSyncIso.isNotBlank()) {
                prefs.edit().putString(KEY_WEB2_LAST_SYNC, slot.lastSyncIso.trim()).apply()
            }
        }
    }

    fun updateSlotLastSync(slotIndex: Int, iso: String) {
        if (slotIndex == 0) {
            webInboxLastSyncIso = iso
        } else {
            prefs.edit().putString(KEY_WEB2_LAST_SYNC, iso.trim()).apply()
        }
    }

    fun clearWebsiteSlot(slotIndex: Int) {
        if (slotIndex == 0) {
            webInboxSiteName = ""
            webInboxUrl = ""
            webInboxFormEndpoint = ""
            webInboxAuthToken = ""
            webInboxLastSyncIso = ""
        } else {
            prefs.edit()
                .remove(KEY_WEB2_SITE_NAME)
                .remove(KEY_WEB2_INBOX_URL)
                .remove(KEY_WEB2_FORM_ENDPOINT)
                .remove(KEY_WEB2_AUTH_MODE)
                .remove(KEY_WEB2_AUTH_TOKEN)
                .remove(KEY_WEB2_LAST_SYNC)
                .apply()
        }
        resetWebsiteVerification()
    }

    fun configuredWebsites(): List<WebsiteSlot> =
        (0 until MAX_WEBSITES).map { getWebsiteSlot(it) }.filter { it.isConfigured() }

    fun configuredWebsiteCount(): Int = configuredWebsites().size

    fun combinedWebsiteUrlsKey(): String =
        configuredWebsites().joinToString("|") { "${it.slotIndex}:${it.inboxUrl}" }

    fun resolvedInboxStreamUrl(): String {
        if (webInboxStreamUrl.isNotBlank()) return webInboxStreamUrl
        val url = webInboxUrl.trimEnd('/')
        return if (url.endsWith("/inbox/submissions")) {
            url.removeSuffix("/submissions") + "/stream"
        } else {
            ""
        }
    }

    fun allowedSenders(): List<String> =
        filterSenders
            .split(',', ';', '\n')
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() }

    fun requiredKeywords(): List<String> =
        filterKeywords
            .split(',', ';', '\n')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

    /**
     * Exports non-empty gateway & website inbox settings as a portable JSON object
     * for 1-tap backup / transfer between devices.
     */
    fun exportConfigJson(includeSecrets: Boolean = false): String {
        val obj = JsonObject().apply {
            addProperty("device_name", deviceName)
            addProperty("webhook_url", webhookUrl)
            if (includeSecrets) {
                addProperty("api_token", apiToken)
                addProperty("hmac_secret", hmacSecret)
                addProperty("web_inbox_auth_token", webInboxAuthToken)
            }
            addProperty("filter_senders", filterSenders)
            addProperty("filter_keywords", filterKeywords)
            addProperty("forward_all_sms", forwardAllSms)
            addProperty("require_https", requireHttps)
            addProperty("web_inbox_enabled", webInboxEnabled)
            addProperty("web_inbox_site_name", webInboxSiteName)
            addProperty("web_inbox_url", webInboxUrl)
            addProperty("web_inbox_stream_url", webInboxStreamUrl)
            addProperty("web_inbox_form_endpoint", webInboxFormEndpoint)
            addProperty("web_inbox_auth_mode", webInboxAuthMode)
        }
        return Gson().toJson(obj)
    }

    /**
     * Imports settings from a JSON string. Returns number of fields applied.
     */
    fun importConfigJson(rawJson: String): Int {
        val obj = Gson().fromJson(rawJson.trim(), JsonObject::class.java)
            ?: throw IllegalArgumentException("Invalid JSON")
        var applied = 0
        fun str(key: String, apply: (String) -> Unit) {
            if (obj.has(key) && !obj.get(key).isJsonNull) {
                apply(obj.get(key).asString)
                applied++
            }
        }
        fun bool(key: String, apply: (Boolean) -> Unit) {
            if (obj.has(key) && !obj.get(key).isJsonNull) {
                apply(obj.get(key).asBoolean)
                applied++
            }
        }
        str("device_name") { deviceName = it }
        str("webhook_url") { webhookUrl = it }
        str("api_token") { apiToken = it }
        str("hmac_secret") { hmacSecret = it }
        str("filter_senders") { filterSenders = it }
        str("filter_keywords") { filterKeywords = it }
        bool("forward_all_sms") { forwardAllSms = it }
        bool("require_https") { requireHttps = it }
        bool("web_inbox_enabled") { webInboxEnabled = it }
        str("web_inbox_site_name") { webInboxSiteName = it }
        str("web_inbox_url") { webInboxUrl = it }
        str("web_inbox_stream_url") { webInboxStreamUrl = it }
        str("web_inbox_form_endpoint") { webInboxFormEndpoint = it }
        str("web_inbox_auth_mode") { webInboxAuthMode = it }
        str("web_inbox_auth_token") { webInboxAuthToken = it }
        return applied
    }

    companion object {
        const val MAX_WEBSITES = 2
        private const val PREFS_NAME = "gateway_secure_prefs"
        private const val PREFS_NAME_FALLBACK = "gateway_prefs_fallback"
        private const val KEY_WEBHOOK_URL = "webhook_url"
        private const val KEY_API_TOKEN = "api_token"
        private const val KEY_HMAC_SECRET = "hmac_secret"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_GATEWAY_ENABLED = "gateway_enabled"
        private const val KEY_FOREGROUND_SERVICE = "foreground_service"
        private const val KEY_FILTER_SENDERS = "filter_senders"
        private const val KEY_FILTER_KEYWORDS = "filter_keywords"
        private const val KEY_FORWARD_ALL_SMS = "forward_all_sms"
        private const val KEY_MIN_AMOUNT = "min_amount"
        private const val KEY_REQUIRE_HTTPS = "require_https"
        private const val KEY_APP_LOCK = "app_lock_enabled"
        private const val KEY_SCREEN_SECURITY = "screen_security_enabled"
        private const val KEY_NOTIFY_PAYMENT_FAILED = "notify_payment_failed"
        private const val KEY_WEB_INBOX_ENABLED = "web_inbox_enabled"
        private const val KEY_WEB_INBOX_SITE_NAME = "web_inbox_site_name"
        private const val KEY_WEB_INBOX_URL = "web_inbox_url"
        private const val KEY_WEB_INBOX_STREAM_URL = "web_inbox_stream_url"
        private const val KEY_WEB_INBOX_FORM_ENDPOINT = "web_inbox_form_endpoint"
        private const val KEY_WEB_INBOX_AUTH_MODE = "web_inbox_auth_mode"
        private const val KEY_WEB_INBOX_AUTH_TOKEN = "web_inbox_auth_token"
        private const val KEY_WEB_INBOX_NOTIFICATIONS = "web_inbox_notifications"
        private const val KEY_WEB_INBOX_LAST_SYNC = "web_inbox_last_sync"
        private const val KEY_PAYMENT_VERIFIED_AT = "payment_verified_at_ms"
        private const val KEY_PAYMENT_VERIFIED_URL = "payment_verified_url"
        private const val KEY_WEB_INBOX_VERIFIED_AT = "web_inbox_verified_at_ms"
        private const val KEY_WEB_INBOX_VERIFIED_URL = "web_inbox_verified_url"
        private const val KEY_WEB2_SITE_NAME = "web2_site_name"
        private const val KEY_WEB2_INBOX_URL = "web2_inbox_url"
        private const val KEY_WEB2_FORM_ENDPOINT = "web2_form_endpoint"
        private const val KEY_WEB2_AUTH_MODE = "web2_auth_mode"
        private const val KEY_WEB2_AUTH_TOKEN = "web2_auth_token"
        private const val KEY_WEB2_LAST_SYNC = "web2_last_sync"
    }
}
