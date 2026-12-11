package com.payment.smsforwarder.ui.inbox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.data.database.FormSubmissionEntity
import com.payment.smsforwarder.databinding.ActivityInboxBinding
import com.payment.smsforwarder.network.InboxClient
import com.payment.smsforwarder.util.SecurityGuard
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

class InboxActivity : AppCompatActivity() {

    private lateinit var binding: ActivityInboxBinding
    private lateinit var app: GatewayApp
    private lateinit var adapter: SubmissionsAdapter

    private var allItems: List<FormSubmissionEntity> = emptyList()
    private var currentFilter: Filter = Filter.ALL
    private var searchQuery: String = ""

    private enum class Filter { ALL, UNREAD, STARRED, ARCHIVED }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as GatewayApp
        SecurityGuard.applyScreenSecurity(this, app.secureSettings.screenSecurityEnabled)

        binding = ActivityInboxBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        adapter = SubmissionsAdapter { submission ->
            val intent = Intent(this, SubmissionDetailActivity::class.java).apply {
                putExtra(SubmissionDetailActivity.EXTRA_SUBMISSION_ID, submission.id)
            }
            startActivity(intent)
        }

        binding.submissionsRecycler.layoutManager = LinearLayoutManager(this)
        binding.submissionsRecycler.adapter = adapter

        app.inboxRepository.observeAll().observe(this) { list ->
            allItems = list ?: emptyList()
            applyFilter()
        }

        binding.filterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            currentFilter = when (checkedIds.firstOrNull()) {
                R.id.chipUnread -> Filter.UNREAD
                R.id.chipStarred -> Filter.STARRED
                R.id.chipArchived -> Filter.ARCHIVED
                else -> Filter.ALL
            }
            applyFilter()
        }

        binding.inputSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString().orEmpty().trim().lowercase()
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        binding.swipeRefresh.setOnRefreshListener { syncNow() }
        binding.btnConnectWebsite.setOnClickListener { showConnectWebsiteDialog() }
        binding.btnDemoForm.setOnClickListener { addDemoSubmission() }

        if (app.secureSettings.isWebInboxConfigured()) {
            syncNow(silent = true)
        }
    }

    private fun applyFilter() {
        val filtered = allItems.filter { item ->
            val matchesFilter = when (currentFilter) {
                Filter.ALL -> item.status != "ARCHIVED"
                Filter.UNREAD -> !item.isRead && item.status != "ARCHIVED"
                Filter.STARRED -> item.isStarred
                Filter.ARCHIVED -> item.status == "ARCHIVED"
            }
            if (!matchesFilter) return@filter false
            if (searchQuery.isEmpty()) return@filter true
            item.senderName.lowercase().contains(searchQuery) ||
                item.subject.lowercase().contains(searchQuery) ||
                item.message.lowercase().contains(searchQuery) ||
                item.formName.lowercase().contains(searchQuery) ||
                (item.senderEmail?.lowercase()?.contains(searchQuery) == true) ||
                (item.senderPhone?.lowercase()?.contains(searchQuery) == true)
        }
        adapter.submitList(filtered)
        binding.emptyText.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun syncNow(silent: Boolean = false) {
        if (!app.secureSettings.isWebInboxConfigured()) {
            binding.swipeRefresh.isRefreshing = false
            if (!silent) {
                Toast.makeText(
                    this,
                    "Set Website Inbox API URL in Settings first",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }

        binding.swipeRefresh.isRefreshing = true
        lifecycleScope.launch {
            when (val res = app.inboxClient.fetchSubmissions(app.deviceId, null)) {
                is InboxClient.FetchResult.Success -> {
                    val inserted = app.inboxRepository.insertNew(res.submissions)
                    if (!res.serverTimeIso.isNullOrBlank()) {
                        app.secureSettings.webInboxLastSyncIso = res.serverTimeIso
                    }
                    if (!silent) {
                        Toast.makeText(
                            this@InboxActivity,
                            "Synced ${res.submissions.size} submissions (${inserted.size} new)",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                is InboxClient.FetchResult.Failure -> {
                    if (!silent) {
                        Toast.makeText(
                            this@InboxActivity,
                            "Sync failed: ${res.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            binding.swipeRefresh.isRefreshing = false
        }
    }

    private fun addDemoSubmission() {
        val now = Instant.now().toString()
        val fields = linkedMapOf(
            "name" to "Alex Rahman",
            "email" to "alex@clientstudio.io",
            "phone" to "+8801712345678",
            "form_name" to "Contract Inquiry",
            "project_type" to "Full-Stack Web App",
            "budget" to "$2,500",
            "timeline" to "4 weeks",
            "message" to "Hi! I filled out the contract form on your website. Would love to discuss our project scope and timeline."
        )
        val demo = FormSubmissionEntity(
            id = "demo_${UUID.randomUUID()}",
            sourceName = "My Website",
            formName = "Contract Form",
            senderName = "Alex Rahman",
            senderEmail = "alex@clientstudio.io",
            senderPhone = "+8801712345678",
            subject = "Full-Stack Web App Contract Inquiry",
            message = fields["message"]!!,
            fieldsJson = Gson().toJson(fields),
            sourceUrl = "https://your-website.com/contact",
            status = "NEW",
            isRead = false,
            isStarred = false,
            receivedAtIso = now,
            createdAtMs = System.currentTimeMillis(),
            updatedAtMs = System.currentTimeMillis()
        )
        lifecycleScope.launch {
            val inserted = app.inboxRepository.insertNew(listOf(demo))
            if (inserted.isNotEmpty() && app.secureSettings.webInboxNotificationsEnabled) {
                com.payment.smsforwarder.util.InboxNotifier.notifyNewSubmission(this@InboxActivity, inserted.first())
            }
            Toast.makeText(this@InboxActivity, "Demo website form added!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showConnectWebsiteDialog() {
        val formEndpoint = app.secureSettings.webInboxFormEndpoint.ifBlank {
            val inboxUrl = app.secureSettings.webInboxUrl
            if (inboxUrl.contains("/inbox/submissions")) {
                inboxUrl.substringBefore("/inbox/submissions") + "/forms/submit/YOUR_CHANNEL_KEY"
            } else {
                "https://YOUR-SERVER/forms/submit/YOUR_CHANNEL_KEY"
            }
        }

        val snippet = """
            <!-- 1) Plain HTML Contact / Contract Form -->
            <form action="$formEndpoint" method="POST">
              <input name="form_name" type="hidden" value="Contact Form" />
              <input name="_gotcha" style="display:none" />
              <input name="name" placeholder="Your Name" required />
              <input name="email" type="email" placeholder="Email" required />
              <input name="phone" placeholder="Phone (optional)" />
              <input name="budget" placeholder="Budget / Project Type" />
              <textarea name="message" required></textarea>
              <button type="submit">Send</button>
            </form>

            // 2) Or JavaScript / React / Next.js fetch()
            await fetch("$formEndpoint", {
              method: "POST",
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({
                form_name: "Contract Form",
                name, email, phone, budget, message
              })
            });
        """.trimIndent()

        MaterialAlertDialogBuilder(this)
            .setTitle("Connect Any Website Form")
            .setMessage(
                "Paste this into any website (HTML, Next.js, WordPress, portfolio contact/contract form) — OR point Website Inbox API URL in Settings directly at your existing website's JSON API!\n\n$snippet"
            )
            .setPositiveButton("Copy Snippet") { _, _ ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("Website Form Snippet", snippet))
                Toast.makeText(this, R.string.toast_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
