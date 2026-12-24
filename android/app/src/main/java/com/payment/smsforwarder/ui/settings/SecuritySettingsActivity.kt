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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.databinding.ActivitySecuritySettingsBinding
import com.payment.smsforwarder.service.GatewayForegroundService
import com.payment.smsforwarder.util.SecurityGuard

class SecuritySettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySecuritySettingsBinding
    private lateinit var app: GatewayApp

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
        app = application as GatewayApp
        SecurityGuard.applyScreenSecurity(this, app.secureSettings.screenSecurityEnabled)

        binding = ActivitySecuritySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        populate()

        binding.btnImportConfig.setOnClickListener { showImportDialog() }
        binding.btnExportConfig.setOnClickListener { showExportDialog() }
        binding.btnRequestPermissions.setOnClickListener { requestAllPermissions() }
        binding.btnSaveSecurity.setOnClickListener { saveSecurity() }
    }

    private fun populate() {
        val s = app.secureSettings
        binding.encryptionStatusText.text = if (s.isHardwareEncrypted) {
            "Storage: AES-256-GCM Hardware Keystore (Active)"
        } else {
            "Storage: Fallback Local Preferences (Keystore unavailable)"
        }
        binding.switchRequireHttps.isChecked = s.requireHttps
        binding.switchAppLock.isChecked = s.appLockEnabled
        binding.switchScreenSecurity.isChecked = s.screenSecurityEnabled
        binding.switchForeground.isChecked = s.foregroundServiceEnabled
        binding.switchNotifyFailed.isChecked = s.notifyOnPaymentFailed
    }

    private fun saveSecurity() {
        val s = app.secureSettings
        s.requireHttps = binding.switchRequireHttps.isChecked
        s.appLockEnabled = binding.switchAppLock.isChecked
        s.screenSecurityEnabled = binding.switchScreenSecurity.isChecked
        s.foregroundServiceEnabled = binding.switchForeground.isChecked
        s.notifyOnPaymentFailed = binding.switchNotifyFailed.isChecked

        if (s.foregroundServiceEnabled && (s.isConfigured() || s.isWebInboxConfigured())) {
            GatewayForegroundService.start(this)
        } else {
            GatewayForegroundService.stop(this)
        }

        Toast.makeText(this, R.string.toast_settings_saved, Toast.LENGTH_SHORT).show()
        finish()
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
                    val count = app.secureSettings.importConfigJson(input.text.toString())
                    app.connectionState.refreshFromSettings()
                    populate()
                    Toast.makeText(this, "Imported $count setting(s)", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(this, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showExportDialog() {
        val s = app.secureSettings
        MaterialAlertDialogBuilder(this)
            .setTitle("Export Config JSON")
            .setMessage("Choose whether to include API tokens & HMAC secrets in the exported JSON.")
            .setPositiveButton("Copy WITHOUT Secrets") { _, _ ->
                copyText(s.exportConfigJson(includeSecrets = false))
            }
            .setNeutralButton("Copy WITH Secrets") { _, _ ->
                copyText(s.exportConfigJson(includeSecrets = true))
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
