package com.payment.smsforwarder.ui.events

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.GsonBuilder
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.data.database.PaymentEventEntity
import com.payment.smsforwarder.data.model.DeliveryStatus
import com.payment.smsforwarder.databinding.ActivityEventsBinding
import com.payment.smsforwarder.util.SecurityGuard
import com.payment.smsforwarder.worker.DeliveryScheduler
import kotlinx.coroutines.launch

class EventsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityEventsBinding
    private lateinit var app: GatewayApp
    private lateinit var adapter: EventsAdapter

    private var allEvents: List<PaymentEventEntity> = emptyList()
    private var selectedFilter: String = "ALL"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as GatewayApp
        SecurityGuard.applyScreenSecurity(this, app.secureSettings.screenSecurityEnabled)

        binding = ActivityEventsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        adapter = EventsAdapter { event -> showEventDetailDialog(event) }
        binding.eventsRecycler.layoutManager = LinearLayoutManager(this)
        binding.eventsRecycler.adapter = adapter

        when (intent.getStringExtra(EXTRA_FILTER)?.uppercase()) {
            "SENT" -> {
                selectedFilter = "SENT"
                binding.chipEventsSent.isChecked = true
            }
            "PENDING" -> {
                selectedFilter = "PENDING"
                binding.chipEventsPending.isChecked = true
            }
            "FAILED" -> {
                selectedFilter = "FAILED"
                binding.chipEventsFailed.isChecked = true
            }
        }

        binding.eventFilterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            selectedFilter = when (checkedIds.firstOrNull()) {
                R.id.chipEventsSent -> "SENT"
                R.id.chipEventsPending -> "PENDING"
                R.id.chipEventsFailed -> "FAILED"
                else -> "ALL"
            }
            applyFilter()
        }

        binding.btnClearSent.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Clear Sent Events?")
                .setMessage("Removes delivered (SENT) SMS events from local phone history.")
                .setPositiveButton("Clear") { _, _ ->
                    lifecycleScope.launch {
                        val removed = app.repository.clearSent()
                        Toast.makeText(
                            this@EventsActivity,
                            "Cleared $removed sent event(s)",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        app.repository.observeAll().observe(this) { list ->
            allEvents = list ?: emptyList()
            applyFilter()
        }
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
        binding.emptyText.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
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

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle("${event.provider.uppercase()} · ${event.transactionId}")
            .setMessage(details)
            .setNeutralButton("Copy JSON") { _, _ ->
                val json = GsonBuilder().setPrettyPrinting().create().toJson(event.toNormalizedEvent())
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("Event JSON", json))
                Toast.makeText(this, R.string.toast_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)

        if (event.deliveryStatus != DeliveryStatus.SENT.name) {
            builder.setPositiveButton("Retry Now") { _, _ ->
                DeliveryScheduler.enqueueEvent(this, event.eventId, 0L)
                Toast.makeText(this, "Retry queued for ${event.transactionId}", Toast.LENGTH_SHORT).show()
            }
        }
        builder.show()
    }

    companion object {
        const val EXTRA_FILTER = "initial_filter"
    }
}
