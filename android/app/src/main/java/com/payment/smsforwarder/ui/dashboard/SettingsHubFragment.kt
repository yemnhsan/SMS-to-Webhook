package com.payment.smsforwarder.ui.dashboard

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.databinding.FragmentSettingsHubBinding
import com.payment.smsforwarder.ui.settings.PaymentSettingsActivity
import com.payment.smsforwarder.ui.settings.SecuritySettingsActivity
import com.payment.smsforwarder.ui.settings.WebsiteSettingsActivity
import com.payment.smsforwarder.util.ConnectionUiHelper

class SettingsHubFragment : Fragment() {

    private var _binding: FragmentSettingsHubBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsHubBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val app = requireActivity().application as GatewayApp

        app.connectionState.paymentState.observe(viewLifecycleOwner) { state ->
            ConnectionUiHelper.bindPill(binding.hubPaymentStatus, state, "Connected")
        }

        app.connectionState.websiteState.observe(viewLifecycleOwner) { state ->
            ConnectionUiHelper.bindPill(binding.hubWebsiteStatus, state, "Connected")
        }

        binding.cardPaymentSetup.setOnClickListener {
            startActivity(Intent(requireContext(), PaymentSettingsActivity::class.java))
        }
        binding.cardWebsiteSetup.setOnClickListener {
            startActivity(Intent(requireContext(), WebsiteSettingsActivity::class.java))
        }
        binding.cardSecuritySetup.setOnClickListener {
            startActivity(Intent(requireContext(), SecuritySettingsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        val app = requireActivity().application as GatewayApp
        val siteCount = app.secureSettings.configuredWebsiteCount()
        binding.hubWebsiteTitle.text =
            "2. Website Form Inbox ($siteCount/${com.payment.smsforwarder.data.prefs.SecureSettings.MAX_WEBSITES})"
        val parts = mutableListOf<String>()
        parts += if (app.secureSettings.requireHttps) "HTTPS Strict" else "HTTP Allowed"
        parts += if (app.secureSettings.isHardwareEncrypted) "AES-256 Keystore" else "Local Prefs"
        if (app.secureSettings.appLockEnabled) parts += "App Lock ON"
        binding.hubSecuritySummary.text = parts.joinToString(" · ")
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
