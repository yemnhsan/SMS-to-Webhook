package com.payment.smsforwarder.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.databinding.ActivityPaymentSettingsBinding
import com.payment.smsforwarder.network.WebhookClient
import com.payment.smsforwarder.service.GatewayForegroundService
import com.payment.smsforwarder.util.ConnectionUiHelper
import com.payment.smsforwarder.util.SecurityGuard
import kotlinx.coroutines.launch

class PaymentSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPaymentSettingsBinding
    private lateinit var app: GatewayApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as GatewayApp
        SecurityGuard.applyScreenSecurity(this, app.secureSettings.screenSecurityEnabled)

        binding = ActivityPaymentSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        populate()

        app.connectionState.paymentState.observe(this) { state ->
            ConnectionUiHelper.bindPill(binding.paymentStatusPill, state, "Connected")
            binding.paymentStatusDetail.text = ConnectionUiHelper.formatSubtitle(state)
        }

        binding.deviceIdInfo.setOnClickListener {
            copyText("Device ID", app.deviceId)
        }

        binding.btnGenerateKeys.setOnClickListener {
            val newToken = SecurityGuard.generateSecureHex(24)
            val newSecret = SecurityGuard.generateSecureHex(32)
            binding.inputApiToken.setText(newToken)
            binding.inputHmacSecret.setText(newSecret)
            Toast.makeText(
                this,
                "Keys generated! Tap 'Copy for Website' to paste into your server/website.",
                Toast.LENGTH_LONG
            ).show()
        }

        binding.btnCopyForWebsite.setOnClickListener { showCopyForWebsiteDialog() }
        binding.btnTestAndVerify.setOnClickListener { saveAndTest() }
        binding.btnSave.setOnClickListener {
            if (saveInputs()) {
                Toast.makeText(this, R.string.toast_settings_saved, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    private fun populate() {
        val s = app.secureSettings
        binding.switchGateway.isChecked = s.gatewayEnabled
        binding.inputDeviceName.setText(s.deviceName)
        binding.inputWebhookUrl.setText(s.webhookUrl)
        binding.inputApiToken.setText(s.apiToken)
        binding.inputHmacSecret.setText(s.hmacSecret)
        binding.inputFilterSenders.setText(s.filterSenders)
        binding.inputFilterKeywords.setText(s.filterKeywords)
        binding.inputMinAmount.setText(if (s.minAmount > 0.0) s.minAmount.toString() else "")
        binding.switchForwardAllSms.isChecked = s.forwardAllSms
        binding.deviceIdInfo.text = getString(R.string.device_id_label, app.deviceId)
    }

    private fun saveInputs(): Boolean {
        val s = app.secureSettings
        val url = binding.inputWebhookUrl.text?.toString().orEmpty().trim()
        if (url.isNotBlank()) {
            val err = SecurityGuard.validateEndpointUrl(url, s.requireHttps)
            if (err != null) {
                Toast.makeText(this, "Webhook URL: $err", Toast.LENGTH_LONG).show()
                return false
            }
        }

        s.gatewayEnabled = binding.switchGateway.isChecked
        s.deviceName = binding.inputDeviceName.text?.toString().orEmpty()
        s.webhookUrl = url
        s.apiToken = binding.inputApiToken.text?.toString().orEmpty()
        s.hmacSecret = binding.inputHmacSecret.text?.toString().orEmpty()
        s.filterSenders = binding.inputFilterSenders.text?.toString().orEmpty()
        s.filterKeywords = binding.inputFilterKeywords.text?.toString().orEmpty()
        s.minAmount = binding.inputMinAmount.text?.toString()?.toDoubleOrNull() ?: 0.0
        s.forwardAllSms = binding.switchForwardAllSms.isChecked

        app.connectionState.refreshFromSettings()
        if (s.foregroundServiceEnabled && (s.isConfigured() || s.isWebInboxConfigured())) {
            GatewayForegroundService.start(this)
        }
        return true
    }

    private fun saveAndTest() {
        if (!saveInputs()) return
        binding.btnTestAndVerify.isEnabled = false
        lifecycleScope.launch {
            val res = app.webhookClient.testConnection(app.deviceId)
            binding.btnTestAndVerify.isEnabled = true
            when (res) {
                is WebhookClient.Result.Success -> {
                    Toast.makeText(
                        this@PaymentSettingsActivity,
                        "Connected & verified! (HTTP ${res.httpCode})",
                        Toast.LENGTH_LONG
                    ).show()
                }
                is WebhookClient.Result.Failure -> {
                    Toast.makeText(
                        this@PaymentSettingsActivity,
                        "Connection failed: ${res.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showCopyForWebsiteDialog() {
        val apiToken = binding.inputApiToken.text?.toString().orEmpty().trim()
        val hmacSecret = binding.inputHmacSecret.text?.toString().orEmpty().trim()
        if (apiToken.isBlank() || hmacSecret.isBlank()) {
            Toast.makeText(this, "Generate or enter API Token & HMAC Secret first", Toast.LENGTH_SHORT).show()
            return
        }

        val bundle = """
            # Paste these 3 values into your website/server (.env or device config):
            SMS_DEVICE_ID=${app.deviceId}
            SMS_API_TOKEN=$apiToken
            SMS_HMAC_SECRET=$hmacSecret

            // Node.js / Next.js HMAC verification example:
            // const expected = crypto
            //   .createHmac("sha256", process.env.SMS_HMAC_SECRET)
            //   .update(req.headers["x-timestamp"] + "." + rawBody)
            //   .digest("hex");
            // Check: req.headers["x-device-id"] === process.env.SMS_DEVICE_ID
            //        && req.headers["x-api-token"] === process.env.SMS_API_TOKEN
            //        && expected === req.headers["x-signature"]
        """.trimIndent()

        MaterialAlertDialogBuilder(this)
            .setTitle("Website / Server Credentials")
            .setMessage(
                "Give these 3 values to your website or backend server. Once saved there, tap 'SAVE & TEST CONNECTION' here to verify!\n\n$bundle"
            )
            .setPositiveButton("Copy Bundle") { _, _ -> copyText("Webhook Credentials", bundle) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun copyText(label: String, value: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(this, R.string.toast_copied, Toast.LENGTH_SHORT).show()
    }
}
