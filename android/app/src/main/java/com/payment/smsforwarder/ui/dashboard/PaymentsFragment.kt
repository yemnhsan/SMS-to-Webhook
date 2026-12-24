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
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.GsonBuilder
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.data.database.PaymentEventEntity
import com.payment.smsforwarder.data.model.DeliveryStatus
import com.payment.smsforwarder.databinding.FragmentPaymentsBinding
import com.payment.smsforwarder.network.WebhookClient
import com.payment.smsforwarder.ui.events.EventsAdapter
import com.payment.smsforwarder.ui.simulator.SimulatorActivity
import com.payment.smsforwarder.util.ConnectionUiHelper
import com.payment.smsforwarder.worker.DeliveryScheduler
import kotlinx.coroutines.launch

class PaymentsFragment : Fragment() {

    private var _binding: FragmentPaymentsBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: EventsAdapter
    private var allEvents: List<PaymentEventEntity> = emptyList()
    private var selectedFilter = "ALL"
    private var suppressSwitchEvent = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPaymentsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val app = requireActivity().application as GatewayApp

        adapter = EventsAdapter { event -> showEventDetailDialog(event) }
        binding.paymentsRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.paymentsRecycler.adapter = adapter

        app.connectionState.paymentState.observe(viewLifecycleOwner) { state ->
            ConnectionUiHelper.bindPill(binding.paymentsStatusPill, state, "Connected")
            binding.paymentsStatusDetail.text = ConnectionUiHelper.formatSubtitle(state)
        }

        binding.paymentsGatewaySwitch.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchEvent) return@setOnCheckedChangeListener
            app.secureSettings.gatewayEnabled = isChecked
            app.connectionState.refreshFromSettings()
        }

        binding.btnPaymentsTest.setOnClickListener {
            binding.btnPaymentsTest.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                val res = app.webhookClient.testConnection(app.deviceId)
                if (_binding != null) binding.btnPaymentsTest.isEnabled = true
                val msg = when (res) {
                    is WebhookClient.Result.Success -> "Webhook Connected (HTTP ${res.httpCode})"
                    is WebhookClient.Result.Failure -> "Failed: ${res.message}"
                }
                Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
            }
        }

        binding.btnPaymentsRetry.setOnClickListener {
            DeliveryScheduler.enqueueAllPending(requireContext())
            Toast.makeText(requireContext(), R.string.toast_retry_queued, Toast.LENGTH_SHORT).show()
        }

        binding.btnPaymentsSimulate.setOnClickListener {
            startActivity(Intent(requireContext(), SimulatorActivity::class.java))
        }

        binding.paymentsFilterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedFilter = when (checkedIds.firstOrNull()) {
                R.id.chipPayQueue -> "PENDING"
                R.id.chipPaySent -> "SENT"
                R.id.chipPayFailed -> "FAILED"
                else -> "ALL"
            }
            applyFilter()
        }

        binding.btnPaymentsClearSent.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Clear Sent Events?")
                .setMessage("Removes delivered (SENT) SMS events from local history.")
                .setPositiveButton("Clear") { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        val removed = app.repository.clearSent()
                        Toast.makeText(
                            requireContext(),
                            "Cleared $removed sent event(s)",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        app.repository.observeAll().observe(viewLifecycleOwner) { list ->
            allEvents = list ?: emptyList()
            applyFilter()
        }
    }

    override fun onResume() {
        super.onResume()
        val app = requireActivity().application as GatewayApp
        suppressSwitchEvent = true
        binding.paymentsGatewaySwitch.isChecked = app.secureSettings.gatewayEnabled
        suppressSwitchEvent = false
    }

    private fun applyFilter() {
        val filtered = when (selectedFilter) {
            "SENT" -> allEvents.filter { it.deliveryStatus == DeliveryStatus.SENT.name }
            "PENDING" -> allEvents.filter {
                it.deliveryStatus == DeliveryStatus.PENDING.name ||
                    it.deliveryStatus == DeliveryStatus.SENDING.name
            }
            "FAILED" -> allEvents.filter { it.deliveryStatus == DeliveryStatus.FAILED.name }
            else -> allEvents
        }
        adapter.submitList(filtered)
        binding.paymentsEmptyText.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showEventDetailDialog(event: PaymentEventEntity) {
        val details = buildString {
            appendLine("Event ID: ${event.eventId}")
            appendLine("Provider: ${event.provider.uppercase()}")
            appendLine("Status: ${event.deliveryStatus} (attempts: ${event.attemptCount})")
            appendLine("Amount: ${event.amount} ${event.currency}")
            appendLine("Trx ID: ${event.transactionId}")
            appendLine("Sender: ${event.senderIdentifier}")
            if (!event.reference.isNullOrBlank()) appendLine("Ref: ${event.reference}")
            appendLine("Time: ${event.timestamp}")
            if (!event.lastError.isNullOrBlank()) appendLine("\nLast Error:\n${event.lastError}")
            if (!event.rawSms.isNullOrBlank()) appendLine("\nRaw SMS:\n${event.rawSms}")
        }

        val builder = MaterialAlertDialogBuilder(requireContext())
            .setTitle("${event.provider.uppercase()} · ${event.transactionId}")
            .setMessage(details)
            .setNeutralButton("Copy JSON") { _, _ ->
                val json = GsonBuilder().setPrettyPrinting().create().toJson(event.toNormalizedEvent())
                val cm = requireContext().getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("Event JSON", json))
                Toast.makeText(requireContext(), R.string.toast_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)

        if (event.deliveryStatus != DeliveryStatus.SENT.name) {
            builder.setPositiveButton("Retry Now") { _, _ ->
                DeliveryScheduler.enqueueEvent(requireContext(), event.eventId, 0L)
                Toast.makeText(requireContext(), "Retry queued for ${event.transactionId}", Toast.LENGTH_SHORT).show()
            }
        }
        builder.show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
