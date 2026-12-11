package com.payment.smsforwarder.processor

import android.util.Log
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.data.model.NormalizedPaymentEvent
import com.payment.smsforwarder.data.model.ParserResult
import com.payment.smsforwarder.data.repository.PaymentEventRepository
import com.payment.smsforwarder.parser.ParserPipeline
import com.payment.smsforwarder.util.AppConstants
import com.payment.smsforwarder.util.FingerprintUtil
import com.payment.smsforwarder.worker.DeliveryScheduler
import java.time.Instant
import java.util.UUID

/**
 * Shared SMS → filter → parse → queue → schedule delivery pipeline.
 */
object SmsIngress {

    private const val TAG = "SmsIngress"
    private val parser = ParserPipeline()

    sealed class Outcome {
        data class Queued(val eventId: String, val transactionId: String, val provider: String) : Outcome()
        data class Duplicate(val existingEventId: String) : Outcome()
        data class Ignored(val reason: String) : Outcome()
        data class Unknown(val reason: String) : Outcome()
    }

    suspend fun process(app: GatewayApp, sender: String, body: String): Outcome {
        val settings = app.secureSettings

        // Optional keyword filter (if configured, SMS body must contain at least one keyword)
        val keywords = settings.requiredKeywords()
        if (keywords.isNotEmpty()) {
            val bodyLower = body.lowercase()
            if (keywords.none { bodyLower.contains(it) }) {
                return Outcome.Ignored("SMS did not match required keywords")
            }
        }

        val parsed = parser.parse(sender, body, app.deviceId)
        val event: NormalizedPaymentEvent = when (parsed) {
            is ParserResult.Success -> {
                if (settings.minAmount > 0.0 && parsed.event.amount < settings.minAmount) {
                    return Outcome.Ignored("Amount ${parsed.event.amount} below minimum ${settings.minAmount}")
                }
                parsed.event
            }
            is ParserResult.Ignored -> {
                if (!settings.forwardAllSms) return Outcome.Ignored(parsed.reason)
                buildRawSmsEvent(app.deviceId, sender, body)
            }
            is ParserResult.Unknown -> {
                if (!settings.forwardAllSms) return Outcome.Unknown(parsed.reason)
                buildRawSmsEvent(app.deviceId, sender, body)
            }
        }

        return when (val insert = app.repository.insertIfNew(event, sender)) {
            is PaymentEventRepository.InsertResult.Inserted -> {
                DeliveryScheduler.enqueueEvent(app, event.eventId)
                Log.i(TAG, "Queued ${event.provider} ${event.transactionId}")
                Outcome.Queued(
                    eventId = event.eventId,
                    transactionId = event.transactionId,
                    provider = event.provider
                )
            }
            is PaymentEventRepository.InsertResult.Duplicate -> {
                Log.i(TAG, "Duplicate ${event.transactionId}")
                Outcome.Duplicate(insert.existingEventId)
            }
        }
    }

    private fun buildRawSmsEvent(deviceId: String, sender: String, body: String): NormalizedPaymentEvent {
        val now = Instant.now().toString()
        val trxId = "SMS-${System.currentTimeMillis()}"
        val fp = FingerprintUtil.sha256("generic|$sender|$body|${System.currentTimeMillis() / 10000}")
        return NormalizedPaymentEvent(
            eventId = UUID.randomUUID().toString(),
            provider = "generic",
            eventType = AppConstants.EVENT_TYPE_PAYMENT_RECEIVED,
            amount = 0.0,
            currency = AppConstants.DEFAULT_CURRENCY,
            transactionId = trxId,
            senderIdentifier = sender.ifBlank { "unknown" },
            reference = body.take(120),
            timestamp = now,
            deviceId = deviceId,
            fingerprint = fp,
            rawSms = body
        )
    }
}
