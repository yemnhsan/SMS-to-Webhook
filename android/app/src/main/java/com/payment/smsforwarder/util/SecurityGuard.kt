package com.payment.smsforwarder.util

import android.app.Activity
import android.net.Uri
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.payment.smsforwarder.data.prefs.SecureSettings
import java.security.SecureRandom

object SecurityGuard {

    private const val SESSION_TIMEOUT_MS = 2 * 60 * 1000L // 2 minutes
    @Volatile
    private var lastUnlockedAtMs: Long = 0L

    fun applyScreenSecurity(activity: Activity, enabled: Boolean) {
        if (enabled) {
            activity.window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun canUseBiometricOrDeviceLock(activity: FragmentActivity): Boolean {
        val manager = BiometricManager.from(activity)
        val result = manager.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )
        return result == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun isSessionValid(): Boolean {
        return lastUnlockedAtMs > 0L && (System.currentTimeMillis() - lastUnlockedAtMs) < SESSION_TIMEOUT_MS
    }

    fun markSessionUnlocked() {
        lastUnlockedAtMs = System.currentTimeMillis()
    }

    fun lockSessionNow() {
        lastUnlockedAtMs = 0L
    }

    fun ensureUnlocked(
        activity: FragmentActivity,
        settings: SecureSettings,
        onUnlocked: () -> Unit,
        onCancelled: () -> Unit = { activity.finish() }
    ) {
        if (!settings.appLockEnabled || isSessionValid() || !canUseBiometricOrDeviceLock(activity)) {
            onUnlocked()
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    markSessionUnlocked()
                    onUnlocked()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    onCancelled()
                }
            }
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock Payment & Web Gateway")
            .setSubtitle("Authenticate to view secrets, payment logs, and website submissions")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()

        prompt.authenticate(promptInfo)
    }

    fun generateSecureHex(byteCount: Int = 24): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * Validates an endpoint URL. Returns null if valid, or a user-facing error message.
     */
    fun validateEndpointUrl(rawUrl: String, requireHttps: Boolean): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return "URL cannot be empty"
        val uri = try {
            Uri.parse(trimmed)
        } catch (_: Exception) {
            return "Invalid URL format"
        }
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        if (scheme != "https" && scheme != "http") {
            return "URL must start with https:// or http://"
        }
        if (host.isNullOrBlank()) {
            return "URL must include a valid domain or IP"
        }
        if (requireHttps && scheme != "https") {
            val isLoopback = host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2"
            if (!isLoopback) {
                return "HTTPS is required (disable 'Require HTTPS' in Security settings only for local testing)"
            }
        }
        return null
    }
}
