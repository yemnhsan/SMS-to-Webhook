package com.payment.smsforwarder.ui.dashboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.data.database.FormSubmissionEntity
import com.payment.smsforwarder.databinding.FragmentWebInboxBinding
import com.payment.smsforwarder.network.InboxClient
import com.payment.smsforwarder.ui.inbox.SubmissionDetailActivity
import com.payment.smsforwarder.ui.inbox.SubmissionsAdapter
import com.payment.smsforwarder.ui.settings.WebsiteSettingsActivity
import com.payment.smsforwarder.util.ConnectionUiHelper
import com.payment.smsforwarder.util.InboxNotifier
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

class WebInboxFragment : Fragment() {

    private var _binding: FragmentWebInboxBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: SubmissionsAdapter
    private var allItems: List<FormSubmissionEntity> = emptyList()
    private var currentFilter = Filter.ALL
    private var searchQuery = ""

    private enum class Filter { ALL, UNREAD, STARRED, ARCHIVED }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentWebInboxBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val app = requireActivity().application as GatewayApp

        adapter = SubmissionsAdapter { submission ->
            val intent = Intent(requireContext(), SubmissionDetailActivity::class.java).apply {
                putExtra(SubmissionDetailActivity.EXTRA_SUBMISSION_ID, submission.id)
            }
            startActivity(intent)
        }

        binding.inboxRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.inboxRecycler.adapter = adapter

        app.connectionState.websiteState.observe(viewLifecycleOwner) { state ->
            ConnectionUiHelper.bindPill(binding.inboxStatusPill, state, "Connected")
            binding.inboxConnectedSite.text = ConnectionUiHelper.formatSubtitle(state)
        }

        app.inboxRepository.observeAll().observe(viewLifecycleOwner) { list ->
            allItems = list ?: emptyList()
            applyFilter()
        }

        binding.inboxFilterChips.setOnCheckedStateChangeListener { _, checkedIds ->
            currentFilter = when (checkedIds.firstOrNull()) {
                R.id.chipInboxUnread -> Filter.UNREAD
                R.id.chipInboxStarred -> Filter.STARRED
                R.id.chipInboxArchived -> Filter.ARCHIVED
                else -> Filter.ALL
            }
            applyFilter()
        }

        binding.inputInboxSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString().orEmpty().trim().lowercase()
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        binding.btnInboxSetup.setOnClickListener {
            startActivity(Intent(requireContext(), WebsiteSettingsActivity::class.java))
        }

        binding.inboxSwipeRefresh.setOnRefreshListener { syncNow(app) }
        binding.btnInboxSnippet.setOnClickListener { showConnectWebsiteDialog(app) }
        binding.btnInboxDemo.setOnClickListener { addDemoSubmission(app) }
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
        binding.inboxEmptyText.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun syncNow(app: GatewayApp) {
        if (!app.secureSettings.isWebInboxConfigured()) {
            binding.inboxSwipeRefresh.isRefreshing = false
            Toast.makeText(requireContext(), "Tap Configure to connect a website first", Toast.LENGTH_LONG).show()
            return
        }

        binding.inboxSwipeRefresh.isRefreshing = true
        viewLifecycleOwner.lifecycleScope.launch {
            when (val res = app.inboxClient.fetchSubmissions(app.deviceId, null)) {
                is InboxClient.FetchResult.Success -> {
                    val inserted = app.inboxRepository.insertNew(res.submissions)
                    if (!res.serverTimeIso.isNullOrBlank()) {
                        app.secureSettings.webInboxLastSyncIso = res.serverTimeIso
                    }
                    if (app.secureSettings.webInboxNotificationsEnabled) {
                        inserted.filter { !it.isRead }.take(3).forEach { sub ->
                            InboxNotifier.notifyNewSubmission(requireContext(), sub)
                        }
                    }
                    Toast.makeText(
                        requireContext(),
                        "Synced ${res.submissions.size} submission(s) (${inserted.size} new)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                is InboxClient.FetchResult.Failure -> {
                    Toast.makeText(
                        requireContext(),
                        "Sync failed: ${res.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            if (_binding != null) binding.inboxSwipeRefresh.isRefreshing = false
        }
    }

    private fun addDemoSubmission(app: GatewayApp) {
        val now = Instant.now().toString()
        val site = app.secureSettings.webInboxSiteName.ifBlank { "My Website" }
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
            sourceName = site,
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
        viewLifecycleOwner.lifecycleScope.launch {
            val inserted = app.inboxRepository.insertNew(listOf(demo))
            if (inserted.isNotEmpty() && app.secureSettings.webInboxNotificationsEnabled) {
                InboxNotifier.notifyNewSubmission(requireContext(), inserted.first())
            }
            Toast.makeText(requireContext(), "Demo website form added!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showConnectWebsiteDialog(app: GatewayApp) {
        val formEndpoint = app.secureSettings.webInboxFormEndpoint.ifBlank {
            val inboxUrl = app.secureSettings.webInboxUrl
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
              <input name="name" placeholder="Your Name" required />
              <input name="email" type="email" placeholder="Email" required />
              <input name="phone" placeholder="Phone (optional)" />
              <input name="attachment" type="file" accept="image/*,.pdf,.doc,.docx" multiple />
              <textarea name="message" required></textarea>
              <button type="submit">Send</button>
            </form>

            // Or JavaScript / React FormData (for drag & drop pictures/files):
            const fd = new FormData();
            fd.append("form_name", "Contract Form");
            fd.append("name", name);
            fd.append("email", email);
            fd.append("message", message);
            if (file) fd.append("attachment", file);
            await fetch("$formEndpoint", { method: "POST", body: fd });
        """.trimIndent()

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Connect Any Website Form")
            .setMessage(snippet)
            .setPositiveButton("Copy Snippet") { _, _ ->
                val cm = requireContext().getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("Website Form Snippet", snippet))
                Toast.makeText(requireContext(), R.string.toast_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
