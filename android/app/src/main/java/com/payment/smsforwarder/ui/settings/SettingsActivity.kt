package com.payment.smsforwarder.ui.settings

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.databinding.ActivitySettingsBinding
import com.payment.smsforwarder.network.InboxClient
import com.payment.smsforwarder.service.GatewayForegroundService
import com.payment.smsforwarder.util.AppConstants
import com.payment.smsforwarder.util.SecurityGuard
import com.payment.smsforwarder.worker.DeliveryScheduler
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        val ok = granted.values.all { it }
        Toast.makeText(
            this,
            if (ok) R.string.toast_permissions_granted else R.string.toast_permissions_denied,
            Toast.LENGTH_SHORT
        ).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as GatewayApp
        SecurityGuard.applyScreenSecurity(this, app.secureSettings.screenSecurityEnabled)

        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        populateFields()

        binding.deviceIdInfo.setOnClickListener {
            val cm = getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("Device ID", app.deviceId))
            Toast.makeText(this, R.string.toast_copied, Toast.LENGTH_SHORT).show()
        }

        binding.btnGenerateKeys.setOnClickListener {
            binding.inputApiToken.setText(SecurityGuard.generateSecureHex(24))
            binding.inputHmacSecret.setText(SecurityGuard.generateSecureHex(32))
            Toast.makeText(this, "Generated secure API token & HMAC secret", Toast.LENGTH_SHORT).show()
        }

        binding.btnTestInbox.setOnClickListener { testInboxConnection() }
        binding.btnImportConfig.setOnClickListener { showImportDialog() }
        binding.btnExportConfig.setOnClickListener { showExportDialog() }
        binding.btnSave.setOnClickListener { saveSettings() }
        binding.btnRequestPermissions.setOnClickListener { requestAllPermissions() }
    }

    private fun populateFields() {
        val app = application as GatewayApp
        val settings = app.secureSettings

        binding.switchGateway.isChecked = settings.gatewayEnabled
        binding.switchForeground.isChecked = settings.foregroundServiceEnabled
        binding.inputDeviceName.setText(settings.deviceName)
        binding.inputWebhookUrl.setText(settings.webhookUrl)
        binding.inputApiToken.setText(settings.apiToken)
        binding.inputHmacSecret.setText(settings.hmacSecret)
        binding.inputFilterSenders.setText(settings.filterSenders)
        binding.inputFilterKeywords.setText(settings.filterKeywords)
        binding.inputMinAmount.setText(if (settings.minAmount > 0.0) settings.minAmount.toString() else "")
        binding.switchForwardAllSms.isChecked = settings.forwardAllSms

        binding.switchWebInboxEnabled.isChecked = settings.webInboxEnabled
        binding.switchWebInboxNotify.isChecked = settings.webInboxNotificationsEnabled
        binding.inputWebInboxUrl.setText(settings.webInboxUrl)
        binding.inputWebInboxAuthMode.setText(settings.webInboxAuthMode)
        binding.inputWebInboxAuthToken.setText(settings.webInboxAuthToken)
        binding.inputWebInboxFormUrl.setText(settings.webInboxFormEndpoint)

        binding.encryptionStatusText.text = if (settings.isHardwareEncrypted) {
            "Storage Security: AES-256-GCM EncryptedSharedPreferences (Active)"
        } else {
            "Storage Security: Fallback SharedPreferences (Keystore unavailable)"
        }
        binding.switchRequireHttps.isChecked = settings.requireHttps
        binding.switchAppLock.isChecked = settings.appLockEnabled
        binding.switchScreenSecurity.isChecked = settings.screenSecurityEnabled
        binding.switchNotifyFailed.isChecked = settings.notifyOnPaymentFailed

        binding.deviceIdInfo.text = getString(R.string.device_id_label, app.deviceId)
    }

    private fun applyInputsToSettings(): Boolean {
        val app = application as GatewayApp
        val settings = app.secureSettings
        val requireHttps = binding.switchRequireHttps.isChecked

        val webhookUrl = binding.inputWebhookUrl.text?.toString().orEmpty().trim()
        if (webhookUrl.isNotBlank()) {
            val err = SecurityGuard.validateEndpointUrl(webhookUrl, requireHttps)
            if (err != null) {
                Toast.makeText(this, "Webhook URL: $err", Toast.LENGTH_LONG).show()
                return false
            }
        }

        val inboxUrl = binding.inputWebInboxUrl.text?.toString().orEmpty().trim()
        if (inboxUrl.isNotBlank()) {
            val err = SecurityGuard.validateEndpointUrl(inboxUrl, requireHttps)
            if (err != null) {
                Toast.makeText(this, "Website Inbox URL: $err", Toast.LENGTH_LONG).show()
                return false
            }
        }

        val authMode = binding.inputWebInboxAuthMode.text?.toString().orEmpty().trim().uppercase()
            .ifBlank { AppConstants.AUTH_MODE_HMAC }
        if (authMode !in setOf(
                AppConstants.AUTH_MODE_HMAC,
                AppConstants.AUTH_MODE_BEARER,
                AppConstants.AUTH_MODE_API_KEY,
                AppConstants.AUTH_MODE_NONE
            )
        ) {
            Toast.makeText(
                this,
                "Auth mode must be HMAC, BEARER, API_KEY, or NONE",
                Toast.LENGTH_LONG
            ).show()
            return false
        }

        settings.gatewayEnabled = binding.switchGateway.isChecked
        settings.foregroundServiceEnabled = binding.switchForeground.isChecked
        settings.deviceName = binding.inputDeviceName.text?.toString().orEmpty()
        settings.webhookUrl = webhookUrl
        settings.apiToken = binding.inputApiToken.text?.toString().orEmpty()
        settings.hmacSecret = binding.inputHmacSecret.text?.toString().orEmpty()
        settings.filterSenders = binding.inputFilterSenders.text?.toString().orEmpty()
        settings.filterKeywords = binding.inputFilterKeywords.text?.toString().orEmpty()
        settings.minAmount = binding.inputMinAmount.text?.toString()?.toDoubleOrNull() ?: 0.0
        settings.forwardAllSms = binding.switchForwardAllSms.isChecked

        settings.webInboxEnabled = binding.switchWebInboxEnabled.isChecked
        settings.webInboxNotificationsEnabled = binding.switchWebInboxNotify.isChecked
        settings.webInboxUrl = inboxUrl
        settings.webInboxAuthMode = authMode
        settings.webInboxAuthToken = binding.inputWebInboxAuthToken.text?.toString().orEmpty()
        settings.webInboxFormEndpoint = binding.inputWebInboxFormUrl.text?.toString().orEmpty()

        settings.requireHttps = requireHttps
        settings.appLockEnabled = binding.switchAppLock.isChecked
        settings.screenSecurityEnabled = binding.switchScreenSecurity.isChecked
        settings.notifyOnPaymentFailed = binding.switchNotifyFailed.isChecked
        return true
    }

    private fun saveSettings() {
        if (!applyInputsToSettings()) return
        val app = application as GatewayApp
        val settings = app.secureSettings

        if (settings.foregroundServiceEnabled &&
            (settings.isConfigured() || settings.isWebInboxConfigured())
        ) {
            GatewayForegroundService.start(this)
        } else {
            GatewayForegroundService.stop(this)
        }

        if (settings.isWebInboxConfigured()) {
            DeliveryScheduler.syncInboxNow(this)
        }

        Toast.makeText(this, R.string.toast_settings_saved, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun testInboxConnection() {
        if (!applyInputsToSettings()) return
        val app = application as GatewayApp
        lifecycleScope.launch {
            when (val res = app.inboxClient.fetchSubmissions(app.deviceId, null)) {
                is InboxClient.FetchResult.Success -> {
                    val inserted = app.inboxRepository.insertNew(res.submissions)
                    Toast.makeText(
                        this@SettingsActivity,
                        "Inbox OK! Found ${res.submissions.size} submission(s) (${inserted.size} new)",
                        Toast.LENGTH_LONG
                    ).show()
                }
                is InboxClient.FetchResult.Failure -> {
                    Toast.makeText(
                        this@SettingsActivity,
                        "Inbox test failed: ${res.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showImportDialog() {
        val input = EditText(this).apply {
            hint = "{\"webhook_url\":\"https://...\",\"api_token\":\"...\",\"hmac_secret\":\"...\",\"web_inbox_url\":\"https://...\"}"
            minLines = 4
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Import Config JSON")
            .setMessage("Paste a config JSON block to configure Webhook & Website Inbox in 1 tap.")
            .setView(input)
            .setPositiveButton("Import") { _, _ ->
                try {
                    val count = (application as GatewayApp)
                        .secureSettings
                        .importConfigJson(input.text.toString())
                    populateFields()
                    Toast.makeText(this, "Imported $count setting(s)", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showExportDialog() {
        if (!applyInputsToSettings()) return
        val settings = (application as GatewayApp).secureSettings
        MaterialAlertDialogBuilder(this)
            .setTitle("Export Config JSON")
            .setMessage("Choose whether to include API tokens & HMAC secrets in the exported JSON.")
            .setPositiveButton("Copy WITHOUT Secrets") { _, _ ->
                copyText(settings.exportConfigJson(includeSecrets = false))
            }
            .setNeutralButton("Copy WITH Secrets") { _, _ ->
                copyText(settings.exportConfigJson(includeSecrets = true))
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun copyText(text: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Gateway Config", text))
        Toast.makeText(this, R.string.toast_copied, Toast.LENGTH_SHORT).show()
    }

    private fun requestAllPermissions() {
        val needed = mutableListOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        } else {
            Toast.makeText(this, R.string.toast_permissions_granted, Toast.LENGTH_SHORT).show()
        }
        requestBatteryOptimizationExemption()
    }

    private fun requestBatteryOptimizationExemption() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            // OEM may block this intent
        }
    }
}
