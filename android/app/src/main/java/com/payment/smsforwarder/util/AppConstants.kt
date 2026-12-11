package com.payment.smsforwarder.util

object AppConstants {
    const val DEFAULT_CURRENCY = "BDT"
    const val EVENT_TYPE_PAYMENT_RECEIVED = "payment_received"

    val SUPPORTED_PROVIDERS = listOf(
        "bkash", "nagad", "rocket", "upay", "generic", "test"
    )

    /** Retry delays in seconds — mirrors shared/src/constants.ts */
    val RETRY_DELAYS_SECONDS = listOf(10L, 30L, 60L, 300L, 900L, 1800L)

    const val MAX_RETRY_ATTEMPTS = 6

    const val HEADER_API_TOKEN = "X-Api-Token"
    const val HEADER_HMAC_SIGNATURE = "X-Signature"
    const val HEADER_DEVICE_ID = "X-Device-Id"
    const val HEADER_TIMESTAMP = "X-Timestamp"
    const val HEADER_NONCE = "X-Nonce"

    const val NOTIFICATION_CHANNEL_ID = "gateway_service"
    const val NOTIFICATION_CHANNEL_INBOX = "web_inbox_alerts"
    const val NOTIFICATION_CHANNEL_PAYMENTS = "payment_alerts"
    const val NOTIFICATION_ID_FOREGROUND = 1001

    const val WORK_TAG_WEBHOOK = "webhook_delivery"
    const val WORK_TAG_INBOX_SYNC = "web_inbox_sync"
    const val WORK_NAME_PREFIX = "deliver_"

    const val AUTH_MODE_HMAC = "HMAC"
    const val AUTH_MODE_BEARER = "BEARER"
    const val AUTH_MODE_API_KEY = "API_KEY"
    const val AUTH_MODE_NONE = "NONE"
}
