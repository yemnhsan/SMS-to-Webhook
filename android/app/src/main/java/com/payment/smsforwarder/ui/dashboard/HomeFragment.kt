package com.payment.smsforwarder.ui.dashboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.databinding.FragmentHomeBinding
import com.payment.smsforwarder.network.WebhookClient
import com.payment.smsforwarder.ui.settings.PaymentSettingsActivity
import com.payment.smsforwarder.ui.settings.WebsiteSettingsActivity
import com.payment.smsforwarder.util.ConnectionUiHelper
import kotlinx.coroutines.launch

class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val app = requireActivity().application as GatewayApp

        app.connectionState.paymentState.observe(viewLifecycleOwner) { state ->
            ConnectionUiHelper.bindPill(binding.homePaymentPill, state, "Connected")
            binding.homePaymentTarget.text = ConnectionUiHelper.formatSubtitle(state)
        }

        app.connectionState.websiteState.observe(viewLifecycleOwner) { state ->
            ConnectionUiHelper.bindPill(binding.homeWebsitePill, state, "Connected")
            binding.homeWebsiteTarget.text = ConnectionUiHelper.formatSubtitle(state)
        }

        app.repository.observeQueueCount().observe(viewLifecycleOwner) {
            binding.homeQueueCount.text = (it ?: 0).toString()
        }
        app.repository.observeSentCount().observe(viewLifecycleOwner) {
            binding.homeSentCount.text = (it ?: 0).toString()
        }
        app.repository.observeFailedCount().observe(viewLifecycleOwner) {
            binding.homeFailedCount.text = (it ?: 0).toString()
        }

        var unread = 0
        var latestLine = "No website form submissions yet."
        fun updateInboxSummary() {
            binding.homeUnreadSummary.text = "$unread unread message(s)\n$latestLine"
        }

        app.inboxRepository.observeUnreadCount().observe(viewLifecycleOwner) {
            unread = it ?: 0
            updateInboxSummary()
        }
        app.inboxRepository.observeLatest().observe(viewLifecycleOwner) { sub ->
            latestLine = if (sub == null) {
                "No website form submissions yet."
            } else {
                "Latest: ${sub.formName} from ${sub.senderName}"
            }
            updateInboxSummary()
        }

        binding.homeDeviceId.text = getString(R.string.device_id_label, app.deviceId)
        binding.homeDeviceId.setOnClickListener {
            val cm = requireContext().getSystemService(ClipboardManager::class.java)
            cm.setPrimaryClip(ClipData.newPlainText("Device ID", app.deviceId))
            Toast.makeText(requireContext(), R.string.toast_copied, Toast.LENGTH_SHORT).show()
        }

        binding.btnHomeTestWebhook.setOnClickListener {
            binding.btnHomeTestWebhook.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                val res = app.webhookClient.testConnection(app.deviceId)
                if (_binding != null) binding.btnHomeTestWebhook.isEnabled = true
                val msg = when (res) {
                    is WebhookClient.Result.Success -> "Payment Webhook Connected (HTTP ${res.httpCode})"
                    is WebhookClient.Result.Failure -> "Failed: ${res.message}"
                }
                Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
            }
        }

        binding.btnHomeSetupWebhook.setOnClickListener {
            startActivity(Intent(requireContext(), PaymentSettingsActivity::class.java))
        }

        binding.btnHomeOpenInbox.setOnClickListener {
            (activity as? DashboardActivity)?.selectTab(R.id.nav_inbox)
        }

        binding.btnHomeSetupWebsite.setOnClickListener {
            startActivity(Intent(requireContext(), WebsiteSettingsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        val app = requireActivity().application as GatewayApp
        val parts = mutableListOf<String>()
        parts += if (app.secureSettings.requireHttps) "HTTPS Strict" else "HTTP Allowed"
        parts += if (app.secureSettings.isHardwareEncrypted) "AES-256 Keystore" else "Local Prefs"
        if (app.secureSettings.appLockEnabled) parts += "App Lock"
        binding.homeSecuritySummary.text = parts.joinToString(" · ")
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
