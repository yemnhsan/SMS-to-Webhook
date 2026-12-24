package com.payment.smsforwarder.network

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.payment.smsforwarder.BuildConfig
import com.payment.smsforwarder.data.model.ConnectionStateStore
import com.payment.smsforwarder.data.model.NormalizedPaymentEvent
import com.payment.smsforwarder.data.prefs.SecureSettings
import com.payment.smsforwarder.util.AppConstants
import com.payment.smsforwarder.util.HmacSigner
import com.payment.smsforwarder.util.SecurityGuard
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import java.util.UUID
import java.util.concurrent.TimeUnit

class WebhookClient(
    private val settings: SecureSettings,
    private val connectionState: ConnectionStateStore? = null
) {

    private val gson: Gson = GsonBuilder().serializeNulls().create()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .apply {
            if (BuildConfig.DEBUG) {
                val logger = HttpLoggingInterceptor().apply {
                    level = HttpLoggingInterceptor.Level.BASIC
                    redactHeader(AppConstants.HEADER_API_TOKEN)
                    redactHeader(AppConstants.HEADER_HMAC_SIGNATURE)
                    redactHeader("Authorization")
                }
                addInterceptor(logger)
            }
        }
        .build()

    private val api: WebhookApi = Retrofit.Builder()
        .baseUrl("https://placeholder.local/") // overridden by @Url
        .client(okHttp)
        .build()
        .create(WebhookApi::class.java)

    sealed class Result {
        data class Success(val httpCode: Int, val body: String?) : Result()
        data class Failure(val httpCode: Int?, val message: String, val retryable: Boolean) : Result()
    }

    suspend fun deliver(event: NormalizedPaymentEvent): Result {
        val url = settings.webhookUrl
        val urlError = SecurityGuard.validateEndpointUrl(url, settings.requireHttps)
        if (urlError != null) {
            return Result.Failure(null, urlError, retryable = false)
        }
        if (settings.apiToken.isBlank() || settings.hmacSecret.isBlank()) {
            return Result.Failure(null, "API token or HMAC secret missing", retryable = false)
        }

        val payload = WebhookPaymentPayload.from(event)
        val bodyJson = gson.toJson(payload)
        val timestamp = System.currentTimeMillis().toString()
        val nonce = UUID.randomUUID().toString()
        val signatureBase = "$timestamp.$bodyJson"
        val signature = HmacSigner.sign(signatureBase, settings.hmacSecret)
        val requestBody = bodyJson.toRequestBody(jsonMediaType)

        return try {
            val response = api.postPayment(
                url = url,
                apiToken = settings.apiToken,
                signature = signature,
                deviceId = event.deviceId,
                timestamp = timestamp,
                nonce = nonce,
                rawJsonBody = requestBody
            )
            val responseBody = response.body()?.string()
                ?: response.errorBody()?.string()
            if (response.isSuccessful) {
                connectionState?.markPaymentConnected(response.code())
                Result.Success(response.code(), responseBody)
            } else {
                val retryable = response.code() in 408..599 && response.code() != 422
                val errMsg = "HTTP ${response.code()}: ${responseBody ?: "error"}"
                connectionState?.markPaymentError(errMsg)
                Result.Failure(response.code(), errMsg, retryable)
            }
        } catch (e: Exception) {
            val errMsg = e.message ?: "Network error"
            connectionState?.markPaymentError(errMsg)
            Result.Failure(null, errMsg, retryable = true)
        }
    }

    suspend fun testConnection(deviceId: String): Result {
        connectionState?.markPaymentConnecting()
        val testEvent = NormalizedPaymentEvent(
            eventId = "test-${System.currentTimeMillis()}",
            provider = "test",
            amount = 1.0,
            transactionId = "TEST${System.currentTimeMillis()}",
            senderIdentifier = "01700000000",
            timestamp = java.time.Instant.now().toString(),
            deviceId = deviceId.ifBlank { "test-device" },
            fingerprint = "test-fingerprint-${System.currentTimeMillis()}",
            rawSms = "TEST WEBHOOK PING"
        )
        return deliver(testEvent)
    }
}
