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

        populate()

        app.connectionState.websiteState.observe(this) { state ->
            ConnectionUiHelper.bindPill(binding.websiteStatusPill, state, "Connected")
            binding.websiteStatusDetail.text = ConnectionUiHelper.formatSubtitle(state)
        }

        binding.authModeChips.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedAuthMode = when (checkedIds.firstOrNull()) {
                R.id.chipAuthBearer -> AppConstants.AUTH_MODE_BEARER
                R.id.chipAuthApiKey -> AppConstants.AUTH_MODE_API_KEY
                R.id.chipAuthNone -> AppConstants.AUTH_MODE_NONE
                else -> AppConstants.AUTH_MODE_HMAC
            }
            updateTokenVisibility()
        }

        binding.btnTestWebsite.setOnClickListener { saveAndConnect() }
        binding.btnCopySnippet.setOnClickListener { showSnippetDialog() }
        binding.btnSaveWebsite.setOnClickListener {
            if (saveInputs()) {
                Toast.makeText(this, R.string.toast_settings_saved, Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    private fun populate() {
        val s = app.secureSettings
        binding.switchWebInboxEnabled.isChecked = s.webInboxEnabled
        binding.switchWebInboxNotify.isChecked = s.webInboxNotificationsEnabled
        binding.inputWebsiteName.setText(s.webInboxSiteName)
        binding.inputWebInboxUrl.setText(s.webInboxUrl)
        binding.inputWebInboxAuthToken.setText(s.webInboxAuthToken)
        binding.inputWebInboxFormUrl.setText(s.webInboxFormEndpoint)

        selectedAuthMode = s.webInboxAuthMode.uppercase()
        when (selectedAuthMode) {
            AppConstants.AUTH_MODE_BEARER -> binding.chipAuthBearer.isChecked = true
            AppConstants.AUTH_MODE_API_KEY -> binding.chipAuthApiKey.isChecked = true
            AppConstants.AUTH_MODE_NONE -> binding.chipAuthNone.isChecked = true
            else -> binding.chipAuthHmac.isChecked = true
        }
        updateTokenVisibility()
    }

    private fun updateTokenVisibility() {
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
        s.webInboxSiteName = binding.inputWebsiteName.text?.toString().orEmpty()
        s.webInboxUrl = inboxUrl
        s.webInboxAuthMode = selectedAuthMode
        s.webInboxAuthToken = binding.inputWebInboxAuthToken.text?.toString().orEmpty()
        s.webInboxFormEndpoint = binding.inputWebInboxFormUrl.text?.toString().orEmpty()

        app.connectionState.refreshFromSettings()
        if (s.foregroundServiceEnabled && (s.isConfigured() || s.isWebInboxConfigured())) {
            GatewayForegroundService.start(this)
        }
        if (s.isWebInboxConfigured()) {
            DeliveryScheduler.ensurePeriodicInboxSync(this)
        }
        return true
    }

    private fun saveAndConnect() {
        if (!saveInputs()) return
        binding.btnTestWebsite.isEnabled = false
        lifecycleScope.launch {
            val res = app.inboxClient.fetchSubmissions(app.deviceId, null)
            binding.btnTestWebsite.isEnabled = true
            when (res) {
                is InboxClient.FetchResult.Success -> {
                    val inserted = app.inboxRepository.insertNew(res.submissions)
                    if (!res.serverTimeIso.isNullOrBlank()) {
                        app.secureSettings.webInboxLastSyncIso = res.serverTimeIso
                    }
                    Toast.makeText(
                        this@WebsiteSettingsActivity,
                        "Connected! Synced ${res.submissions.size} submission(s) (${inserted.size} new)",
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
            .setPositiveButton("Copy Snippet") { _, _ ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("Website Form Snippet", snippet))
                Toast.makeText(this, R.string.toast_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
