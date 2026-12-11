package com.payment.smsforwarder.ui.inbox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.data.database.FormSubmissionEntity
import com.payment.smsforwarder.databinding.ActivitySubmissionDetailBinding
import com.payment.smsforwarder.util.SecurityGuard
import kotlinx.coroutines.launch

class SubmissionDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySubmissionDetailBinding
    private lateinit var app: GatewayApp
    private var current: FormSubmissionEntity? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as GatewayApp
        SecurityGuard.applyScreenSecurity(this, app.secureSettings.screenSecurityEnabled)

        binding = ActivitySubmissionDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        val id = intent.getStringExtra(EXTRA_SUBMISSION_ID).orEmpty()
        if (id.isBlank()) {
            finish()
            return
        }

        // Automatically mark read when opened
        lifecycleScope.launch {
            val existing = app.inboxRepository.getById(id)
            if (existing != null && !existing.isRead) {
                app.inboxRepository.setRead(id, true)
                app.inboxClient.updateRemoteSubmission(app.deviceId, id, isRead = true)
            }
        }

        app.inboxRepository.observeById(id).observe(this) { item ->
            if (item == null) return@observe
            current = item
            bindSubmission(item)
        }

        binding.btnReplyEmail.setOnClickListener { replyViaEmail() }
        binding.btnCallSender.setOnClickListener { callSender() }
        binding.btnToggleStar.setOnClickListener { toggleStar() }
        binding.btnCopyAll.setOnClickListener { copyAll() }
        binding.btnArchive.setOnClickListener { toggleArchive() }
        binding.btnDelete.setOnClickListener { confirmDelete() }
    }

    private fun bindSubmission(item: FormSubmissionEntity) {
        binding.detailBadge.text = "${item.formName.uppercase()} · ${item.sourceName.uppercase()} · ${item.status}"
        binding.detailSubject.text = item.subject
        binding.detailSender.text = "From: ${item.senderName}"

        if (!item.senderEmail.isNullOrBlank()) {
            binding.detailEmail.visibility = View.VISIBLE
            binding.detailEmail.text = "Email: ${item.senderEmail}"
            binding.btnReplyEmail.isEnabled = true
        } else {
            binding.detailEmail.visibility = View.GONE
            binding.btnReplyEmail.isEnabled = false
        }

        if (!item.senderPhone.isNullOrBlank()) {
            binding.detailPhone.visibility = View.VISIBLE
            binding.detailPhone.text = "Phone: ${item.senderPhone}"
            binding.btnCallSender.isEnabled = true
        } else {
            binding.detailPhone.visibility = View.GONE
            binding.btnCallSender.isEnabled = false
        }

        val srcLine = item.sourceUrl?.takeIf { it.isNotBlank() }?.let { "\nSource: $it" } ?: ""
        binding.detailTime.text = "Received: ${item.receivedAtIso}$srcLine"
        binding.detailMessage.text = item.message

        binding.btnToggleStar.text = if (item.isStarred) "UNSTAR ★" else "STAR ☆"
        binding.btnArchive.text = if (item.status == "ARCHIVED") "UNARCHIVE" else "ARCHIVE"

        val fieldsText = formatCustomFields(item.fieldsJson)
        if (fieldsText.isNotBlank()) {
            binding.customFieldsLabel.visibility = View.VISIBLE
            binding.customFieldsCard.visibility = View.VISIBLE
            binding.detailFieldsText.text = fieldsText
        } else {
            binding.customFieldsLabel.visibility = View.GONE
            binding.customFieldsCard.visibility = View.GONE
        }
    }

    private fun formatCustomFields(json: String): String {
        return try {
            val type = object : TypeToken<Map<String, String>>() {}.type
            val map: Map<String, String> = Gson().fromJson(json, type) ?: emptyMap()
            map.entries.joinToString("\n") { "${it.key}: ${it.value}" }
        } catch (_: Exception) {
            json
        }
    }

    private fun replyViaEmail() {
        val email = current?.senderEmail ?: return
        val subject = "Re: ${current?.subject.orEmpty()}"
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:${Uri.encode(email)}?subject=${Uri.encode(subject)}")
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No email app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun callSender() {
        val phone = current?.senderPhone ?: return
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(phone)}"))
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No dialer app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleStar() {
        val item = current ?: return
        val next = !item.isStarred
        lifecycleScope.launch {
            app.inboxRepository.setStarred(item.id, next)
            app.inboxClient.updateRemoteSubmission(app.deviceId, item.id, isStarred = next)
        }
    }

    private fun toggleArchive() {
        val item = current ?: return
        val nextStatus = if (item.status == "ARCHIVED") "READ" else "ARCHIVED"
        lifecycleScope.launch {
            app.inboxRepository.setStatus(item.id, nextStatus)
            app.inboxClient.updateRemoteSubmission(app.deviceId, item.id, status = nextStatus)
            Toast.makeText(
                this@SubmissionDetailActivity,
                if (nextStatus == "ARCHIVED") "Archived" else "Moved back to inbox",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun copyAll() {
        val item = current ?: return
        val summary = buildString {
            appendLine("${item.formName} (${item.sourceName})")
            appendLine("Subject: ${item.subject}")
            appendLine("From: ${item.senderName}")
            item.senderEmail?.let { appendLine("Email: $it") }
            item.senderPhone?.let { appendLine("Phone: $it") }
            appendLine("Time: ${item.receivedAtIso}")
            appendLine()
            appendLine(item.message)
            val fields = formatCustomFields(item.fieldsJson)
            if (fields.isNotBlank()) {
                appendLine()
                appendLine("--- Fields ---")
                appendLine(fields)
            }
        }
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Website Submission", summary))
        Toast.makeText(this, R.string.toast_copied, Toast.LENGTH_SHORT).show()
    }

    private fun confirmDelete() {
        val item = current ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete Submission?")
            .setMessage("This removes the submission from your phone (and server if connected).")
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch {
                    app.inboxRepository.deleteById(item.id)
                    app.inboxClient.deleteRemoteSubmission(app.deviceId, item.id)
                    finish()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    companion object {
        const val EXTRA_SUBMISSION_ID = "submission_id"
    }
}
