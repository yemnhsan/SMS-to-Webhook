package com.payment.smsforwarder.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.data.model.WebsiteSlot
import com.payment.smsforwarder.data.prefs.SecureSettings
import com.payment.smsforwarder.databinding.ActivityWebsiteSettingsBinding
import com.payment.smsforwarder.network.InboxClient
import com.payment.smsforwarder.service.GatewayForegroundService
import com.payment.smsforwarder.util.AppConstants
import com.payment.smsforwarder.util.ConnectionUiHelper
import com.payment.smsforwarder.util.SecurityGuard
import com.payment.smsforwarder.worker.DeliveryScheduler
import kotlinx.coroutines.launch

class WebsiteSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWebsiteSettingsBinding
    private lateinit var app: GatewayApp
    private var selectedSlotIndex: Int = 0
    private var selectedAuthMode: String = AppConstants.AUTH_MODE_HMAC

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as GatewayApp
        SecurityGuard.applyScreenSecurity(this, app.secureSettings.screenSecurityEnabled)

        binding = ActivityWebsiteSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        populateGlobalAndSlot(0)

        app.connectionState.websiteState.observe(this) { state ->
            ConnectionUiHelper.bindPill(binding.websiteStatusPill, state, "Connected")
            binding.websiteStatusDetail.text = ConnectionUiHelper.formatSubtitle(state)
        }

        binding.websiteSlotChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val nextSlot = if (checkedIds.firstOrNull() == R.id.chipSlot2) 1 else 0
            if (nextSlot != selectedSlotIndex) {
                selectedSlotIndex = nextSlot
                populateSlot(selectedSlotIndex)
            }
        }

        binding.authModeChips.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedAuthMode = when (checkedIds.firstOrNull()) {
                R.id.chipAuthBearer -> AppConstants.AUTH_MODE_BEARER
                R.id.chipAuthApiKey -> AppConstants.AUTH_MODE_API_KEY
                R.id.chipAuthNone -> AppConstants.AUTH_MODE_NONE
                else -> AppConstants.AUTH_MODE_HMAC
            }
            updateAuthFieldsVisibility()
        }

        binding.websiteDeviceIdInfo.setOnClickListener {
            copyText("Device ID", app.deviceId)
        }

        binding.btnWebsiteGenerateKeys.setOnClickListener {
            binding.inputWebsiteApiToken.setText(SecurityGuard.generateSecureHex(24))
            binding.inputWebsiteHmacSecret.setText(SecurityGuard.generateSecureHex(32))
            Toast.makeText(
                this,
                "Generated API Token & HMAC Secret! Register them on your server via Copy Device Setup.",
                Toast.LENGTH_LONG
            ).show()
        }

        binding.btnWebsiteCopyCreds.setOnClickListener { showDeviceCredsDialog() }
        binding.btnTestWebsite.setOnClickListener { saveAndConnect() }
        binding.btnCopySnippet.setOnClickListener { showSnippetDialog() }
        binding.btnSaveWebsite.setOnClickListener {
            if (saveInputs()) {
                updateSlotCounterAndChips()
                Toast.makeText(
                    this,
                    "Saved Website ${selectedSlotIndex + 1} (${app.secureSettings.configuredWebsiteCount()}/${SecureSettings.MAX_WEBSITES})",
                    Toast.LENGTH_SHORT
                ).show()
                finish()
            }
        }
        binding.btnRemoveWebsite.setOnClickListener { confirmRemoveSlot() }
    }

    private fun populateGlobalAndSlot(slotIndex: Int) {
        val s = app.secureSettings
        selectedSlotIndex = slotIndex
        binding.switchWebInboxEnabled.isChecked = s.webInboxEnabled
        binding.switchWebInboxNotify.isChecked = s.webInboxNotificationsEnabled
        binding.inputWebsiteApiToken.setText(s.apiToken)
        binding.inputWebsiteHmacSecret.setText(s.hmacSecret)
        binding.websiteDeviceIdInfo.text = getString(R.string.device_id_label, app.deviceId)
        populateSlot(slotIndex)
        updateSlotCounterAndChips()
    }

    private fun populateSlot(slotIndex: Int) {
        val slot = app.secureSettings.getWebsiteSlot(slotIndex)
        binding.inputWebsiteName.setText(slot.siteName)
        binding.inputWebInboxUrl.setText(slot.inboxUrl)
        binding.inputWebInboxAuthToken.setText(slot.authToken)
        binding.inputWebInboxFormUrl.setText(slot.formEndpoint)

        selectedAuthMode = slot.authMode.uppercase()
        when (selectedAuthMode) {
            AppConstants.AUTH_MODE_BEARER -> binding.chipAuthBearer.isChecked = true
            AppConstants.AUTH_MODE_API_KEY -> binding.chipAuthApiKey.isChecked = true
            AppConstants.AUTH_MODE_NONE -> binding.chipAuthNone.isChecked = true
            else -> binding.chipAuthHmac.isChecked = true
        }
        updateAuthFieldsVisibility()
        binding.btnRemoveWebsite.visibility = if (slot.isConfigured()) View.VISIBLE else View.GONE
    }

    private fun updateSlotCounterAndChips() {
        val s = app.secureSettings
        val count = s.configuredWebsiteCount()
        binding.websiteSlotCounter.text = "$count/${SecureSettings.MAX_WEBSITES} Websites"

        val slot1 = s.getWebsiteSlot(0)
        val slot2 = s.getWebsiteSlot(1)
        binding.chipSlot1.text = if (slot1.isConfigured()) "1 · ${slot1.displayName().take(16)}" else "Website 1 (Empty)"
        binding.chipSlot2.text = if (slot2.isConfigured()) "2 · ${slot2.displayName().take(16)}" else "Website 2 (Empty)"
    }

    private fun updateAuthFieldsVisibility() {
        binding.hmacCredentialsGroup.visibility =
            if (selectedAuthMode == AppConstants.AUTH_MODE_HMAC) View.VISIBLE else View.GONE

        binding.layoutAuthToken.visibility = when (selectedAuthMode) {
            AppConstants.AUTH_MODE_BEARER, AppConstants.AUTH_MODE_API_KEY -> View.VISIBLE
            else -> View.GONE
        }
    }

    private fun saveInputs(): Boolean {
        val s = app.secureSettings
        val inboxUrl = binding.inputWebInboxUrl.text?.toString().orEmpty().trim()
        if (inboxUrl.isNotBlank()) {
            val err = SecurityGuard.validateEndpointUrl(inboxUrl, s.requireHttps)
            if (err != null) {
                Toast.makeText(this, "Website Inbox URL: $err", Toast.LENGTH_LONG).show()
                return false
            }
        }

        s.webInboxEnabled = binding.switchWebInboxEnabled.isChecked
        s.webInboxNotificationsEnabled = binding.switchWebInboxNotify.isChecked

        if (selectedAuthMode == AppConstants.AUTH_MODE_HMAC) {
            val newApi = binding.inputWebsiteApiToken.text?.toString().orEmpty().trim()
            val newHmac = binding.inputWebsiteHmacSecret.text?.toString().orEmpty().trim()
            if (newApi != s.apiToken || newHmac != s.hmacSecret) {
                s.resetWebsiteVerification()
            }
            s.apiToken = newApi
            s.hmacSecret = newHmac
        }

        val updatedSlot = WebsiteSlot(
            slotIndex = selectedSlotIndex,
            siteName = binding.inputWebsiteName.text?.toString().orEmpty(),
            inboxUrl = inboxUrl,
            formEndpoint = binding.inputWebInboxFormUrl.text?.toString().orEmpty(),
            authMode = selectedAuthMode,
            authToken = binding.inputWebInboxAuthToken.text?.toString().orEmpty()
        )
        s.saveWebsiteSlot(updatedSlot)
        updateSlotCounterAndChips()
        binding.btnRemoveWebsite.visibility = if (updatedSlot.isConfigured()) View.VISIBLE else View.GONE

        app.connectionState.refreshFromSettings()
        if (s.foregroundServiceEnabled && (s.isConfigured() || s.isWebInboxConfigured())) {
            GatewayForegroundService.start(this)
        }
        if (s.isWebInboxConfigured()) {
            DeliveryScheduler.ensurePeriodicInboxSync(this)
        }
        return true
    }

    private fun confirmRemoveSlot() {
        val slot = app.secureSettings.getWebsiteSlot(selectedSlotIndex)
        MaterialAlertDialogBuilder(this)
            .setTitle("Remove Website ${selectedSlotIndex + 1}?")
            .setMessage("Disconnects ${slot.displayName()} from this slot (existing saved messages stay in your inbox).")
            .setPositiveButton("Remove") { _, _ ->
                app.secureSettings.clearWebsiteSlot(selectedSlotIndex)
                app.connectionState.refreshFromSettings()
                populateSlot(selectedSlotIndex)
                updateSlotCounterAndChips()
                Toast.makeText(
                    this,
                    "Removed (${app.secureSettings.configuredWebsiteCount()}/${SecureSettings.MAX_WEBSITES} Websites)",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveAndConnect() {
        if (!saveInputs()) return
        val activeSlot = app.secureSettings.getWebsiteSlot(selectedSlotIndex)
        if (!activeSlot.isConfigured()) {
            Toast.makeText(this, "Enter a Website Inbox API URL first", Toast.LENGTH_SHORT).show()
            return
        }
        binding.btnTestWebsite.isEnabled = false
        lifecycleScope.launch {
            val res = app.inboxClient.fetchSubmissionsForSlot(app.deviceId, activeSlot, null, updateGlobalState = true)
            binding.btnTestWebsite.isEnabled = true
            when (res) {
                is InboxClient.FetchResult.Success -> {
                    val inserted = app.inboxRepository.insertNew(res.submissions)
                    if (!res.serverTimeIso.isNullOrBlank()) {
                        app.secureSettings.updateSlotLastSync(activeSlot.slotIndex, res.serverTimeIso)
                    }
                    Toast.makeText(
                        this@WebsiteSettingsActivity,
                        "Connected to ${activeSlot.displayName()}! Synced ${res.submissions.size} submission(s) (${inserted.size} new)",
                        Toast.LENGTH_LONG
                    ).show()
                }
                is InboxClient.FetchResult.Failure -> {
                    Toast.makeText(
                        this@WebsiteSettingsActivity,
                        "Connection failed: ${res.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showDeviceCredsDialog() {
        val apiToken = binding.inputWebsiteApiToken.text?.toString().orEmpty().trim()
        val hmacSecret = binding.inputWebsiteHmacSecret.text?.toString().orEmpty().trim()
        if (apiToken.isBlank() || hmacSecret.isBlank()) {
            Toast.makeText(this, "Generate or enter API Token & HMAC Secret first", Toast.LENGTH_SHORT).show()
            return
        }
        val inboxUrl = binding.inputWebInboxUrl.text?.toString().orEmpty().trim()
        val serverBase = if (inboxUrl.contains("/inbox/")) {
            inboxUrl.substringBefore("/inbox/")
        } else {
            "https://YOUR-SERVER-URL"
        }

        val cmd = """
            curl -X POST $serverBase/admin/devices \
              -H "Content-Type: application/json" \
              -H "X-Admin-Token: YOUR_ADMIN_TOKEN" \
              -d '{"device_id":"${app.deviceId}","device_name":"${app.secureSettings.deviceName}","api_token":"$apiToken","hmac_secret":"$hmacSecret"}'
        """.trimIndent()

        MaterialAlertDialogBuilder(this)
            .setTitle("Register Device for HMAC")
            .setMessage(
                "Run this once to register your phone on your server (or switch Auth Mode to 'Bearer' and paste your Render ADMIN_TOKEN):\n\n$cmd"
            )
            .setPositiveButton("Copy Command") { _, _ -> copyText("Register Device", cmd) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSnippetDialog() {
        val formEndpoint = binding.inputWebInboxFormUrl.text?.toString().orEmpty().trim().ifBlank {
            val inboxUrl = binding.inputWebInboxUrl.text?.toString().orEmpty().trim()
            if (inboxUrl.contains("/inbox/submissions")) {
                inboxUrl.substringBefore("/inbox/submissions") + "/forms/submit/YOUR_CHANNEL_KEY"
            } else {
                "https://YOUR-SERVER/forms/submit/YOUR_CHANNEL_KEY"
            }
        }

        val snippet = """
            <!-- HTML Contact / Contract Form (supports pictures & files!) -->
            <form action="$formEndpoint" method="POST" enctype="multipart/form-data">
              <input name="form_name" type="hidden" value="Contact Form" />
              <input name="_gotcha" style="display:none" />
              <input name="name" placeholder="Name" required />
              <input name="email" type="email" placeholder="Email" required />
              <input name="phone" placeholder="Phone" />
              <input name="attachment" type="file" accept="image/*,.pdf,.doc,.docx" multiple />
              <textarea name="message" required></textarea>
              <button type="submit">Submit</button>
            </form>

            // Or JavaScript / React FormData (for drag & drop files):
            const fd = new FormData();
            fd.append("form_name", "Contract Form");
            fd.append("name", name);
            fd.append("email", email);
            fd.append("message", message);
            if (file) fd.append("attachment", file);
            await fetch("$formEndpoint", { method: "POST", body: fd });
        """.trimIndent()

        MaterialAlertDialogBuilder(this)
            .setTitle("Website Form Snippet")
            .setMessage(snippet)
            .setPositiveButton("Copy Snippet") { _, _ -> copyText("Website Form Snippet", snippet) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun copyText(label: String, value: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(this, R.string.toast_copied, Toast.LENGTH_SHORT).show()
    }
}
